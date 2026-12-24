package opensuite.mcp;

import opensuite.core.Json;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;
import opensuite.core.WebSocketMessage;
import opensuite.core.JsonValue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

public final class McpServerTest {
    /** The token of the one agent the requests here come from. */
    private static String token;

    private McpServerTest() {}

    public static void run() {
        McpAgentsTest.clearAgents();
        try { runServer(); } finally { McpAgentsTest.clearAgents(); }
    }

    private static void runServer() {
        SuiteContext context = new SuiteContext();
        context.settings().setInt(opensuite.core.ProjectOptions.BODY_CAP_KB, 8);
        context.settings().set("editor.font", "Monospaced 15pt");
        context.settings().set("updates.channel", "Stable");
        context.settings().set("rest.key", "fixture-secret");
        var request = new HttpMessage("GET /demo?secret=value HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes());
        var entry = new LogEntry("proxy", new HttpService("example.test", 443, true), request);
        String longText = "abcdefghij".repeat(700);
        entry.setResponse(new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n" + longText)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        context.store().add(entry);
        context.organizer().add(new opensuite.organizer.OrganizerItem(
                entry.service(), request, entry.response(), "Example", "proxy"));
        context.scope().include().add(opensuite.core.Scope.Rule.prefix("https://scope.fixture.test/app", true));
        context.scope().exclude().add(new opensuite.core.Scope.Rule("https", "private\\.fixture\\.test", "443", ".*"));
        var compressedEntry = new LogEntry("proxy", entry.service(),
                new HttpMessage("GET /compressed HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes()));
        String compressedLongText = "compressed-only-" + "xyz".repeat(3000);
        byte[] compressedText = gzip(compressedLongText);
        compressedEntry.setResponse(new HttpMessage(opensuite.core.Bytes.concat(
                "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Encoding: gzip\r\n\r\n"
                        .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), compressedText)));
        context.store().add(compressedEntry);
        context.wsStore().add(new WebSocketMessage(7, "example.test", WebSocketMessage.Direction.S2C,
                WebSocketMessage.Op.BINARY, new byte[]{1, 2}, false));
        context.wsStore().add(new WebSocketMessage(7, "example.test", WebSocketMessage.Direction.S2C,
                WebSocketMessage.Op.TEXT, longText.getBytes(java.nio.charset.StandardCharsets.UTF_8), false));
        var draft = new java.util.concurrent.atomic.AtomicReference<HttpMessage>();
        var draftService = new java.util.concurrent.atomic.AtomicReference<HttpService>();
        var draftCaption = new java.util.concurrent.atomic.AtomicReference<String>();
        var draftMode = new java.util.concurrent.atomic.AtomicReference<opensuite.core.HttpMode>();
        var lastToolCall = new java.util.concurrent.atomic.AtomicReference<String>();
        var lastToolAllowed = new java.util.concurrent.atomic.AtomicReference<Boolean>();
        var lastOutcome = new java.util.concurrent.atomic.AtomicReference<String>();
        var taskPaused = new java.util.concurrent.atomic.AtomicBoolean();
        context.setPauseAll(() -> taskPaused.set(true));
        context.setResumeAll(() -> taskPaused.set(false));
        var intercepting = new java.util.concurrent.atomic.AtomicReference<Boolean>();
        var interceptStuck = new java.util.concurrent.atomic.AtomicBoolean();
        context.setInterceptSwitch(on -> {
            if (!interceptStuck.get()) intercepting.set(on);
            return intercepting.get();
        });
        var intruderDraft = new java.util.concurrent.atomic.AtomicReference<HttpMessage>();
        var intruderService = new java.util.concurrent.atomic.AtomicReference<HttpService>();
        var intruderCaption = new java.util.concurrent.atomic.AtomicReference<String>();
        context.registerSink("intruder", (service, message, response, caption) -> {
            intruderService.set(service);
            intruderDraft.set(message);
            intruderCaption.set(caption);
        });
        context.registerSink("repeater", new SuiteContext.MessageSink() {
            private void capture(HttpService service, HttpMessage message, String caption, opensuite.core.HttpMode mode) {
                draftService.set(service);
                draftCaption.set(caption);
                draftMode.set(mode);
                draft.set(message);
            }
            @Override public void receive(HttpService service, HttpMessage message, HttpMessage response, String caption) {
                capture(service, message, caption, null);
            }
            @Override public void receive(HttpService service, HttpMessage message, HttpMessage response, String caption,
                                          opensuite.core.HttpMode mode) {
                capture(service, message, caption, mode);
            }
        });
        // One agent, whose token every request here carries; its record tells which tool was called and whether it went ahead.
        Agents agents = new Agents(context.settings());
        token = agents.add("Test agent");
        Agents.Agent agent = agents.all().get(0);
        agents.addCallListener(() -> {
            List<Agents.Call> calls = agent.calls();
            Agents.Call last = calls.get(calls.size() - 1);
            lastToolCall.set(last.tool());
            lastToolAllowed.set("Done".equals(last.outcome()));
            lastOutcome.set(last.outcome());
        });
        try (var server = new McpServer(context, 0, agents); var client = HttpClient.newHttpClient()) {
            server.setToolCallAuthorizer((who, tool) -> true);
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
            checkModern(client, server);
            check(send(client, authenticated(server).POST(HttpRequest.BodyPublishers.ofString(
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))).statusCode() == 202,
                    "initialization notification");
            check(post(client, server, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
                    .get("result").get("tools").asArray().size() == 36, "tool discovery");
            check(McpServer.toolSummaries().size() == 36
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("create_repeater: changes local state"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("create_repeater_tab: changes local state"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("create_repeater_tab_http2: changes local state"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("set_active_editor_contents: changes local state"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("send_http1_request: sends a request to the target"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("send_http2_request: sends a request to the target"))
                    && McpServer.sends("send_http1_request") && !McpServer.sends("send_to_intruder")
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("send_to_intruder: changes local state"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("set_proxy_intercept_state: changes local state"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("get_site_map: read-only"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("analyze_target: read-only"))
                    && McpServer.toolSummaries().stream().anyMatch(s -> s.equals("set_task_execution_engine_state: changes local state")),
                    "UI tool inventory labels local changes");
            JsonValue page = call(client, server, "get_http_traffics", "{\"limit\":1}").get("structuredContent");
            check("get_http_traffics".equals(lastToolCall.get()) && Boolean.TRUE.equals(lastToolAllowed.get()),
                    "valid tool calls are reported to the UI");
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
            var exchange = call(client, server, "get_http_traffic", "{\"id\":" + entry.number() + "}")
                    .get("structuredContent");
            check(longText.equals(exchange.get("response").get("body").get("text").asString()),
                    "HTTP text stays intact above 5000 characters");
            var compressedExchange = call(client, server, "get_http_traffic", "{\"id\":" + compressedEntry.number() + "}")
                    .get("structuredContent").get("response");
            check(compressedLongText.equals(compressedExchange.get("body").get("text").asString())
                    && java.util.Base64.getEncoder().encodeToString(compressedText)
                    .equals(compressedExchange.get("wireBodyBase64").asString()),
                    "compressed text is readable while wire bytes are preserved");
            long previousUnpackLimit = opensuite.core.HttpClient.unpackLimitBytes;
            JsonValue oversizedEncoded;
            try {
                opensuite.core.HttpClient.unpackLimitBytes = 8;
                byte[] largerThanLimit = gzip("oversized compressed body");
                oversizedEncoded = JsonValue.parse(McpContent.message(new HttpMessage(opensuite.core.Bytes.concat(
                        "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Encoding: gzip\r\n\r\n"
                                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), largerThanLimit))));
                check(java.util.Base64.getEncoder().encodeToString(largerThanLimit)
                        .equals(oversizedEncoded.get("body").get("base64").asString()),
                        "oversize compressed text falls back to original bytes");
            } finally {
                opensuite.core.HttpClient.unpackLimitBytes = previousUnpackLimit;
            }
            String stackedText = "stacked-content-" + "deflate".repeat(1200);
            byte[] stackedWire = gzip(deflate(stackedText));
            var stacked = JsonValue.parse(McpContent.message(new HttpMessage(opensuite.core.Bytes.concat(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Encoding: deflate, gzip\r\n\r\n"
                            .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), stackedWire))));
            check(stackedText.equals(stacked.get("body").get("text").asString()), "stacked deflate and gzip decode");
            byte[] brotliHello = {0x0b, 0x02, (byte) 0x80, 'h', 'e', 'l', 'l', 'o', 0x03};
            var brotli = JsonValue.parse(McpContent.message(new HttpMessage(opensuite.core.Bytes.concat(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Encoding: br\r\n\r\n"
                            .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), brotliHello))));
            check("hello".equals(brotli.get("body").get("text").asString()), "Brotli text decodes");
            var genericText = JsonValue.parse(McpContent.message(new HttpMessage(opensuite.core.Bytes.concat(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n\r\n"
                            .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1),
                    "plain UTF-8 response".getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
            check("plain UTF-8 response".equals(genericText.get("body").get("text").asString()),
                    "UTF-8 text in a generic binary MIME type is readable");
            var binaryHttp = JsonValue.parse(McpContent.message(new HttpMessage(opensuite.core.Bytes.concat(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n\r\n"
                            .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), new byte[]{0, 1, 2}))));
            check("AAEC".equals(binaryHttp.get("body").get("base64").asString()),
                    "control bytes in a generic binary MIME type stay Base64");
            check("AQI=".equals(call(client, server, "get_websocket_traffic", "{\"index\":0}")
                    .get("structuredContent").get("payload").get("base64").asString()), "binary WebSocket payload");
            check(call(client, server, "get_websocket_traffics",
                    "{\"search\":\"AQI=\",\"searchContent\":true}")
                    .get("structuredContent").get("total").asInt() == 1,
                    "WebSocket content search matches returned Base64 for binary frames");
            check(call(client, server, "get_proxy_websocket_history_regex",
                    "{\"count\":10,\"offset\":0,\"regex\":\"AQI=\"}")
                    .get("structuredContent").get("total").asInt() == 1,
                    "a regex search of WebSocket history matches a binary payload by its Base64");
            check(longText.equals(call(client, server, "get_websocket_traffic", "{\"index\":1}")
                    .get("structuredContent").get("payload").get("text").asString()), "untruncated WebSocket text");
            check("a+b".equals(call(client, server, "url_encode", "{\"text\":\"a b\"}")
                    .get("structuredContent").get("text").asString()), "URL encoding");
            check("a+b".equals(call(client, server, "url_encode", "{\"content\":\"a b\"}")
                    .get("structuredContent").get("text").asString()), "text given as content");
            check("abc".equals(call(client, server, "base64_decode", "{\"text\":\"YWJj\"}")
                    .get("structuredContent").get("text").asString()), "Base64 decoding");
            check("YWJj".equals(call(client, server, "base64_encode", "{\"content\":\"abc\"}")
                    .get("structuredContent").get("text").asString()), "text given as content, encoded as Base64");
            String largeUtilityInput = "utility-".repeat(900);
            check(largeUtilityInput.equals(call(client, server, "url_encode",
                    "{\"content\":" + Json.quote(largeUtilityInput) + "}")
                    .get("structuredContent").get("text").asString()), "URL utility has no 5000-character cap");
            String largeBase64 = call(client, server, "base64_encode",
                    "{\"content\":" + Json.quote(largeUtilityInput) + "}")
                    .get("structuredContent").get("text").asString();
            check(java.util.Base64.getEncoder().encodeToString(largeUtilityInput.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .equals(largeBase64), "Base64 encode has no 5000-character cap");
            check(largeUtilityInput.equals(call(client, server, "base64_decode",
                    "{\"content\":" + Json.quote(largeBase64) + "}")
                    .get("structuredContent").get("text").asString()), "Base64 decode has no 5000-character cap");
            var random = call(client, server, "generate_random_string",
                    "{\"length\":7000,\"characterSet\":\"ab\"}").get("structuredContent").get("text").asString();
            check(random.length() == 7000 && random.matches("[ab]{7000}"), "random string exceeds 5000 characters");
            var siteMap = call(client, server, "get_site_map", "{}").get("structuredContent");
            check(siteMap.get("hostCount").asInt() == 1
                    && "https://example.test".equals(siteMap.get("hosts").at(0).get("origin").asString())
                    && siteMap.get("hosts").at(0).get("totalPaths").asInt() == 2,
                    "site map groups captured origins and paths");
            check(call(client, server, "get_site_map", "{\"host\":\"example\",\"limit\":1}")
                    .get("structuredContent").get("hosts").at(0).get("paths").asArray().size() == 1,
                    "site map applies host filter and per-origin limit");
            check(call(client, server, "get_site_map", "{\"host\":\"other\"}")
                    .get("structuredContent").get("hostCount").asInt() == 0,
                    "site map host filter excludes non-matching hosts");
            check(call(client, server, "get_site_map", "{\"inScopeOnly\":true}")
                    .get("structuredContent").get("hostCount").asInt() == 0,
                    "site map respects Target Scope");
            check(call(client, server, "get_site_map", "{\"extra\":1}").get("isError").asBoolean()
                    && call(client, server, "get_site_map", "{\"limit\":0}").get("isError").asBoolean(),
                    "invalid site map arguments are refused");
            var analysis = call(client, server, "analyze_target", "{}").get("structuredContent");
            check(analysis.get("entriesAnalyzed").asInt() == 2
                    && analysis.get("totalUrls").asInt() == 2
                    && analysis.get("dynamicUrlCount").asInt() == 1
                    && analysis.get("staticUrlCount").asInt() == 1
                    && analysis.get("uniqueParameters").asInt() == 1
                    && "secret".equals(analysis.get("parameters").at(0).get("name").asString()),
                    "target analysis reports dynamic/static URLs and parameters");
            check(call(client, server, "analyze_target", "{\"host\":\"other\"}")
                    .get("structuredContent").get("entriesAnalyzed").asInt() == 0,
                    "target analysis applies host filter");
            check(call(client, server, "analyze_target", "{\"inScopeOnly\":true}")
                    .get("structuredContent").get("entriesAnalyzed").asInt() == 0,
                    "target analysis respects Target Scope");
            check(call(client, server, "analyze_target", "{\"limit\":501}").get("isError").asBoolean(),
                    "target analysis enforces limit bounds");
            check(call(client, server, "get_organizer_items", "{}").get("structuredContent")
                    .get("items").at(0).get("index").asInt() == 0, "Organizer list index");
            var filtered = call(client, server, "get_websocket_traffics", "{\"search\":\"text\",\"limit\":1}")
                    .get("structuredContent");
            check(filtered.get("total").asInt() == 1 && filtered.get("items").at(0).get("index").asInt() == 1,
                    "search preserves the original history index");
            check(call(client, server, "get_websocket_traffics", "{\"search\":\"b.nary\",\"regex\":true}")
                    .get("structuredContent").get("total").asInt() == 1, "regex on listed metadata");
            check(call(client, server, "get_organizer_items", "{\"search\":\"[\",\"regex\":true}")
                    .get("isError").asBoolean(), "invalid regex produces a tool error");
            for (String tool : java.util.List.of("get_http_traffics", "get_websocket_traffics", "get_organizer_items")) {
                check(call(client, server, tool, "{\"search\":\"abcdefg.ij\",\"regex\":true}")
                        .get("structuredContent").get("total").asInt() == 0, "metadata search for " + tool);
                check(call(client, server, tool, "{\"search\":\"abcdefg.ij\",\"regex\":true,\"searchContent\":true}")
                        .get("structuredContent").get("total").asInt() == 1, "content search for " + tool);
            }
            check(call(client, server, "get_http_traffics",
                    "{\"search\":\"compressed-only\",\"searchContent\":true}")
                    .get("structuredContent").get("total").asInt() == 1,
                    "content search also reads decoded compressed text");
            String compatibleSearch = "{\"count\":1,\"offset\":0,\"regex\":\"abcdefg.ij\"}";
            var compatibleHttp = call(client, server, "get_proxy_http_history_regex", compatibleSearch)
                    .get("structuredContent").get("items").at(0);
            check(longText.equals(compatibleHttp.get("response").get("body").get("text").asString()),
                    "compatible HTTP regex tool returns complete matched message");
            var compatibleWs = call(client, server, "get_proxy_websocket_history",
                    "{\"count\":1,\"offset\":1}").get("structuredContent").get("items").at(0);
            check(longText.equals(compatibleWs.get("payload").get("text").asString()),
                    "compatible WebSocket history tool returns complete payload");
            var compatibleOrganizer = call(client, server, "get_organizer_items_regex", compatibleSearch)
                    .get("structuredContent").get("items").at(0);
            check(longText.equals(compatibleOrganizer.get("response").get("body").get("text").asString()),
                    "compatible Organizer regex returns complete matched message");
            String compatiblePage = "{\"count\":1,\"offset\":0}";
            check(longText.equals(call(client, server, "get_organizer_items", compatiblePage)
                    .get("structuredContent").get("items").at(0).get("response").get("body").get("text").asString()),
                    "count pagination returns saved Organizer messages");
            check(call(client, server, "get_scanner_issues", "{}").get("structuredContent")
                    .get("total").asInt() == 0, "empty scanner findings");
            context.addIssue(opensuite.core.Issue.builder("Missing cache policy").service(entry.service())
                    .path("/demo").detail(longText).remediation("Set an explicit cache policy.")
                    .tags("cache").build());
            check(call(client, server, "get_scanner_issues", "{\"search\":\"cache\"}").get("structuredContent")
                    .get("items").at(0).get("index").asInt() == 0, "scanner finding list index");
            var finding = call(client, server, "get_scanner_issue", "{\"index\":0}").get("structuredContent");
            check(longText.equals(finding.get("detail").asString())
                    && "Set an explicit cache policy.".equals(finding.get("remediation").asString()),
                    "complete scanner finding and remediation");
            check(longText.equals(call(client, server, "get_scanner_issues", compatiblePage)
                    .get("structuredContent").get("items").at(0).get("detail").asString()),
                    "count pagination returns complete finding descriptions");
            check(call(client, server, "get_collaborator_interactions", "{}").get("structuredContent")
                    .get("total").asInt() == 0 && !context.collaborator().isRunning(), "reads the local callback cache");
            check(call(client, server, "generate_collaborator_payload", "{}").get("isError").asBoolean(),
                    "requires an already running Collaborator session");
            var fakeInteractsh = new opensuite.oast.Interactsh("https://collab.fixture.test", "");
            var registeredField = opensuite.oast.Interactsh.class.getDeclaredField("registered");
            registeredField.setAccessible(true);
            registeredField.setBoolean(fakeInteractsh, true);
            var collaborator = context.collaborator();
            var clientField = opensuite.oast.Collaborator.class.getDeclaredField("client");
            clientField.setAccessible(true);
            clientField.set(collaborator, fakeInteractsh);
            var runningField = opensuite.oast.Collaborator.class.getDeclaredField("running");
            runningField.setAccessible(true);
            runningField.setBoolean(collaborator, true);
            var generatedPayload = call(client, server, "generate_collaborator_payload", "{\"customData\":\"fixture-42\"}")
                    .get("structuredContent");
            String payloadId = generatedPayload.get("payloadId").asString();
            String payloadHost = generatedPayload.get("payload").asString().substring("http://".length());
            payloadHost = payloadHost.substring(0, payloadHost.indexOf('/'));
            String callbackRequest = "GET /" + "q".repeat(6000);
            var cachedInteraction = new opensuite.oast.Interaction("http", payloadHost, "192.0.2.44",
                    "2026-12-10T00:00:00Z", callbackRequest, "response-" + "r".repeat(6000), "");
            var interactionsField = opensuite.oast.Collaborator.class.getDeclaredField("interactions");
            interactionsField.setAccessible(true);
            cacheInteraction(interactionsField, collaborator, cachedInteraction);
            var filteredCallbacks = call(client, server, "get_collaborator_interactions",
                    "{\"payloadId\":" + quoteJson(payloadId) + ",\"count\":1}").get("structuredContent");
            check(payloadHost.endsWith(".collab.fixture.test")
                    && "fixture-42".equals(payloadId.substring(payloadId.indexOf('-') + 1))
                    && filteredCallbacks.get("total").asInt() == 1
                    && callbackRequest.equals(filteredCallbacks.get("items").at(0).get("rawRequest").asString())
                    && ("response-" + "r".repeat(6000)).equals(filteredCallbacks.get("items").at(0).get("rawResponse").asString()),
                    "payload correlation returns complete cached Collaborator messages without a 5000-character cap");
            check(call(client, server, "generate_collaborator_payload", "{\"customData\":\"" + "x".repeat(30) + "\"}")
                    .get("isError").asBoolean(), "custom Collaborator data respects DNS label length");
            collaborator.stop();
            var callback = JsonValue.parse(McpServer.interactionRow(new opensuite.oast.Interaction(
                    "dns", "private.fixture.test", "192.0.2.1", "2026-01-01T00:00:00Z", "fixture-request", "", "AAAA")));
            check("AAAA".equals(callback.get("queryType").asString()) && !callback.raw().contains("fixture"),
                    "callback metadata excludes raw messages and payload identifiers");
            var project = call(client, server, "output_project_options", "{}").get("structuredContent");
            check(project.get("project_options").get("bodyCapBytes").asInt() == 8192
                    && !project.raw().contains("fixture-secret"), "allowlisted project options");
            var targetScope = project.get("project_options").get("targetScope");
            check("https://scope.fixture.test/app".equals(targetScope.get("include").at(0).get("prefix").asString())
                    && "private\\.fixture\\.test".equals(targetScope.get("exclude").at(0).get("host").asString()),
                    "project options include target scope rules");
            var user = call(client, server, "output_user_options", "{}").get("structuredContent");
            check("Monospaced 15pt".equals(user.get("user_options").get("editorFont").asString())
                    && !user.raw().contains("fixture-secret"), "allowlisted user options");
            server.setToolCallAuthorizer((who, tool) -> false);
            check(call(client, server, "set_project_options", "{\"advancedScopeEditor\":true}").get("isError").asBoolean()
                    && !context.settings().getBool(opensuite.core.ProjectOptions.SCOPE_ADVANCED, false)
                    && Boolean.FALSE.equals(lastToolAllowed.get()), "denied local change is not applied");
            check(call(client, server, "set_task_execution_engine_state", "{\"running\":false}").get("isError").asBoolean()
                    && !taskPaused.get() && Boolean.FALSE.equals(lastToolAllowed.get()),
                    "denied task state change does not pause running work");
            check(call(client, server, "create_repeater_tab_http2",
                    "{\"pseudoHeaders\":{\":method\":\"GET\",\":path\":\"/\"},\"headers\":{},\"requestBody\":\"\",\"targetHostname\":\"h2.fixture.test\",\"targetPort\":443,\"usesHttps\":true}")
                    .get("isError").asBoolean() && draft.get() == null && Boolean.FALSE.equals(lastToolAllowed.get()),
                    "denied HTTP/2 Repeater draft does not reach the local tool sink");
            check(call(client, server, "send_to_intruder",
                    "{\"content\":\"GET / HTTP/1.1\\r\\nHost: i.fixture.test\\r\\n\\r\\n\",\"targetHostname\":\"i.fixture.test\",\"targetPort\":443,\"usesHttps\":true}")
                    .get("isError").asBoolean() && intruderDraft.get() == null,
                    "denied Intruder send does not reach Intruder");
            check(call(client, server, "set_proxy_intercept_state", "{\"intercepting\":true}").get("isError").asBoolean()
                    && intercepting.get() == null, "denied interception change does not switch it");
            check(call(client, server, "send_http1_request", "{\"content\":\"GET / HTTP/1.1\\r\\nHost: 127.0.0.1\\r\\n\\r\\n\",\"targetHostname\":\"127.0.0.1\",\"targetPort\":9,\"usesHttps\":false}")
                    .get("isError").asBoolean() && "Denied".equals(lastOutcome.get()), "a denied send is not made");
            server.setToolCallAuthorizer((who, tool) -> true);
            var sent = call(client, server, "send_to_intruder",
                    "{\"content\":\"GET /x HTTP/1.1\\r\\nHost: i.fixture.test\\r\\n\\r\\n\",\"targetHostname\":\"i.fixture.test\",\"targetPort\":8443,\"usesHttps\":true,\"tabName\":\"agent\"}");
            check("queued".equals(sent.get("structuredContent").get("status").asString())
                    && "https://i.fixture.test:8443".equals(intruderService.get().url())
                    && intruderDraft.get().bodyText().isEmpty() && intruderDraft.get().startLine().equals("GET /x HTTP/1.1")
                    && "agent".equals(intruderCaption.get()) && draft.get() == null,
                    "confirmed Intruder send reaches Intruder, not Repeater");
            check(call(client, server, "send_to_intruder", "{\"content\":\"x\",\"targetHostname\":\"bad/host\",\"targetPort\":80,\"usesHttps\":false}")
                    .get("isError").asBoolean(), "an invalid Intruder target is refused");
            check(call(client, server, "set_proxy_intercept_state", "{\"intercepting\":true}")
                    .get("structuredContent").get("intercepting").asBoolean() && Boolean.TRUE.equals(intercepting.get()),
                    "confirmed change switches interception on");
            check(!call(client, server, "set_proxy_intercept_state", "{\"intercepting\":false}")
                    .get("structuredContent").get("intercepting").asBoolean() && Boolean.FALSE.equals(intercepting.get()),
                    "and off");
            interceptStuck.set(true);
            check(call(client, server, "set_proxy_intercept_state", "{\"intercepting\":true}")
                    .get("structuredContent").get("intercepting").asBoolean() == false,
                    "the answer is the state interception is in, not the one asked for");
            interceptStuck.set(false);
            check(call(client, server, "set_proxy_intercept_state", "{}").get("isError").asBoolean(), "the state is required");
            check(call(client, server, "set_proxy_intercept_state", "{\"intercepting\":\"yes\"}").get("isError").asBoolean(), "a boolean is required");
            check(call(client, server, "send_to_intruder", "{\"content\":\"x\",\"targetHostname\":\"h\",\"targetPort\":80,\"usesHttps\":false,\"extra\":1}")
                    .get("isError").asBoolean(), "unknown Intruder arguments are refused");
            sendTests(client, server, context);
            check(!call(client, server, "set_task_execution_engine_state", "{\"running\":false}")
                    .get("structuredContent").get("running").asBoolean() && taskPaused.get(),
                    "confirmed task state change pauses running work");
            check(call(client, server, "set_task_execution_engine_state", "{\"running\":true}")
                    .get("structuredContent").get("running").asBoolean() && !taskPaused.get(),
                    "confirmed task state change resumes paused work");
            try {
                check(call(client, server, "set_project_options", "{\"advancedScopeEditor\":true}")
                        .get("structuredContent").get("project_options").get("advancedScopeEditor").asBoolean()
                        && context.scope().include().size() == 1 && context.scope().exclude().size() == 1,
                        "project display mode preserves scope rules");
                var savedProjectOptions = call(client, server, "set_project_options",
                        "{\"keepAuditBodies\":true,\"bodyCapBytes\":16384,\"auditMemoryBytes\":2097152,"
                                + "\"webSocketMemoryBytes\":3145728,\"logOutOfScope\":false}")
                        .get("structuredContent").get("project_options");
                check(savedProjectOptions.get("keepAuditBodies").asBoolean()
                        && savedProjectOptions.get("bodyCapBytes").asInt() == 16384
                        && savedProjectOptions.get("auditMemoryBytes").asLong() == 2097152L
                        && savedProjectOptions.get("webSocketMemoryBytes").asLong() == 3145728L
                        && !savedProjectOptions.get("logOutOfScope").asBoolean(),
                        "save allowlisted project storage and logging options");
                check(call(client, server, "set_project_options",
                        "{\"logOutOfScope\":true,\"bodyCapBytes\":1001}").get("isError").asBoolean()
                        && !context.settings().getBool(opensuite.core.ProjectOptions.LOG_OUT_OF_SCOPE, true)
                        && opensuite.core.ProjectOptions.bodyCapBytes(context.settings()) == 16384,
                        "invalid project option is rejected without partial changes");
                check("Monospaced 16pt".equals(call(client, server, "set_user_options",
                        "{\"editorFontFamily\":\"Monospaced\",\"editorFontSize\":16}")
                        .get("structuredContent").get("user_options").get("editorFont").asString()), "set editor font");
                var updatedChannel = call(client, server, "set_user_options", "{\"releaseChannel\":\"Early Adopter\"}")
                        .get("structuredContent").get("user_options");
                check("Early Adopter".equals(updatedChannel.get("releaseChannel").asString())
                        && "Monospaced 16pt".equals(updatedChannel.get("editorFont").asString()),
                        "set allowlisted release channel without changing other user options");
                check(call(client, server, "set_user_options", "{\"releaseChannel\":\"Preview\"}")
                        .get("isError").asBoolean()
                        && "Early Adopter".equals(context.settings().get("updates.channel", "")),
                        "reject unlisted release channels");
                check(call(client, server, "set_user_options", "{\"rest.key\":\"changed\"}").get("isError").asBoolean()
                        && "fixture-secret".equals(context.settings().get("rest.key", "")), "other settings are rejected");
            } finally {
                context.settings().remove(opensuite.core.ProjectOptions.SCOPE_ADVANCED);
                context.settings().remove(opensuite.core.ProjectOptions.KEEP_AUDIT_BODIES);
                context.settings().remove("editor.font");
                context.settings().remove("updates.channel");
                context.settings().remove(opensuite.core.ProjectOptions.BODY_CAP_KB);
                context.settings().remove(opensuite.core.ProjectOptions.AUDIT_MEMORY_MB);
                context.settings().remove(opensuite.core.ProjectOptions.WS_MEMORY_MB);
                context.settings().remove(opensuite.core.ProjectOptions.LOG_OUT_OF_SCOPE);
                context.settings().remove("rest.key");
            }
            check(call(client, server, "get_active_editor_contents", "{}").get("isError").asBoolean(),
                    "missing active editor");
            var editorFrame = new java.util.concurrent.FutureTask<java.awt.Frame>(() -> {
                var editor = new opensuite.ui.MessageEditor(context, opensuite.ui.MessageEditor.RESPONSE, true);
                editor.setMessage(entry.service(), entry.response());
                return new javax.swing.JFrame() {
                    @Override public java.awt.Component getMostRecentFocusOwner() { return editor; }
                };
            });
            javax.swing.SwingUtilities.invokeAndWait(editorFrame);
            context.setFrame(editorFrame.get());
            try {
                check(longText.equals(call(client, server, "get_active_editor_contents", "{}")
                        .get("structuredContent").get("message").get("body").get("text").asString()),
                        "active editor text");
                String replacement = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n" + "z".repeat(7000);
                var edited = call(client, server, "set_active_editor_contents", "{\"text\":" + quoteJson(replacement) + "}");
                var editedRead = call(client, server, "get_active_editor_contents", "{}");
                check(edited.get("structuredContent").get("updated").asBoolean()
                        && edited.get("structuredContent").get("length").asInt() == replacement.length()
                        && ("z".repeat(7000).equals(editedRead.get("structuredContent").get("message").get("body").get("text").asString())),
                        "active editable message editor accepts complete replacement text beyond 5000 characters");
            } finally {
                context.setFrame(null);
                var fixtureFrame = editorFrame.get();
                javax.swing.SwingUtilities.invokeAndWait(fixtureFrame::dispose);
            }
            check(longText.equals(call(client, server, "get_organizer_item", "{\"index\":0}")
                    .get("structuredContent").get("response").get("body").get("text").asString()), "Organizer text");
            check(call(client, server, "create_repeater", "{\"id\":0}").get("isError").asBoolean()
                    && draft.get() == null, "invalid history ID");
            check("queued".equals(call(client, server, "create_repeater", "{\"id\":" + entry.number() + "}")
                    .get("structuredContent").get("status").asString()) && draft.get() == request,
                    "existing history request sent to Repeater draft sink");
            String customRequest = "POST /draft HTTP/1.1\r\nHost: draft.fixture.test\r\nContent-Length: 6000\r\n\r\n" + "x".repeat(6000);
            String customArgs = "{\"content\":" + quoteJson(customRequest)
                    + ",\"targetHostname\":\"draft.fixture.test\",\"targetPort\":8443,\"usesHttps\":true,\"tabName\":\"MCP draft\"}";
            var customDraftResult = call(client, server, "create_repeater_tab", customArgs);
            check("queued".equals(customDraftResult.get("structuredContent").get("status").asString())
                    && customDraftResult.get("structuredContent").get("target").asString().equals("https://draft.fixture.test:8443")
                    && java.util.Arrays.equals(customRequest.getBytes(java.nio.charset.StandardCharsets.UTF_8), draft.get().raw())
                    && draftService.get().equals(new HttpService("draft.fixture.test", 8443, true))
                    && "MCP draft".equals(draftCaption.get()),
                    "custom HTTP request opens as an exact unsent Repeater draft beyond 5000 characters");
            String http2Body = "h".repeat(6000);
            String http2Args = "{\"pseudoHeaders\":{\":method\":\"POST\",\":path\":\"/h2\",\":scheme\":\"https\",\":authority\":\"h2.fixture.test:9443\"},"
                    + "\"headers\":{\"content-type\":\"text/plain\"},\"requestBody\":" + quoteJson(http2Body)
                    + ",\"targetHostname\":\"h2.fixture.test\",\"targetPort\":9443,\"usesHttps\":true,\"tabName\":\"H2 draft\"}";
            var http2DraftResult = call(client, server, "create_repeater_tab_http2", http2Args);
            String expectedHttp2Draft = "POST /h2 HTTP/1.1\r\nHost: h2.fixture.test:9443\r\ncontent-type: text/plain\r\n\r\n" + http2Body;
            check("HTTP/2".equals(http2DraftResult.get("structuredContent").get("mode").asString())
                    && expectedHttp2Draft.equals(new String(draft.get().raw(), java.nio.charset.StandardCharsets.UTF_8))
                    && draftMode.get() == opensuite.core.HttpMode.HTTP_2
                    && "H2 draft".equals(draftCaption.get()),
                    "HTTP/2 pseudo-headers and full body open in an HTTP/2 Repeater draft");
            var lastDraft = draft.get();
            check(call(client, server, "create_repeater_tab", "{\"content\":\"GET / HTTP/1.1\",\"targetHostname\":\"bad/host\",\"targetPort\":80,\"usesHttps\":false}")
                    .get("isError").asBoolean() && draft.get() == lastDraft,
                    "invalid custom Repeater target is rejected without opening a draft");
            check(call(client, server, "create_repeater_tab_http2", "{\"pseudoHeaders\":{\":method\":\"GET\",\":path\":\"/\",\":authority\":\"other.test\"},\"headers\":{},\"requestBody\":\"\",\"targetHostname\":\"h2.fixture.test\",\"targetPort\":443,\"usesHttps\":true}")
                    .get("isError").asBoolean() && draft.get() == lastDraft,
                    "mismatched HTTP/2 authority is rejected without opening a draft");
            var invalid = send(client, authenticated(server).POST(HttpRequest.BodyPublishers.ofString("{\"method\":\"ping\"}")));
            check(invalid.statusCode() == 400 && JsonValue.parse(invalid.body()).get("error").get("code").asInt() == -32600,
                    "malformed request");
        } catch (Exception e) {
            throw new AssertionError("MCP HTTP integration", e);
        }
    }

    private static void checkModern(HttpClient client, McpServer server) throws Exception {
        var discovery = modern(client, server, "server/discover", "server/discover", "2026-07-28", null, "");
        var result = JsonValue.parse(discovery.body()).get("result");
        check(discovery.statusCode() == 200 && "complete".equals(result.get("resultType").asString())
                && "2026-07-28".equals(result.get("supportedVersions").at(0).asString()), "2026 discovery");
        var calls = modern(client, server, "tools/list", "tools/list", "2026-07-28", null, "");
        check(calls.statusCode() == 200 && JsonValue.parse(calls.body()).get("result").get("ttlMs").asInt() == 0,
                "2026 tool list cache metadata");
        String args = ",\"name\":\"url_encode\",\"arguments\":{\"text\":\"a b\"}";
        var call = modern(client, server, "tools/call", "tools/call", "2026-07-28", "=?base64?dXJsX2VuY29kZQ==?=", args);
        check(call.statusCode() == 200 && "a+b".equals(JsonValue.parse(call.body()).get("result")
                .get("structuredContent").get("text").asString()), "2026 call with encoded routing name");
        var mismatch = modern(client, server, "tools/call", "tools/call", "2026-07-28", "url_decode", args);
        check(mismatch.statusCode() == 400 && JsonValue.parse(mismatch.body()).get("error").get("code").asInt() == -32020,
                "2026 mismatched routing header");
        var unsupported = modern(client, server, "server/discover", "server/discover", "2099-01-01", null, "");
        check(unsupported.statusCode() == 400 && JsonValue.parse(unsupported.body()).get("error").get("code").asInt() == -32022,
                "unsupported protocol version");
    }

    private static HttpResponse<String> modern(HttpClient client, McpServer server, String method,
                                                String methodHeader, String version, String name, String args) throws Exception {
        var builder = authenticated(server).header("MCP-Protocol-Version", version).header("Mcp-Method", methodHeader);
        if (name != null) builder.header("Mcp-Name", name);
        String request = """
                {"jsonrpc":"2.0","id":5,"method":"%s","params":{
                "_meta":{"io.modelcontextprotocol/protocolVersion":"%s","io.modelcontextprotocol/clientCapabilities":{}}%s}}
                """.formatted(method, version, args);
        return send(client, builder.POST(HttpRequest.BodyPublishers.ofString(request)));
    }

    /** A one-answer server that remembers the request it was sent. */
    private static final class Echo implements AutoCloseable {
        final java.net.ServerSocket socket;
        final java.util.concurrent.atomic.AtomicReference<String> got = new java.util.concurrent.atomic.AtomicReference<>();
        Echo() throws Exception { this("pong"); }
        Echo(String body) throws Exception {
            socket = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> {
                try (var c = socket.accept()) {
                    var in = c.getInputStream();
                    var head = new StringBuilder();
                    int b, state = 0;
                    while (state < 4 && (b = in.read()) >= 0) {
                        head.append((char) b);
                        if ((state == 0 || state == 2) && b == 13) state++;
                        else if ((state == 1 || state == 3) && b == 10) state++;
                        else state = 0;
                    }
                    got.set(head.toString());
                    c.getOutputStream().write(("HTTP/1.1 201 Created\r\nContent-Type: text/plain\r\nX-Seen: yes\r\nContent-Length: "
                            + body.length() + "\r\nConnection: close\r\n\r\n" + body).getBytes());
                } catch (Exception ignored) {}
            }, "mcp-echo");
            t.setDaemon(true);
            t.start();
        }
        int port() { return socket.getLocalPort(); }
        @Override public void close() throws Exception { socket.close(); }
    }

    private static void sendTests(HttpClient client, McpServer server, SuiteContext context) throws Exception {
        int before = context.store().all().size();
        try (var echo = new Echo()) {
            var out = call(client, server, "send_http1_request", "{\"content\":\"POST /ping HTTP/1.1\\r\\nHost: 127.0.0.1\\r\\nContent-Length: 2\\r\\n\\r\\nhi\","
                    + "\"targetHostname\":\"127.0.0.1\",\"targetPort\":" + echo.port() + ",\"usesHttps\":false}");
            var result = out.get("structuredContent");
            check(result != null && result.get("response").raw().contains("pong") && result.get("response").raw().contains("X-Seen")
                    && result.get("status").asInt() == 201, "the response comes back to the agent");
            check(echo.got.get() != null && echo.got.get().startsWith("POST /ping HTTP/1.1"), "the request is sent as written");
        }
        check(context.store().all().size() == before + 1
                && "mcp".equals(context.store().all().get(context.store().all().size() - 1).tool()),
                "what an agent sent is in the history, marked as from MCP");
        check(call(client, server, "send_http1_request", "{\"content\":\"GET / HTTP/1.1\\r\\n\\r\\n\",\"targetHostname\":\"127.0.0.1\",\"targetPort\":1,\"usesHttps\":false}")
                .get("isError").asBoolean(), "a refused connection is an error the agent sees");
        check(call(client, server, "send_http1_request", "{\"content\":\"x\",\"targetHostname\":\"bad host\",\"targetPort\":80,\"usesHttps\":false}")
                .get("isError").asBoolean(), "an invalid target is refused before anything is sent");
        check(call(client, server, "send_http2_request", "{\"pseudoHeaders\":{\":method\":\"GET\",\":path\":\"x\"},\"headers\":{},\"requestBody\":\"\",\"targetHostname\":\"127.0.0.1\",\"targetPort\":80,\"usesHttps\":false}")
                .get("isError").asBoolean(), "an HTTP/2 path must start with a slash");
        var asked = new java.util.concurrent.atomic.AtomicReference<String>();
        server.setToolCallAuthorizer((who, tool, detail) -> { asked.set(tool + "|" + detail); return true; });
        try (var echo = new Echo("x".repeat((1 << 20) + 500))) {
            var big = call(client, server, "send_http1_request", "{\"content\":\"GET /big HTTP/1.1\\r\\nHost: h\\r\\n\\r\\n\",\"targetHostname\":\"127.0.0.1\",\"targetPort\":" + echo.port() + ",\"usesHttps\":false}")
                    .get("structuredContent");
            check(big.get("bodyTruncated").asBoolean() && big.get("response").get("body").get("text").asString().length() == (1 << 20),
                    "a very large reply is cut for the agent");
        }
        check(asked.get().startsWith("send_http1_request|http://127.0.0.1:") && asked.get().contains("\nGET /big HTTP/1.1\nHost: h\n"),
                "the question names the target and shows the whole request: " + asked.get());
        check(asked.get().contains("Note: the Host header says h, but the request goes to 127.0.0.1:"), "and says when the Host header names another place: " + asked.get());
        try (var echo = new Echo()) {
            call(client, server, "send_http1_request", "{\"content\":\"POST /p HTTP/1.1\\r\\nHost: 127.0.0.1\\r\\nX-Token: secret-header\\r\\nContent-Length: 9\\r\\n\\r\\nbody-text\","
                    + "\"targetHostname\":\"127.0.0.1\",\"targetPort\":" + echo.port() + ",\"usesHttps\":false}");
            check(asked.get().contains("X-Token: secret-header") && asked.get().contains("body-text") && !asked.get().contains("Note: the Host"),
                    "headers and body are shown, and no note when the Host header matches: " + asked.get());
        }
        String longRequest = McpServer.describe(new opensuite.core.HttpService("h", 80, false),
                new opensuite.core.HttpMessage(("POST / HTTP/1.1\r\nHost: h\r\n\r\n" + "z".repeat(McpServer.MOST_SHOWN * 2)).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        check(longRequest.length() < McpServer.MOST_SHOWN + 200 && longRequest.contains("more characters not shown"),
                "a long request is cut and the rest is counted");
        String q = McpService.question("agent", "send_http1_request", "http://127.0.0.1:80\n<html><img src='http://127.0.0.1:9/x'>\r<HTML>b");
        check(q.lines().noneMatch(javax.swing.plaf.basic.BasicHTML::isHTMLString) && q.contains("<img src='http://127.0.0.1:9/x'>"),
                "a request line written as markup is shown as written in the question, never drawn: " + q);
        server.setToolCallAuthorizer((who, tool, detail) -> false);
        check("User denied this request.".equals(textOf(call(client, server, "send_http1_request",
                "{\"content\":\"GET / HTTP/1.1\\r\\n\\r\\n\",\"targetHostname\":\"127.0.0.1\",\"targetPort\":9,\"usesHttps\":false}"))),
                "a refused send says so");
        server.setToolCallAuthorizer((who, tool, detail) -> true);
        try (var echo = new Echo()) {
            var out = call(client, server, "send_http2_request", "{\"pseudoHeaders\":{\":method\":\"GET\",\":path\":\"/h2\"},\"headers\":{\"X-A\":\"b\"},\"requestBody\":\"\","
                    + "\"targetHostname\":\"127.0.0.1\",\"targetPort\":" + echo.port() + ",\"usesHttps\":false}");
            check(out.get("structuredContent") != null && out.get("structuredContent").get("response").raw().contains("pong")
                    && echo.got.get().contains("/h2"), "an HTTP/2 send reaches the target (over HTTP/1.1 when the server cannot speak it)");
        }
    }

    private static String textOf(JsonValue result) { return result.get("content").at(0).get("text").asString(); }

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
        return request(server).header("Authorization", "Bearer " + token);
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

    private static String quoteJson(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n") + "\"";
    }

    @SuppressWarnings("unchecked")
    private static void cacheInteraction(java.lang.reflect.Field field, opensuite.oast.Collaborator collaborator,
                                         opensuite.oast.Interaction interaction) throws IllegalAccessException {
        ((java.util.List<opensuite.oast.Interaction>) field.get(collaborator)).add(interaction);
    }

    private static byte[] gzip(String text) {
        return gzip(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static byte[] gzip(byte[] input) {
        try {
            var bytes = new java.io.ByteArrayOutputStream();
            try (var gzip = new java.util.zip.GZIPOutputStream(bytes)) {
                gzip.write(input);
            }
            return bytes.toByteArray();
        } catch (java.io.IOException e) {
            throw new AssertionError("Could not create compressed MCP fixture", e);
        }
    }

    private static byte[] deflate(String text) {
        try {
            var bytes = new java.io.ByteArrayOutputStream();
            try (var deflate = new java.util.zip.DeflaterOutputStream(bytes)) {
                deflate.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return bytes.toByteArray();
        } catch (java.io.IOException e) {
            throw new AssertionError("Could not create deflate MCP fixture", e);
        }
    }
}
