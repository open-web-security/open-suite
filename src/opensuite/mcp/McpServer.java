package opensuite.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import opensuite.core.SuiteContext;
import opensuite.spider.Cdp.JsonValue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Set;

/** Local, stateless MCP Streamable HTTP transport for the current project. */
public final class McpServer implements AutoCloseable {
    private static final String VERSION = "2025-11-25";
    private static final Set<String> VERSIONS = Set.of(VERSION, "2025-06-18", "2025-03-26");
    private static final int REQUEST_LIMIT = 16 * 1024;
    private static final String PAGE_SCHEMA = """
            {"type":"object","properties":{
              "offset":{"type":"integer","minimum":0,"default":0},
              "limit":{"type":"integer","minimum":1,"maximum":200,"default":50}},
             "additionalProperties":false}
            """;
    private static final String ID_SCHEMA = """
            {"type":"object","properties":{"id":{"type":"integer","minimum":1}},
             "required":["id"],"additionalProperties":false}
            """;

    private record Tool(String name, String description, String schema, boolean readOnly) {
        String definition() {
            return """
                    {"name":"%s","description":"%s","inputSchema":%s,
                     "annotations":{"readOnlyHint":%s,"destructiveHint":false,"openWorldHint":false}}
                    """.formatted(name, description, schema, readOnly);
        }
    }

    private static final List<Tool> TOOLS = List.of(
            new Tool("get_http_traffics", "List HTTP history metadata. Use nextOffset to continue.", PAGE_SCHEMA, true),
            new Tool("get_websocket_traffics", "List captured WebSocket frame metadata. Use nextOffset to continue.", PAGE_SCHEMA, true),
            new Tool("create_repeater", "Open an existing HTTP history entry as an unsent Repeater draft.", ID_SCHEMA, false));
    private static final String TOOL_LIST = String.join(",", TOOLS.stream().map(Tool::definition).toList());

    private final HttpServer server;
    private final java.util.concurrent.ExecutorService workers;
    private final SuiteContext context;
    private final String token;

    public McpServer(SuiteContext context, int port) throws IOException {
        this.context = context;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
        workers = java.util.concurrent.Executors.newFixedThreadPool(4, Thread.ofVirtual().factory());
        server.setExecutor(workers);
        server.createContext("/mcp", this::handle);
        server.start();
    }

    public String endpoint() { return "http://" + authority() + "/mcp"; }
    public String token() { return token; }
    private String authority() { return "127.0.0.1:" + server.getAddress().getPort(); }

