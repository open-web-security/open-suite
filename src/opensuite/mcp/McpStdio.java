package opensuite.mcp;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Adapts a local stdio client to the MCP endpoint owned by the desktop app. */
public final class McpStdio {
    private McpStdio() {}

    public static void main(String[] args) {
        try {
            if (args.length != 1) throw new IllegalArgumentException("Supply the MCP endpoint shown in Open Suite.");
            URI endpoint = URI.create(args[0]);
            if (!"http".equals(endpoint.getScheme()) || !"127.0.0.1".equals(endpoint.getHost())
                    || endpoint.getPort() < 1 || endpoint.getPort() > 65535 || !"/mcp".equals(endpoint.getRawPath())
                    || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null) {
                throw new IllegalArgumentException("Expected http://127.0.0.1:<port>/mcp.");
            }
            String token = System.getenv("OPENSUITE_MCP_TOKEN");
            if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
                throw new IllegalArgumentException("Set OPENSUITE_MCP_TOKEN to the token from Open Suite.");
            }
            relay(endpoint, token);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.exit(1);
        } catch (Exception e) {
            System.err.println("Open Suite MCP: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void relay(URI endpoint, String token) throws java.io.IOException, InterruptedException {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
             var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) {
                if (line.isBlank()) continue;
                var request = HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofSeconds(30))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .POST(HttpRequest.BodyPublishers.ofString(line));
                var message = opensuite.spider.Cdp.JsonValue.parse(line);
                String version = McpServer.protocolVersion(message);
                if (version != null) {
                    String method = message.get("method").asString();
                    request.header("MCP-Protocol-Version", version).header("Mcp-Method", method);
                    if (McpServer.requiresName(method)) {
                        String name = McpServer.routedName(message);
                        if (name != null) {
                            String base64 = java.util.Base64.getEncoder().encodeToString(name.getBytes(StandardCharsets.UTF_8));
                            request.header("Mcp-Name", "=?base64?" + base64 + "?=");
                        }
                    }
                }
                var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() == 202) continue;
                boolean rpcError = (response.statusCode() == 400 || response.statusCode() == 404)
                        && response.headers().firstValue("Content-Type").orElse("").startsWith("application/json");
                if (response.statusCode() != 200 && !rpcError) {
                    throw new java.io.IOException("The local MCP endpoint returned HTTP " + response.statusCode() + ".");
                }
                // Newlines inside JSON strings are already escaped. Remove framing
                // whitespace so each stdio message occupies exactly one line.
                String json = response.body().replace("\r", "").replace("\n", "");
                System.out.write(json.getBytes(StandardCharsets.UTF_8));
                System.out.write('\n');
                System.out.flush();
            }
        }
    }
}
