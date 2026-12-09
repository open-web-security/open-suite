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

/** Local, stateless MCP Streamable HTTP transport for project summaries. */
public final class McpServer implements AutoCloseable {
    private static final String VERSION = "2025-11-25";
    private static final Set<String> VERSIONS = Set.of(VERSION, "2025-06-18", "2025-03-26");
    private static final int REQUEST_LIMIT = 16 * 1024;
    private static final String EMPTY_SCHEMA = """
            {"type":"object","properties":{},"additionalProperties":false}
            """;

    private record Tool(String name, String description) {
        String definition() {
            return """
                    {"name":"%s","description":"%s","inputSchema":%s,
                     "annotations":{"readOnlyHint":true,"openWorldHint":false}}
                    """.formatted(name, description, EMPTY_SCHEMA);
        }
    }

    private static final List<Tool> TOOLS = List.of(
            new Tool("scope_summary", "Count include and exclude rules in the current project scope."),
            new Tool("traffic_summary", "Count HTTP exchanges and WebSocket frames in the current project."),
            new Tool("findings_summary", "Count recorded findings by severity in the current project."));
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
        if (arguments != null && (!arguments.isObject() || !arguments.keys().isEmpty())) {
            return toolError("This tool takes no arguments.");
        }
        String name = params == null ? null : string(params.get("name"));
        if (name == null) return toolError("Missing tool name.");
        String summary = switch (name) {
            case "scope_summary" -> "{\"includeRules\":%d,\"excludeRules\":%d}"
                    .formatted(context.scope().include().size(), context.scope().exclude().size());
            case "traffic_summary" -> "{\"httpExchanges\":%d,\"webSocketFrames\":%d}"
                    .formatted(context.store().size(), context.wsStore().size());
            case "findings_summary" -> findings();
            default -> null;
        };
        if (summary == null) return toolError("Unknown tool.");
        return "{\"content\":[{\"type\":\"text\",\"text\":\""
                + opensuite.spider.Cdp.jsonEscape(summary) + "\"}],\"structuredContent\":" + summary + "}";
    }

    private static String string(JsonValue value) {
        return value != null && value.isString() ? value.asString() : null;
    }

    private String findings() {
        var counts = new java.util.EnumMap<opensuite.core.Issue.Severity, Integer>(opensuite.core.Issue.Severity.class);
        for (var issue : context.issues()) counts.merge(issue.severity(), 1, Integer::sum);
        var fields = new java.util.StringJoiner(",", "{", "}");
        for (var severity : opensuite.core.Issue.Severity.values()) {
            fields.add("\"" + severity.name().toLowerCase(java.util.Locale.ROOT) + "\":" + counts.getOrDefault(severity, 0));
        }
        return fields.toString();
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