    @Override public void close() {
        server.stop(0);
        workers.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            if (!"/mcp".equals(exchange.getRequestURI().getRawPath())) {
                respond(exchange, 404, null);
                return;
            }
            if (!authority().equals(headers.getFirst("Host")) || headers.containsKey("Origin")) {
                respond(exchange, 403, null);
                return;
            }
            String authorization = headers.getFirst("Authorization");
            if (authorization == null || !MessageDigest.isEqual(
                    ("Bearer " + token).getBytes(StandardCharsets.UTF_8),
                    authorization.getBytes(StandardCharsets.UTF_8))) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                respond(exchange, 401, null);
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                respond(exchange, 405, null);
                return;
            }
            String version = headers.getFirst("MCP-Protocol-Version");
            if (version != null && !VERSIONS.contains(version)) {
                respond(exchange, 400, null);
                return;
            }
            byte[] data = exchange.getRequestBody().readNBytes(REQUEST_LIMIT + 1);
            if (data.length > REQUEST_LIMIT) {
                respond(exchange, 413, null);
                return;
            }
            String result = dispatch(new String(data, StandardCharsets.UTF_8));
            respond(exchange, result == null ? 202 : 200, result);
        }
    }

    private String dispatch(String body) {
        JsonValue request;
        try {
            request = JsonValue.parse(body);
        } catch (IllegalArgumentException | IndexOutOfBoundsException | StackOverflowError e) {
            return error("null", -32700, "Parse error");
        }
        if (!request.isObject() || !body.strip().equals(request.raw())
                || !"2.0".equals(string(request.get("jsonrpc"))) || string(request.get("method")) == null) {
            return error("null", -32600, "Invalid request");
        }
        if (!request.keys().contains("id")) return null;
        JsonValue id = request.get("id");
        if (!id.isNumber() && !id.isString()) return error("null", -32600, "Invalid request ID");
        JsonValue params = request.get("params");
        String result = switch (request.get("method").asString()) {
            case "initialize" -> initialize(params);
            case "ping" -> "{}";
            case "tools/list" -> "{\"tools\":[" + TOOL_LIST + "]}";
            case "tools/call" -> call(params);
            default -> null;
        };
        if (result == null) return error(id.raw(), -32601, "Method not found");
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id.raw() + ",\"result\":" + result + "}";
    }

    private static String initialize(JsonValue params) {
        String requested = params == null ? null : string(params.get("protocolVersion"));
        String version = requested != null && VERSIONS.contains(requested) ? requested : VERSION;
        return """
                {"protocolVersion":"%s","capabilities":{"tools":{}},
                 "serverInfo":{"name":"open-suite","version":"1.0.0"}}
                """.formatted(version);
    }

    private String call(JsonValue params) {
        JsonValue arguments = params == null ? null : params.get("arguments");
        if (arguments != null && !arguments.isObject()) return toolError("Expected an object for arguments.");
        String name = params == null ? null : string(params.get("name"));
        if (name == null) return toolError("Missing tool name.");
        try {
            return switch (name) {
                case "get_http_traffics" -> page(arguments, context.store().all(), McpServer::httpRow);
                case "get_websocket_traffics" -> page(arguments, context.wsStore().all(), McpServer::webSocketRow);
                case "create_repeater" -> createRepeater(arguments);
                default -> toolError("Unknown tool.");
            };
        } catch (IllegalArgumentException e) {
            return toolError("Invalid tool arguments.");
        }
    }

    private static String string(JsonValue value) {
        return value != null && value.isString() ? value.asString() : null;
    }

    private static <T> String page(JsonValue arguments, List<T> entries, java.util.function.Function<T, String> row) {
        if (arguments != null && !Set.of("offset", "limit").containsAll(arguments.keys())) {
            throw new IllegalArgumentException();
        }
        int offset = integer(arguments, "offset", 0);
        int limit = integer(arguments, "limit", 50);
        if (offset < 0 || limit < 1 || limit > 200) throw new IllegalArgumentException();
        int start = Math.min(entries.size(), offset);
        int end = start + Math.min(limit, entries.size() - start);
        String items = String.join(",", entries.subList(start, end).stream().map(row).toList());
        String next = end < entries.size() ? Integer.toString(end) : "null";
        return toolResult("{\"items\":[" + items + "],\"total\":" + entries.size() + ",\"nextOffset\":" + next + "}");
    }

    private static int integer(JsonValue arguments, String field, int fallback) {
        JsonValue value = arguments == null ? null : arguments.get(field);
        if (value == null) return fallback;
        if (!value.isNumber()) throw new IllegalArgumentException();
        return Integer.parseInt(value.raw());
    }

    private static String httpRow(opensuite.core.LogEntry entry) {
        var service = entry.service();
        return """
                {"id":%d,"tool":%s,"method":%s,"origin":%s,"path":%s,"status":%d,"responseBytes":%d,"time":%d}
                """.formatted(entry.number(), quote(entry.tool()), quote(entry.method()),
                quote(service == null ? "" : service.url()), quote(entry.requestPath()),
                entry.status(), entry.responseLen(), entry.time().getTime()).strip();
    }

    private static String webSocketRow(opensuite.core.WebSocketMessage frame) {
        return """
                {"connectionId":%d,"host":%s,"direction":%s,"opcode":%s,"payloadBytes":%d,"time":%d}
                """.formatted(frame.connectionId, quote(frame.host), quote(frame.direction.name()),
                quote(frame.op.name()), frame.length(), frame.time).strip();
    }

    private String createRepeater(JsonValue arguments) {
        int id = integer(arguments, "id", 0);
        if (id < 1 || !arguments.keys().equals(Set.of("id"))) throw new IllegalArgumentException();
        for (var entry : context.store().all()) {
            if (entry.number() != id) continue;
            var request = entry.request();
            if (request == null || entry.service() == null) break;
            context.sendTo("repeater", entry.service(), request, null, "History #" + id);
            return toolResult("{\"historyId\":" + id + ",\"status\":\"queued\"}");
        }
        return toolError("No HTTP request found for this history ID.");
    }

    private static String quote(String value) {
        return "\"" + opensuite.spider.Cdp.jsonEscape(value) + "\"";
    }

    private static String toolResult(String json) {
        return "{\"content\":[{\"type\":\"text\",\"text\":" + quote(json) + "}],\"structuredContent\":" + json + "}";
    }

    private static String toolError(String message) {
        return "{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":\"" + message + "\"}]}";
    }

    private static String error(String id, int code, String message) {
        return """
                {"jsonrpc":"2.0","id":%s,"error":{"code":%d,"message":"%s"}}
                """.formatted(id, code, message);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        if (body == null) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
