package opensuite.mcp;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;
import opensuite.core.WebSocketMessage;
import opensuite.spider.Cdp.JsonValue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public final class McpServerTest {
    private McpServerTest() {}

    public static void run() {
        SuiteContext context = new SuiteContext();
        var request = new HttpMessage("GET /demo?secret=value HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes());
        var entry = new LogEntry("proxy", new HttpService("example.test", 443, true), request);
        context.store().add(entry);
        context.store().add(new LogEntry("proxy", entry.service(), request));
        context.wsStore().add(new WebSocketMessage(7, "example.test", WebSocketMessage.Direction.S2C,
                WebSocketMessage.Op.TEXT, new byte[]{1, 2}, false));
        var draft = new java.util.concurrent.atomic.AtomicReference<HttpMessage>();
        context.registerSink("repeater", (service, message, response, caption) -> draft.set(message));
        try (var server = new McpServer(context, 0); var client = HttpClient.newHttpClient()) {
            String init = """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25"}}
                    """;
            check(send(client, request(server).POST(HttpRequest.BodyPublishers.ofString(init))).statusCode() == 401,
                    "missing token");
            check(send(client, authenticated(server).header("Origin", "https://example.test")
                    .POST(HttpRequest.BodyPublishers.ofString(init))).statusCode() == 403, "foreign origin");
            check(send(client, authenticated(server).GET()).statusCode() == 405, "GET without SSE");
            check("2025-11-25".equals(post(client, server, init).get("result").get("protocolVersion").asString()),
                    "version negotiation");
            check(send(client, authenticated(server).POST(HttpRequest.BodyPublishers.ofString(
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))).statusCode() == 202,
                    "initialization notification");
            check(post(client, server, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
                    .get("result").get("tools").asArray().size() == 3, "tool discovery");
            JsonValue page = call(client, server, "get_http_traffics", "{\"limit\":1}").get("structuredContent");
            check(page.get("total").asInt() == 2 && page.get("nextOffset").asInt() == 1, "HTTP pagination");
            JsonValue row = page.get("items").at(0);
            check(row.get("id").asInt() == entry.number() && "/demo".equals(row.get("path").asString()),
                    "HTTP metadata and history ID");
            check(!row.raw().contains("secret"), "query string omitted");
            check(call(client, server, "get_http_traffics", "{\"offset\":1}").get("structuredContent")
                    .get("items").asArray().size() == 1, "HTTP second page");
            JsonValue frame = call(client, server, "get_websocket_traffics", "{}").get("structuredContent")
                    .get("items").at(0);
            check(frame.get("connectionId").asInt() == 7 && frame.get("payloadBytes").asInt() == 2,
                    "WebSocket frame metadata");
            check(call(client, server, "create_repeater", "{\"id\":0}").get("isError").asBoolean()
                    && draft.get() == null, "invalid history ID");
            check("queued".equals(call(client, server, "create_repeater", "{\"id\":" + entry.number() + "}")
                    .get("structuredContent").get("status").asString()) && draft.get() == request,
                    "existing history request sent to Repeater draft sink");
            check(post(client, server, "{\"method\":\"ping\"}").get("error").get("code").asInt() == -32600,
                    "malformed request");
        } catch (Exception e) {
            throw new AssertionError("MCP HTTP integration", e);
        }
    }

    private static JsonValue call(HttpClient client, McpServer server, String name, String arguments) throws Exception {
        String request = """
                {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"%s","arguments":%s}}
                """.formatted(name, arguments);
        return post(client, server, request).get("result");
    }

    private static HttpRequest.Builder request(McpServer server) {
        return HttpRequest.newBuilder(URI.create(server.endpoint())).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream");
    }

    private static HttpRequest.Builder authenticated(McpServer server) {
        return request(server).header("Authorization", "Bearer " + server.token());
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest.Builder request) throws Exception {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonValue post(HttpClient client, McpServer server, String body) throws Exception {
        var response = send(client, authenticated(server).POST(HttpRequest.BodyPublishers.ofString(body)));
        check(response.statusCode() == 200, "HTTP response to " + body);
        return JsonValue.parse(response.body());
    }

    private static void check(boolean condition, String step) {
        if (!condition) throw new AssertionError("MCP HTTP integration: " + step);
    }
}
