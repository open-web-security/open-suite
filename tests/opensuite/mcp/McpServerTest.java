package opensuite.mcp;

import opensuite.core.Scope;
import opensuite.core.SuiteContext;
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
        context.scope().include().add(Scope.Rule.prefix("https://example.test/", false));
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
            String call = """
                    {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"scope_summary","arguments":{}}}
                    """;
            check(post(client, server, call).get("result").get("structuredContent").get("includeRules").asInt() == 1,
                    "summary reflects live scope");
            check(post(client, server, "{\"method\":\"ping\"}").get("error").get("code").asInt() == -32600,
                    "malformed request");
        } catch (Exception e) {
            throw new AssertionError("MCP HTTP integration", e);
        }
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
