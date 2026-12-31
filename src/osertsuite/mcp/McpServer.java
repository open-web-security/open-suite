package osertsuite.mcp;

import osertsuite.core.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import osertsuite.core.SuiteContext;
import osertsuite.core.JsonValue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Set;

/**
 * Local, stateless MCP Streamable HTTP transport for the current project. A client is known by its agent's token: an agent that is
 * paused is refused, sees only the tools it may use, and each call it makes is put on its record. Calls that change something in
 * OSERT Suite are asked about first.
 */
public final class McpServer implements AutoCloseable {
    private static final String VERSION = "2025-11-25";
    private static final Set<String> VERSIONS = Set.of(VERSION, "2025-06-18", "2025-03-26");
    private static final String MODERN_VERSION = "2026-07-28";
    private static final String SUPPORTED_VERSIONS = "[\"2026-07-28\",\"2025-11-25\",\"2025-06-18\",\"2025-03-26\"]";
    private static final String SERVER_INFO = "{\"name\":\"osert-suite\",\"version\":\"1.0.0\"}";
    private static final String CACHE_HINTS = "\"ttlMs\":0,\"cacheScope\":\"private\"";
    /** Room for a request with a large body or long cookies, which an agent sends whole. */
    private static final int REQUEST_LIMIT = 4 * 1024 * 1024;
    private static final String EMPTY_SCHEMA = """
            {"type":"object","properties":{},"additionalProperties":false}
            """;
    private static final String PROJECT_OPTIONS_SCHEMA = """
            {"type":"object","properties":{
              "advancedScopeEditor":{"type":"boolean"},"keepAuditBodies":{"type":"boolean"},
              "bodyCapBytes":{"type":"integer","minimum":0,"maximum":1073741824,"multipleOf":1024},
              "auditMemoryBytes":{"type":"integer","minimum":1048576,"maximum":1073741824,"multipleOf":1048576},
              "webSocketMemoryBytes":{"type":"integer","minimum":1048576,"maximum":1073741824,"multipleOf":1048576},
              "logOutOfScope":{"type":"boolean"}},"minProperties":1,"additionalProperties":false}
            """;
    private static final String USER_OPTIONS_SCHEMA = """
            {"type":"object","properties":{
              "editorFontFamily":{"type":"string","minLength":1},
              "editorFontSize":{"type":"integer","minimum":6,"maximum":40},
              "releaseChannel":{"type":"string","enum":["Stable","Early Adopter"]}},
             "anyOf":[{"required":["editorFontFamily","editorFontSize"]},{"required":["releaseChannel"]}],
             "dependentRequired":{"editorFontFamily":["editorFontSize"],"editorFontSize":["editorFontFamily"]},
             "additionalProperties":false}
            """;
    private static final String PAGE_SCHEMA = """
            {"type":"object","properties":{
              "offset":{"type":"integer","minimum":0,"default":0},
              "limit":{"type":"integer","minimum":1,"maximum":200,"default":50},
              "count":{"type":"integer","minimum":1,"maximum":200,"description":"Alternative to limit."},
              "search":{"type":"string","description":"Case-insensitive search in the listed metadata."},
              "regex":{"type":"boolean","default":false,"description":"Interpret search as a regular expression."},
              "searchContent":{"type":"boolean","default":false,"description":"Also search recorded text when available."}},
             "additionalProperties":false}
            """;
    private static final String COMPAT_PAGE_SCHEMA = """
            {"type":"object","properties":{"count":{"type":"integer","minimum":1,"maximum":200},
              "offset":{"type":"integer","minimum":0}},"required":["count","offset"],"additionalProperties":false}
            """;
    private static final String COMPAT_REGEX_SCHEMA = """
            {"type":"object","properties":{"count":{"type":"integer","minimum":1,"maximum":200},
              "offset":{"type":"integer","minimum":0},"regex":{"type":"string"}},
              "required":["count","offset","regex"],"additionalProperties":false}
            """;
    private static final String ID_SCHEMA = """
            {"type":"object","properties":{"id":{"type":"integer","minimum":1}},
             "required":["id"],"additionalProperties":false}
            """;
    private static final String FRAME_SCHEMA = """
            {"type":"object","properties":{"index":{"type":"integer","minimum":0}},
             "required":["index"],"additionalProperties":false}
            """;
    private static final String REPEATER_TAB_SCHEMA = """
            {"type":"object","properties":{
              "content":{"type":"string"},"targetHostname":{"type":"string","minLength":1},
              "targetPort":{"type":"integer","minimum":1,"maximum":65535},"usesHttps":{"type":"boolean"},
              "tabName":{"type":"string"}},
             "required":["content","targetHostname","targetPort","usesHttps"],"additionalProperties":false}
            """;
    /** The two choices every tool that opens a Repeater tab has besides its own. */
    private static final String SEND_FIELDS = """
            "send":{"type":"boolean","default":false,"description":"Press Send in the new tab and return the response."},
              "timeoutSeconds":{"type":"integer","minimum":1,"maximum":600,"default":60}""";
    private static final String HISTORY_REPEATER_SCHEMA = """
            {"type":"object","properties":{"id":{"type":"integer","minimum":1},
              %s},"required":["id"],"additionalProperties":false}
            """.formatted(SEND_FIELDS);
    private static final String REPEATER_OPEN_SCHEMA = REPEATER_TAB_SCHEMA.replace("\"tabName\":{\"type\":\"string\"}},",
            "\"tabName\":{\"type\":\"string\"}," + SEND_FIELDS + "},");
    private static final String TAB_ID_SCHEMA = """
            {"type":"object","properties":{"tabId":{"type":"integer","minimum":1}},
             "required":["tabId"],"additionalProperties":false}
            """;
    private static final String REPEATER_EDIT_SCHEMA = """
            {"type":"object","properties":{"tabId":{"type":"integer","minimum":1},
              "content":{"type":"string","description":"The whole new request."},
              "targetHostname":{"type":"string","minLength":1},"targetPort":{"type":"integer","minimum":1,"maximum":65535},
              "usesHttps":{"type":"boolean"},"mode":{"type":"string","enum":["HTTP_1","HTTP_2","HTTP_2_IGNORE_ALPN","AUTO"]},
              "tabName":{"type":"string","minLength":1}},"required":["tabId"],"minProperties":2,"additionalProperties":false}
            """;
    private static final String REPEATER_SEND_SCHEMA = """
            {"type":"object","properties":{"tabId":{"type":"integer","minimum":1},
              "content":{"type":"string","description":"Put this whole request in the tab first."},
              "timeoutSeconds":{"type":"integer","minimum":1,"maximum":600,"default":60}},
             "required":["tabId"],"additionalProperties":false}
            """;
    private static final String EDITOR_CONTENT_SCHEMA = """
            {"type":"object","properties":{"text":{"type":"string"}},
             "required":["text"],"additionalProperties":false}
            """;
    private static final String REPEATER_HTTP2_SCHEMA = """
            {"type":"object","properties":{
              "pseudoHeaders":{"type":"object","additionalProperties":{"type":"string"}},
              "headers":{"type":"object","additionalProperties":{"type":"string"}},
              "requestBody":{"type":"string"},"targetHostname":{"type":"string","minLength":1},
              "targetPort":{"type":"integer","minimum":1,"maximum":65535},"usesHttps":{"type":"boolean"},
              "tabName":{"type":"string"}},
             "required":["pseudoHeaders","headers","requestBody","targetHostname","targetPort","usesHttps"],
             "additionalProperties":false}
            """;
    private static final String REPEATER_HTTP2_OPEN_SCHEMA = REPEATER_HTTP2_SCHEMA.replace("\"tabName\":{\"type\":\"string\"}},",
            "\"tabName\":{\"type\":\"string\"}," + SEND_FIELDS + "},");
    private static final String COLLABORATOR_PAYLOAD_SCHEMA = """
            {"type":"object","properties":{"customData":{"type":"string","maxLength":29,
             "pattern":"^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?$"}},"additionalProperties":false}
            """;
    private static final String COLLABORATOR_INTERACTIONS_SCHEMA = """
            {"type":"object","properties":{"payloadId":{"type":"string","minLength":1},
              "offset":{"type":"integer","minimum":0,"default":0},
              "limit":{"type":"integer","minimum":1,"maximum":200,"default":50},
              "count":{"type":"integer","minimum":1,"maximum":200}},"additionalProperties":false}
            """;
    private static final String TASK_STATE_SCHEMA = """
            {"type":"object","properties":{"running":{"type":"boolean"}},
             "required":["running"],"additionalProperties":false}
            """;
    private static final String INTERCEPT_SCHEMA = """
            {"type":"object","properties":{"intercepting":{"type":"boolean"}},
             "required":["intercepting"],"additionalProperties":false}
            """;
    private static final String TEXT_SCHEMA = """
            {"type":"object","properties":{"text":{"type":"string"},"content":{"type":"string"}},
             "oneOf":[{"required":["text"]},{"required":["content"]}],
             "additionalProperties":false}
            """;
    private static final String RANDOM_SCHEMA = """
            {"type":"object","properties":{"length":{"type":"integer","minimum":1},
             "characters":{"type":"string","minLength":1},"characterSet":{"type":"string","minLength":1}},
             "required":["length"],"oneOf":[{"required":["characters"]},{"required":["characterSet"]}],
             "additionalProperties":false}
            """;

    private record Tool(String name, String description, String schema, boolean readOnly) {
        String definition() {
            return """
                    {"name":"%s","description":"%s","inputSchema":%s,
                     "annotations":{"readOnlyHint":%s,"destructiveHint":false,"openWorldHint":%s}}
                    """.formatted(name, description, schema, readOnly, sends(name));
        }
    }

    private static final List<Tool> TOOLS = List.of(
            new Tool("get_http_traffics", "List HTTP history metadata. Use nextOffset to continue.", PAGE_SCHEMA, true),
            new Tool("get_websocket_traffics", "List captured WebSocket frame metadata. Use nextOffset to continue.", PAGE_SCHEMA, true),
            new Tool("get_http_traffic", "Read one captured HTTP exchange by history ID.", ID_SCHEMA, true),
            new Tool("get_websocket_traffic", "Read one captured WebSocket frame by its current history index.", FRAME_SCHEMA, true),
            new Tool("get_organizer_items", "List saved Organizer items. Use nextOffset to continue.", PAGE_SCHEMA, true),
            new Tool("get_organizer_item", "Read a saved Organizer item by its current list index.", FRAME_SCHEMA, true),
            new Tool("get_proxy_http_history", "Read captured HTTP history with messages.", COMPAT_PAGE_SCHEMA, true),
            new Tool("get_proxy_http_history_regex", "Search HTTP history and include matching messages.", COMPAT_REGEX_SCHEMA, true),
            new Tool("get_proxy_websocket_history", "Read WebSocket history with frame payloads.", COMPAT_PAGE_SCHEMA, true),
            new Tool("get_proxy_websocket_history_regex", "Search WebSocket history and include matching payloads.", COMPAT_REGEX_SCHEMA, true),
            new Tool("get_organizer_items_regex", "Search Organizer items and include matching messages.", COMPAT_REGEX_SCHEMA, true),
            new Tool("get_scanner_issues", "List recorded scanner findings. Use nextOffset to continue.", PAGE_SCHEMA, true),
            new Tool("get_scanner_issue", "Read the description and remediation of a recorded finding by list index.", FRAME_SCHEMA, true),
            new Tool("generate_collaborator_payload", "Generate a Collaborator payload host and ID from the running session.", COLLABORATOR_PAYLOAD_SCHEMA, true),
            new Tool("get_collaborator_interactions", "Read recorded Collaborator callbacks, optionally filtered by payloadId.", COLLABORATOR_INTERACTIONS_SCHEMA, true),
            new Tool("output_project_options", "Read project storage and scope options.", EMPTY_SCHEMA, true),
            new Tool("output_user_options", "Read editor font and release channel preferences.", EMPTY_SCHEMA, true),
            new Tool("set_project_options", "Save allowlisted project storage, logging, and scope-editor options.", PROJECT_OPTIONS_SCHEMA, false),
            new Tool("set_user_options", "Save the message editor font or release channel preference.", USER_OPTIONS_SCHEMA, false),
            new Tool("set_task_execution_engine_state", "Pause or resume all running OSERT Suite tasks.", TASK_STATE_SCHEMA, false),
            new Tool("get_active_editor_contents", "Read the most recently focused HTTP message editor in the main window.", EMPTY_SCHEMA, true),
            new Tool("set_active_editor_contents", "Replace the contents of the focused editable HTTP message editor.", EDITOR_CONTENT_SCHEMA, false),
            new Tool("url_encode", "Form-URL encode UTF-8 text.", TEXT_SCHEMA, true),
            new Tool("url_decode", "Decode form-URL encoded UTF-8 text.", TEXT_SCHEMA, true),
            new Tool("base64_encode", "Base64 encode UTF-8 text.", TEXT_SCHEMA, true),
            new Tool("base64_decode", "Decode Base64 as UTF-8 text, preserving binary as Base64.", TEXT_SCHEMA, true),
            new Tool("generate_random_string", "Generate random text from the supplied characters.", RANDOM_SCHEMA, true),
            new Tool("create_repeater", "Open an existing HTTP history entry in a new Repeater tab. With send, press Send there and return the response.", HISTORY_REPEATER_SCHEMA, false),
            new Tool("create_repeater_tab", "Open the supplied HTTP/1.1 request in a new Repeater tab. With send, press Send there and return the response.", REPEATER_OPEN_SCHEMA, false),
            new Tool("send_to_intruder", "Open the supplied HTTP/1.1 request as an unsent Intruder tab.", REPEATER_TAB_SCHEMA, false),
            new Tool("send_http1_request", "Send the supplied HTTP/1.1 request to the target and return the response. Sends traffic to a real server; no cookies, redirects or session rules are applied, and the request goes as written.", REPEATER_TAB_SCHEMA, false),
            new Tool("send_http2_request", "Send the supplied HTTP/2 request to the target and return the response. Sends traffic to a real server; no cookies, redirects or session rules are applied.", REPEATER_HTTP2_SCHEMA, false),
            new Tool("set_proxy_intercept_state", "Switch Proxy message interception on or off. While on, the browser's requests wait in Proxy until the user forwards them; switching off forwards what is held.", INTERCEPT_SCHEMA, false),
            new Tool("create_repeater_tab_http2", "Open the supplied HTTP/2 request in a new HTTP/2 Repeater tab. With send, press Send there and return the response.", REPEATER_HTTP2_OPEN_SCHEMA, false),
            new Tool("repeater_list_tabs", "List Repeater's tabs: id, title, group, target, request line, status and how many times each was sent.", EMPTY_SCHEMA, true),
            new Tool("repeater_get_tab", "Read a Repeater tab: its request, its latest response and its status.", TAB_ID_SCHEMA, true),
            new Tool("repeater_send", "Press Send in a Repeater tab, optionally putting a new request in it first, and return the response. Sends traffic to a real server, as the tab's own settings say.", REPEATER_SEND_SCHEMA, false),
            new Tool("repeater_edit_tab", "Change a Repeater tab without sending it: its request, target, protocol or name.", REPEATER_EDIT_SCHEMA, false),
            new Tool("repeater_select_tab", "Open Repeater on this tab.", TAB_ID_SCHEMA, false),
            new Tool("repeater_close_tab", "Close a Repeater tab. The last one stays.", TAB_ID_SCHEMA, false),
            new Tool("repeater_cancel", "Press Cancel in a Repeater tab whose request is still out.", TAB_ID_SCHEMA, false));

    private final HttpServer server;
    private final java.util.concurrent.ExecutorService workers;
    private final SuiteContext context;
    private final Agents agents;
    /** Asked before a call that changes something: the agent's name and the tool. Nothing is changed unless it says yes. */
    /** What is asked before a changing call: the agent, the tool, and a line on what this call would do ("" when it needs none). */
    public interface ToolAuthorizer { boolean allow(String agent, String tool, String detail); }

    private volatile ToolAuthorizer toolCallAuthorizer = (agent, tool, detail) -> false;

    public McpServer(SuiteContext context, int port, Agents agents) throws IOException {
        this.context = context;
        this.agents = agents;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
        workers = java.util.concurrent.Executors.newFixedThreadPool(4, Thread.ofVirtual().factory());
        server.setExecutor(workers);
        server.createContext("/mcp", this::handle);
        server.start();
    }

    public String endpoint() { return "http://" + authority() + "/mcp"; }
    public int port() { return server.getAddress().getPort(); }

    /** What is asked before a call that changes something; with none, every such call is refused. */
    public void setToolCallAuthorizer(java.util.function.BiPredicate<String, String> authorizer) {
        setToolCallAuthorizer(authorizer == null ? null : (agent, tool, detail) -> authorizer.test(agent, tool));
    }

    public void setToolCallAuthorizer(ToolAuthorizer authorizer) {
        toolCallAuthorizer = authorizer == null ? (agent, tool, detail) -> false : authorizer;
    }

    /** Whether a tool sends a request to a server outside OSERT Suite, as opposed to reading or changing what is held here. */
    public static boolean sends(String tool) {
        return tool.equals("send_http1_request") || tool.equals("send_http2_request") || tool.equals("repeater_send");
    }

    public static List<String> toolSummaries() {
        return TOOLS.stream().map(tool -> tool.name() + (sends(tool.name()) ? ": sends a request to the target"
                : tool.readOnly() ? ": read-only" : ": changes local state")).toList();
    }

    /** Every tool, in the order they are listed. */
    public static List<String> toolNames() { return TOOLS.stream().map(Tool::name).toList(); }

    /** Whether the tool only reads. */
    public static boolean readOnly(String tool) { return TOOLS.stream().anyMatch(t -> t.name().equals(tool) && t.readOnly()); }

    /** What the tool does, as its listing says. */
    public static String description(String tool) {
        return TOOLS.stream().filter(t -> t.name().equals(tool)).map(Tool::description).findFirst().orElse("");
    }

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
            Agents.Agent agent = authorization != null && authorization.startsWith("Bearer ")
                    ? agents.byToken(authorization.substring("Bearer ".length()).strip()) : null;
            if (agent == null) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                respond(exchange, 401, null);
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                respond(exchange, 405, null);
                return;
            }
            byte[] data = exchange.getRequestBody().readNBytes(REQUEST_LIMIT + 1);
            if (data.length > REQUEST_LIMIT) {
                respond(exchange, 413, null);
                return;
            }
            Reply reply = dispatch(new String(data, StandardCharsets.UTF_8), headers, agent);
            respond(exchange, reply.status(), reply.body());
        }
    }

    private record Reply(int status, String body) {}

    private Reply dispatch(String body, com.sun.net.httpserver.Headers headers, Agents.Agent agent) {
        JsonValue request;
        try {
            request = JsonValue.parse(body);
        } catch (RuntimeException | StackOverflowError e) {
            return new Reply(400, error("null", -32700, "Parse error"));
        }
        if (!request.isObject() || !body.strip().equals(request.raw())
                || !"2.0".equals(string(request.get("jsonrpc"))) || string(request.get("method")) == null) {
            return new Reply(400, error("null", -32600, "Invalid request"));
        }
        JsonValue id = request.get("id");
        if (id != null && !id.isNumber() && !id.isString()) {
            return new Reply(400, error("null", -32600, "Invalid request ID"));
        }
        String requestId = id == null ? "null" : id.raw();
        JsonValue params = request.get("params");
        String method = request.get("method").asString();
        String metaVersion = protocolVersion(request);
        String headerVersion = headers.getFirst("MCP-Protocol-Version");
        boolean modern = metaVersion != null || MODERN_VERSION.equals(headerVersion) || "server/discover".equals(method);
        if (modern) {
            String name = routedName(request);
            if (metaVersion == null || !metaVersion.equals(headerVersion) || !method.equals(headers.getFirst("Mcp-Method"))
                    || (requiresName(method) && (name == null || !name.equals(decodeHeaderName(headers.getFirst("Mcp-Name")))))) {
                return new Reply(400, error(requestId, -32020, "Header mismatch"));
            }
            if (!MODERN_VERSION.equals(metaVersion)) return unsupportedVersion(requestId, metaVersion);
        } else if (headerVersion != null && !VERSIONS.contains(headerVersion)) {
            return unsupportedVersion(requestId, headerVersion);
        }
        if (id == null) return new Reply(202, null);
        String result = switch (method) {
            case "server/discover" -> "{\"supportedVersions\":" + SUPPORTED_VERSIONS
                    + ",\"capabilities\":{\"tools\":{}}," + CACHE_HINTS + "}";
            case "initialize" -> modern ? null : initialize(params);
            case "ping" -> modern ? null : "{}";
            case "tools/list" -> "{\"tools\":[" + toolList(agent) + "]" + (modern ? "," + CACHE_HINTS : "") + "}";
            case "tools/call" -> call(params, agent);
            default -> null;
        };
        if (result == null) return new Reply(modern ? 404 : 200, error(requestId, -32601, "Method not found"));
        if (modern) {
            String metadata = "\"resultType\":\"complete\",\"_meta\":{\"io.modelcontextprotocol/serverInfo\":" + SERVER_INFO + "}";
            result = "{" + metadata + (result.equals("{}") ? "}" : "," + result.substring(1));
        }
        return new Reply(200, "{\"jsonrpc\":\"2.0\",\"id\":" + requestId + ",\"result\":" + result + "}");
    }

    static String protocolVersion(JsonValue request) {
        var params = request.get("params");
        var meta = params == null ? null : params.get("_meta");
        return meta == null ? null : string(meta.get("io.modelcontextprotocol/protocolVersion"));
    }

    static String routedName(JsonValue request) {
        var params = request.get("params");
        if (params == null) return null;
        return string(params.get("resources/read".equals(string(request.get("method"))) ? "uri" : "name"));
    }

    static boolean requiresName(String method) {
        return Set.of("tools/call", "resources/read", "prompts/get").contains(method);
    }

    private static String decodeHeaderName(String header) {
        if (header == null || !header.startsWith("=?base64?") || !header.endsWith("?=")) return header;
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(
                    Base64.getDecoder().decode(header.substring(9, header.length() - 2)))).toString();
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException e) {
            return null;
        }
    }

    private static Reply unsupportedVersion(String id, String version) {
        return new Reply(400, """
                {"jsonrpc":"2.0","id":%s,"error":{"code":-32022,"message":"Unsupported protocol version",
                "data":{"supported":%s,"requested":%s}}}
                """.formatted(id, SUPPORTED_VERSIONS, Json.quote(version)));
    }

    private static String initialize(JsonValue params) {
        String requested = params == null ? null : string(params.get("protocolVersion"));
        String version = requested != null && VERSIONS.contains(requested) ? requested : VERSION;
        return """
                {"protocolVersion":"%s","capabilities":{"tools":{}},
                 "serverInfo":{"name":"osert-suite","version":"1.0.0"}}
                """.formatted(version);
    }

    /** The tools this agent may use, as the listing gives them. */
    private static String toolList(Agents.Agent agent) {
        return String.join(",", TOOLS.stream().filter(t -> agent.mayUse(t.name())).map(Tool::definition).toList());
    }

    private String call(JsonValue params, Agents.Agent agent) {
        JsonValue arguments = params == null ? null : params.get("arguments");
        if (arguments != null && !arguments.isObject()) return toolError("Expected an object for arguments.");
        String name = params == null ? null : string(params.get("name"));
        if (name == null) return toolError("Missing tool name.");
        Tool definition = TOOLS.stream().filter(tool -> tool.name().equals(name)).findFirst().orElse(null);
        if (definition == null) return toolError("Unknown tool.");
        if (agents.refused(agent)) {
            agents.record(agent, name, "Refused: paused");
            return toolError("This agent is paused in OSERT Suite.");
        }
        if (!agent.mayUse(name)) {
            agents.record(agent, name, "Refused: tool switched off");
            return toolError("This tool is switched off for this agent in OSERT Suite.");
        }
        // A tab is read before the person is asked, and only worked on after a yes while it still is as they were shown it.
        osertsuite.core.RepeaterControl.TabInfo tab = null;
        if (!definition.readOnly()) {
            String about;
            try {
                if (opensToSend(name, arguments) && !agent.mayUse("repeater_send"))
                    throw new Refused("repeater_send is switched off for this agent in OSERT Suite, so a tab can only be opened without send.");
                tab = askedTab(name, arguments);
                about = tab == null ? detail(name, arguments) : aboutTab(name, arguments, tab);
            } catch (Refused | IllegalArgumentException e) {
                String why = e instanceof Refused ? e.getMessage() : "Invalid tool arguments.";
                agents.record(agent, name, "Refused: " + why);
                return toolError(why);
            }
            boolean allowed;
            try {
                allowed = toolCallAuthorizer.allow(agent.name(), name, about);
            } catch (RuntimeException e) {
                allowed = false;
            }
            if (!allowed) {
                agents.record(agent, name, "Denied");
                return toolError(sends(name) ? "User denied this request." : "User denied this local change.");
            }
        }
        agents.record(agent, name, "Done");
        try {
            return switch (name) {
                case "get_http_traffics" -> page(arguments, context.store().all(), McpServer::httpRow,
                        (entry, filter) -> McpContent.matches(filter, entry.request()) || McpContent.matches(filter, entry.response()));
                case "get_websocket_traffics" -> page(arguments, context.wsStore().all(), McpServer::webSocketRow,
                        (frame, filter) -> McpContent.matches(filter, frame));
                case "get_http_traffic" -> httpDetails(arguments);
                case "get_websocket_traffic" -> webSocketDetails(arguments);
                case "get_organizer_items" -> page(arguments, context.organizer().all(), McpServer::organizerRow,
                        (item, filter) -> McpContent.matches(filter, item.request) || McpContent.matches(filter, item.response),
                        usesCount(arguments) ? McpServer::organizerFields : null);
                case "get_organizer_item" -> organizerDetails(arguments);
                case "get_proxy_http_history", "get_proxy_http_history_regex" ->
                        page(compatPage(arguments, name.endsWith("_regex")), context.store().all(), McpServer::httpRow,
                                (entry, filter) -> McpContent.matches(filter, entry.request()) || McpContent.matches(filter, entry.response()),
                                entry -> exchangeFields(entry.request(), entry.response()));
                case "get_proxy_websocket_history", "get_proxy_websocket_history_regex" ->
                        page(compatPage(arguments, name.endsWith("_regex")), context.wsStore().all(), McpServer::webSocketRow,
                                (frame, filter) -> McpContent.matches(filter, frame),
                                frame -> "\"payload\":" + framePayload(frame));
                case "get_organizer_items_regex" ->
                        page(compatPage(arguments, true), context.organizer().all(), McpServer::organizerRow,
                                (item, filter) -> McpContent.matches(filter, item.request) || McpContent.matches(filter, item.response),
                                McpServer::organizerFields);
                case "get_scanner_issues" -> page(arguments, context.issues(), McpServer::issueRow,
                        (issue, filter) -> false, usesCount(arguments) ? McpServer::issueFields : null);
                case "get_scanner_issue" -> issueDetails(arguments);
                case "generate_collaborator_payload" -> generateCollaboratorPayload(arguments);
                case "get_collaborator_interactions" -> collaboratorInteractions(arguments);
                case "output_project_options" -> projectOptions(arguments);
                case "output_user_options" -> userOptions(arguments);
                case "set_project_options" -> setProjectOptions(arguments);
                case "set_user_options" -> setUserOptions(arguments);
                case "set_task_execution_engine_state" -> setTaskExecutionState(arguments);
                case "get_active_editor_contents" -> activeEditorContents(arguments);
                case "set_active_editor_contents" -> setActiveEditorContents(arguments);
                case "url_encode" -> textResult(java.net.URLEncoder.encode(textArgument(arguments), StandardCharsets.UTF_8));
                case "url_decode" -> textResult(java.net.URLDecoder.decode(textArgument(arguments), StandardCharsets.UTF_8));
                case "base64_encode" -> textResult(Base64.getEncoder().encodeToString(textArgument(arguments).getBytes(StandardCharsets.UTF_8)));
                case "base64_decode" -> toolResult(McpContent.payload(Base64.getDecoder().decode(textArgument(arguments)), StandardCharsets.UTF_8));
                case "generate_random_string" -> randomString(arguments);
                case "create_repeater" -> createRepeater(arguments);
                case "create_repeater_tab" -> createRepeaterTab(arguments);
                case "repeater_list_tabs" -> repeaterTabs(arguments);
                case "repeater_get_tab" -> repeaterTab(arguments);
                case "repeater_send" -> repeaterSend(arguments, tab);
                case "repeater_edit_tab" -> repeaterEdit(arguments, tab);
                case "repeater_select_tab" -> repeaterStep(arguments, (c, id) -> { openRepeater(); return c.select(id); }, "selected");
                case "repeater_close_tab" -> repeaterStep(arguments, osertsuite.core.RepeaterControl::close, "closed");
                case "repeater_cancel" -> repeaterStep(arguments, osertsuite.core.RepeaterControl::cancel, "cancelled");
                case "send_http1_request" -> sendRequest(http1Target(arguments), osertsuite.core.HttpMode.HTTP_1);
                case "send_http2_request" -> sendRequest(http2Target(arguments), osertsuite.core.HttpMode.HTTP_2);
                case "send_to_intruder" -> createDraft(arguments, "intruder");
                case "set_proxy_intercept_state" -> setInterceptState(arguments);
                case "create_repeater_tab_http2" -> createRepeaterHttp2Tab(arguments);
                default -> toolError("Unknown tool.");
            };
        } catch (Refused e) {
            return toolError(e.getMessage());
        } catch (IllegalArgumentException e) {
            return toolError("Invalid tool arguments.");
        }
    }

    private static String string(JsonValue value) {
        return value != null && value.isString() ? value.asString() : null;
    }

    private String projectOptions(JsonValue arguments) {
        requireEmpty(arguments);
        var settings = context.settings();
        return toolResult("""
                {"project_options":{"keepAuditBodies":%s,"bodyCapBytes":%d,"auditMemoryBytes":%d,
                "webSocketMemoryBytes":%d,"logOutOfScope":%s,"advancedScopeEditor":%s,
                "targetScope":{"include":[%s],"exclude":[%s]}}}
                """.formatted(osertsuite.core.ProjectOptions.keepAuditBodies(settings),
                osertsuite.core.ProjectOptions.bodyCapBytes(settings), osertsuite.core.ProjectOptions.auditMemoryBytes(settings),
                osertsuite.core.ProjectOptions.wsMemoryBytes(settings), osertsuite.core.ProjectOptions.logOutOfScope(settings),
                settings.getBool(osertsuite.core.ProjectOptions.SCOPE_ADVANCED, false),
                scopeRules(context.scope().include()), scopeRules(context.scope().exclude())).strip());
    }

    private static String scopeRules(java.util.List<osertsuite.core.Scope.Rule> rules) {
        var result = new java.util.StringJoiner(",");
        for (var rule : rules) {
            result.add("{\"enabled\":" + rule.enabled + ",\"protocol\":" + Json.quote(rule.protocol == null ? "" : rule.protocol)
                    + ",\"host\":" + Json.quote(rule.host == null ? "" : rule.host)
                    + ",\"port\":" + Json.quote(rule.port == null ? "" : rule.port)
                    + ",\"file\":" + Json.quote(rule.file == null ? "" : rule.file)
                    + ",\"prefix\":" + (rule.prefix == null ? "null" : Json.quote(rule.prefix))
                    + ",\"subdomains\":" + rule.subdomains + "}");
        }
        return result.toString();
    }

    private String userOptions(JsonValue arguments) {
        requireEmpty(arguments);
        var settings = context.settings();
        return toolResult("""
                {"user_options":{"editorFont":%s,"releaseChannel":%s}}
                """.formatted(Json.quote(settings.get("editor.font", "Monospaced " + osertsuite.ui.Theme.FONT_SIZE + "pt")),
                Json.quote(settings.get("updates.channel", "Stable"))).strip());
    }

    private static void requireEmpty(JsonValue arguments) {
        if (arguments != null && !arguments.keys().isEmpty()) throw new IllegalArgumentException();
    }

    private String setProjectOptions(JsonValue arguments) {
        if (arguments == null || arguments.keys().isEmpty()) throw new IllegalArgumentException();
        Set<String> keys = arguments.keys();
        Set<String> allowed = Set.of("advancedScopeEditor", "keepAuditBodies", "bodyCapBytes",
                "auditMemoryBytes", "webSocketMemoryBytes", "logOutOfScope");
        if (!allowed.containsAll(keys)) throw new IllegalArgumentException();
        var settings = context.settings();
        Boolean advanced = optionalBoolean(arguments, "advancedScopeEditor");
        Boolean keepAudit = optionalBoolean(arguments, "keepAuditBodies");
        Boolean logOutOfScope = optionalBoolean(arguments, "logOutOfScope");
        Integer bodyCapKb = optionalBytesInUnits(arguments, "bodyCapBytes", 0, 1_073_741_824, 1024, 1024);
        Integer auditMemoryMb = optionalBytesInUnits(arguments, "auditMemoryBytes", 1_048_576, 1_073_741_824,
                1_048_576, 1_048_576);
        Integer websocketMemoryMb = optionalBytesInUnits(arguments, "webSocketMemoryBytes", 1_048_576, 1_073_741_824,
                1_048_576, 1_048_576);
        if (advanced != null) settings.setBool(osertsuite.core.ProjectOptions.SCOPE_ADVANCED, advanced);
        if (keepAudit != null) settings.setBool(osertsuite.core.ProjectOptions.KEEP_AUDIT_BODIES, keepAudit);
        if (bodyCapKb != null) settings.setInt(osertsuite.core.ProjectOptions.BODY_CAP_KB, bodyCapKb);
        if (auditMemoryMb != null) settings.setInt(osertsuite.core.ProjectOptions.AUDIT_MEMORY_MB, auditMemoryMb);
        if (websocketMemoryMb != null) settings.setInt(osertsuite.core.ProjectOptions.WS_MEMORY_MB, websocketMemoryMb);
        if (logOutOfScope != null) settings.setBool(osertsuite.core.ProjectOptions.LOG_OUT_OF_SCOPE, logOutOfScope);
        return projectOptions(null);
    }

    private static Boolean optionalBoolean(JsonValue arguments, String field) {
        JsonValue value = arguments.get(field);
        if (value == null) return null;
        if (!value.isBoolean()) throw new IllegalArgumentException();
        return value.asBoolean();
    }

    private static Integer optionalBytesInUnits(JsonValue arguments, String field, int minimum, int maximum,
                                                 int multiple, int unit) {
        JsonValue value = arguments.get(field);
        if (value == null) return null;
        if (!value.isNumber()) throw new IllegalArgumentException();
        int bytes = Integer.parseInt(value.raw());
        if (bytes < minimum || bytes > maximum || bytes % multiple != 0) throw new IllegalArgumentException();
        return bytes / unit;
    }

    private String setUserOptions(JsonValue arguments) {
        if (arguments == null) throw new IllegalArgumentException();
        Set<String> keys = arguments.keys();
        Set<String> allowed = Set.of("editorFontFamily", "editorFontSize", "releaseChannel");
        boolean hasFamily = keys.contains("editorFontFamily"), hasSize = keys.contains("editorFontSize");
        String channel = string(arguments.get("releaseChannel"));
        if (keys.isEmpty() || !allowed.containsAll(keys) || hasFamily != hasSize
                || (!hasFamily && channel == null) || (keys.contains("releaseChannel") && channel == null)
                || (channel != null && !Set.of("Stable", "Early Adopter").contains(channel))) {
            throw new IllegalArgumentException();
        }
        String font = null;
        if (hasFamily) {
            int size = integer(arguments, "editorFontSize", 0);
            String family = string(arguments.get("editorFontFamily"));
            if (size < 6 || size > 40 || family == null) throw new IllegalArgumentException();
            for (String candidate : java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()) {
                if (candidate.equalsIgnoreCase(family)) {
                    font = candidate + " " + size + "pt";
                    break;
                }
            }
            if (font == null) return toolError("Editor font family is not installed.");
        }
        if (font != null) context.settings().set("editor.font", font);
        if (channel != null) context.settings().set("updates.channel", channel);
        return userOptions(null);
    }

    private String activeEditorContents(JsonValue arguments) {
        requireEmpty(arguments);
        var read = new java.util.concurrent.FutureTask<String>(() -> {
            var frame = context.frame();
            var focus = frame == null ? null : frame.getMostRecentFocusOwner();
            for (var component = focus; component != null; component = component.getParent()) {
                if (component instanceof osertsuite.ui.MessageEditor editor) {
                    return toolResult("{\"message\":" + McpContent.message(editor.message()) + "}");
                }
            }
            return toolError("No focused HTTP message editor.");
        });
        javax.swing.SwingUtilities.invokeLater(read);
        try {
            return read.get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return toolError("Editor read interrupted.");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            return toolError("Could not read the active editor.");
        } finally {
            read.cancel(false);
        }
    }

    private String setActiveEditorContents(JsonValue arguments) {
        if (arguments == null || !arguments.keys().equals(Set.of("text")) || string(arguments.get("text")) == null) {
            throw new IllegalArgumentException();
        }
        String text = arguments.get("text").asString();
        var write = new java.util.concurrent.FutureTask<String>(() -> {
            var editor = focusedMessageEditor();
            if (editor == null) return toolError("No focused HTTP message editor.");
            if (!editor.replaceMessageText(text)) return toolError("The focused HTTP message editor is read-only.");
            return toolResult("{\"updated\":true,\"length\":" + text.length() + "}");
        });
        javax.swing.SwingUtilities.invokeLater(write);
        try {
            return write.get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return toolError("Editor update interrupted.");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            return toolError("Could not update the active editor.");
        } finally {
            write.cancel(false);
        }
    }

    private String setTaskExecutionState(JsonValue arguments) {
        if (arguments == null || !arguments.keys().equals(Set.of("running"))
                || arguments.get("running") == null || !arguments.get("running").isBoolean()) {
            throw new IllegalArgumentException();
        }
        boolean running = arguments.get("running").asBoolean();
        boolean changed = running ? context.resumeAllTasks() : context.pauseAllTasks();
        if (!changed) return toolError("The task dashboard is not available in this session.");
        return toolResult("{\"running\":" + running + "}");
    }

    private String setInterceptState(JsonValue arguments) {
        if (arguments == null || !arguments.keys().equals(Set.of("intercepting"))
                || arguments.get("intercepting") == null || !arguments.get("intercepting").isBoolean()) {
            throw new IllegalArgumentException();
        }
        boolean on = arguments.get("intercepting").asBoolean();
        Boolean now = context.switchIntercept(on);
        if (now == null) return toolError("The Proxy tool is not available in this session.");
        return toolResult("{\"intercepting\":" + now + "}");
    }

    private osertsuite.ui.MessageEditor focusedMessageEditor() {
        var frame = context.frame();
        var focus = frame == null ? null : frame.getMostRecentFocusOwner();
        for (var component = focus; component != null; component = component.getParent()) {
            if (component instanceof osertsuite.ui.MessageEditor editor) return editor;
        }
        return null;
    }

    private static <T> String page(JsonValue arguments, List<T> entries, java.util.function.Function<T, String> row) {
        return page(arguments, entries, row, (entry, filter) -> false);
    }

    private static <T> String page(JsonValue arguments, List<T> entries, java.util.function.Function<T, String> row,
                                   java.util.function.BiPredicate<T, java.util.function.Predicate<String>> contentFilter) {
        return page(arguments, entries, row, contentFilter, null);
    }

    private static <T> String page(JsonValue arguments, List<T> entries, java.util.function.Function<T, String> row,
                                   java.util.function.BiPredicate<T, java.util.function.Predicate<String>> contentFilter,
                                   java.util.function.Function<T, String> details) {
        if (arguments != null && (!Set.of("offset", "limit", "count", "search", "regex", "searchContent").containsAll(arguments.keys())
                || (usesCount(arguments) && arguments.keys().contains("limit")))) {
            throw new IllegalArgumentException();
        }
        int offset = integer(arguments, "offset", 0);
        int limit = integer(arguments, usesCount(arguments) ? "count" : "limit", 50);
        if (offset < 0 || limit < 1 || limit > 200) throw new IllegalArgumentException();
        JsonValue searchValue = arguments == null ? null : arguments.get("search");
        if (searchValue != null && !searchValue.isString()) throw new IllegalArgumentException();
        String search = searchValue == null ? "" : searchValue.asString();
        JsonValue regex = arguments == null ? null : arguments.get("regex");
        if (regex != null && !regex.isBoolean()) throw new IllegalArgumentException();
        JsonValue searchContent = arguments == null ? null : arguments.get("searchContent");
        if (searchContent != null && !searchContent.isBoolean()) throw new IllegalArgumentException();
        boolean inspectContent = searchContent != null && searchContent.asBoolean();
        var filter = McpSearch.filter(search, regex != null && regex.asBoolean());
        var items = new java.util.StringJoiner(",");
        int total = search.isEmpty() ? entries.size() : 0;
        int first = search.isEmpty() ? Math.min(offset, entries.size()) : 0;
        int end = search.isEmpty() ? first + Math.min(limit, entries.size() - first) : entries.size();
        int returned = 0;
        for (int index = first; index < end; index++) {
            T entry = entries.get(index);
            String metadata = row.apply(entry);
            if (!search.isEmpty()) {
                if (!filter.test(metadata) && (!inspectContent || !contentFilter.test(entry, filter))) continue;
                if (total++ < offset || returned == limit) continue;
            }
            String item = "{\"index\":" + index + "," + metadata.substring(1);
            if (details != null) item = item.substring(0, item.length() - 1) + "," + details.apply(entry) + "}";
            items.add(item);
            returned++;
        }
        long nextOffset = (long) offset + returned;
        String next = nextOffset < total ? Long.toString(nextOffset) : "null";
        return toolResult("{\"items\":[" + items + "],\"total\":" + total + ",\"nextOffset\":" + next + "}");
    }

    private static boolean usesCount(JsonValue arguments) {
        return arguments != null && arguments.keys().contains("count");
    }

    private static JsonValue compatPage(JsonValue arguments, boolean regex) {
        int count = integer(arguments, "count", 0);
        int offset = integer(arguments, "offset", -1);
        if (count < 1 || offset < 0 || !arguments.keys().equals(regex ? Set.of("count", "offset", "regex")
                : Set.of("count", "offset"))) throw new IllegalArgumentException();
        String pattern = regex ? string(arguments.get("regex")) : "";
        if (pattern == null) throw new IllegalArgumentException();
        return JsonValue.parse("{\"offset\":" + offset + ",\"limit\":" + count
                + ",\"search\":" + Json.quote(pattern) + ",\"regex\":" + regex + ",\"searchContent\":true}");
    }

    private static String exchangeFields(osertsuite.core.HttpMessage request, osertsuite.core.HttpMessage response) {
        return "\"request\":" + McpContent.message(request) + ",\"response\":" + McpContent.message(response);
    }

    private static String organizerFields(osertsuite.organizer.OrganizerItem item) {
        return exchangeFields(item.request, item.response) + ",\"notes\":" + Json.quote(item.notes);
    }

    private static String framePayload(osertsuite.core.WebSocketMessage frame) {
        var charset = frame.op == osertsuite.core.WebSocketMessage.Op.TEXT ? StandardCharsets.UTF_8 : null;
        return McpContent.payload(frame.payload(), charset);
    }

    private String httpDetails(JsonValue arguments) {
        int id = requiredInteger(arguments, "id", 1);
        for (var entry : context.store().all()) {
            if (entry.number() == id) {
                return toolResult("""
                        {"id":%d,"request":%s,"response":%s,"bodyDropped":%s,"bodyTruncated":%s}
                        """.formatted(id, McpContent.message(entry.request()), McpContent.message(entry.response()),
                        entry.bodyDropped(), entry.bodyTruncated()).strip());
            }
        }
        return toolError("No HTTP history entry found for this ID.");
    }

    private String webSocketDetails(JsonValue arguments) {
        int index = requiredInteger(arguments, "index", 0);
        var frame = context.wsStore().get(index);
        if (frame == null) return toolError("No WebSocket frame found for this index.");
        return toolResult("{\"index\":" + index + ",\"frame\":" + webSocketRow(frame)
                + ",\"payload\":" + framePayload(frame) + "}");
    }

    private static String organizerRow(osertsuite.organizer.OrganizerItem item) {
        return """
                {"caption":%s,"collection":%s,"status":%s,"host":%s,"path":%s,"time":%d}
                """.formatted(Json.quote(item.caption), Json.quote(item.collection()), Json.quote(item.statusLabel()),
                Json.quote(item.host()), Json.quote(item.path()), item.time).strip();
    }

    private static String issueRow(osertsuite.core.Issue issue) {
        var service = issue.service();
        return """
                {"title":%s,"severity":%s,"confidence":%s,"origin":%s,"path":%s,"time":%d}
                """.formatted(Json.quote(issue.title()), Json.quote(issue.severityLabel()), Json.quote(issue.confidence().label()),
                Json.quote(service == null ? "" : service.url()), Json.quote(issue.path()), issue.time()).strip();
    }

    private String issueDetails(JsonValue arguments) {
        int index = requiredInteger(arguments, "index", 0);
        var issues = context.issues();
        if (index >= issues.size()) return toolError("No scanner finding found for this index.");
        var issue = issues.get(index);
        return toolResult("{\"index\":" + index + ",\"issue\":" + issueRow(issue) + "," + issueFields(issue) + "}");
    }

    private static String issueFields(osertsuite.core.Issue issue) {
        String tags = String.join(",", issue.tags().stream().map(Json::quote).toList());
        return """
                "detail":%s,"background":%s,"remediation":%s,
                "references":%s,"cwe":%d,"wasc":%d,"tags":[%s],"falsePositive":%s
                """.formatted(Json.quote(issue.detail()), Json.quote(issue.background()),
                Json.quote(issue.remediation()), Json.quote(issue.references()), issue.cwe(), issue.wasc(), tags,
                issue.falsePositive()).strip();
    }

    static String interactionRow(osertsuite.oast.Interaction interaction) {
        return """
                {"protocol":%s,"remoteAddress":%s,"timestamp":%s,"queryType":%s,"receivedAt":%d}
                """.formatted(Json.quote(interaction.protocol()), Json.quote(interaction.remoteAddress()),
                Json.quote(interaction.timestamp()), Json.quote(interaction.queryType()), interaction.receivedAt()).strip();
    }

    private String generateCollaboratorPayload(JsonValue arguments) {
        if (arguments != null && (!arguments.isObject()
                || arguments.keys().stream().anyMatch(key -> !key.equals("customData")))) throw new IllegalArgumentException();
        String customData = arguments == null ? null : string(arguments.get("customData"));
        if (arguments != null && arguments.get("customData") != null && customData == null) throw new IllegalArgumentException();
        String host = context.collaborator().payloadHost(customData);
        if (host == null) return toolError("Collaborator is not running. Start it in the Collaborator tab first.");
        String label = host.substring(0, host.indexOf('.'));
        String correlation = context.collaborator().correlationId();
        String payloadId = label.startsWith(correlation) ? label.substring(correlation.length()) : label;
        String server = host.substring(host.indexOf('.') + 1);
        return toolResult("{\"payload\":" + Json.quote("http://" + host + "/") + ",\"payloadId\":"
                + Json.quote(payloadId) + ",\"collaboratorServer\":" + Json.quote(server) + "}");
    }

    private String collaboratorInteractions(JsonValue arguments) {
        Set<String> allowed = Set.of("payloadId", "offset", "limit", "count");
        if (arguments != null && (!arguments.isObject()
                || arguments.keys().stream().anyMatch(key -> !allowed.contains(key)))) throw new IllegalArgumentException();
        String payloadId = arguments == null ? null : string(arguments.get("payloadId"));
        if (arguments != null && arguments.get("payloadId") != null && (payloadId == null || payloadId.isBlank())) {
            throw new IllegalArgumentException();
        }
        boolean count = usesCount(arguments);
        if (count && arguments.keys().contains("limit")) throw new IllegalArgumentException();
        int offset = integer(arguments, "offset", 0);
        int limit = integer(arguments, count ? "count" : "limit", 50);
        if (offset < 0 || limit < 1 || limit > 200) throw new IllegalArgumentException();
        String correlation = context.collaborator().correlationId();
        List<osertsuite.oast.Interaction> interactions = context.collaborator().interactions();
        if (payloadId != null) {
            String host = payloadId;
            int scheme = host.indexOf("://");
            if (scheme >= 0) host = host.substring(scheme + 3);
            int slash = host.indexOf('/');
            if (slash >= 0) host = host.substring(0, slash);
            int dot = host.indexOf('.');
            if (dot >= 0) host = host.substring(0, dot);
            String nonce = host.startsWith(correlation) && !correlation.isEmpty()
                    ? host.substring(correlation.length()) : host;
            String targetNonce = nonce;
            interactions = interactions.stream().filter(interaction -> interaction.nonce(correlation).equals(targetNonce)).toList();
        }
        String normalized = "{\"offset\":" + offset + ",\"limit\":" + limit + "}";
        return page(JsonValue.parse(normalized), interactions, McpServer::interactionRow,
                (interaction, filter) -> false, McpServer::interactionDetails);
    }

    private static String interactionDetails(osertsuite.oast.Interaction interaction) {
        return "\"fullId\":" + Json.quote(interaction.fullId())
                + ",\"rawRequest\":" + Json.quote(interaction.rawRequest())
                + ",\"rawResponse\":" + Json.quote(interaction.rawResponse());
    }

    private String organizerDetails(JsonValue arguments) {
        int index = requiredInteger(arguments, "index", 0);
        var items = context.organizer().all();
        if (index >= items.size()) return toolError("No Organizer item found for this index.");
        var item = items.get(index);
        return toolResult("{\"index\":" + index + ",\"item\":" + organizerRow(item) + "," + organizerFields(item) + "}");
    }

    private static String textArgument(JsonValue arguments) {
        if (arguments == null) throw new IllegalArgumentException();
        String text = string(arguments.get("text"));
        String content = string(arguments.get("content"));
        if ((text == null) == (content == null)
                || !(arguments.keys().equals(Set.of("text")) || arguments.keys().equals(Set.of("content")))) {
            throw new IllegalArgumentException();
        }
        text = text != null ? text : content;
        return text;
    }

    private static String randomString(JsonValue arguments) {
        int length = integer(arguments, "length", 0);
        String characters = arguments == null ? null : string(arguments.get("characters"));
        String characterSet = arguments == null ? null : string(arguments.get("characterSet"));
        if (length < 1 || length > 65_536 || ((characters == null) == (characterSet == null))
                || (characters != null && characters.isEmpty()) || (characterSet != null && characterSet.isEmpty())
                || !(arguments.keys().equals(Set.of("length", "characters"))
                || arguments.keys().equals(Set.of("length", "characterSet")))) throw new IllegalArgumentException();
        characters = characters != null ? characters : characterSet;
        int[] alphabet = characters.codePoints().toArray();
        var random = new SecureRandom();
        var text = new StringBuilder(length);
        for (int i = 0; i < length; i++) text.appendCodePoint(alphabet[random.nextInt(alphabet.length)]);
        return textResult(text.toString());
    }

    private static String textResult(String text) {
        return toolResult("{\"text\":" + Json.quote(text) + "}");
    }

    private static int requiredInteger(JsonValue arguments, String field, int minimum) {
        int value = integer(arguments, field, -1);
        if (value < minimum || !arguments.keys().equals(Set.of(field))) throw new IllegalArgumentException();
        return value;
    }

    private static int integer(JsonValue arguments, String field, int fallback) {
        JsonValue value = arguments == null ? null : arguments.get(field);
        if (value == null) return fallback;
        if (!value.isNumber()) throw new IllegalArgumentException();
        return Integer.parseInt(value.raw());
    }

    private static String httpRow(osertsuite.core.LogEntry entry) {
        var service = entry.service();
        return """
                {"id":%d,"tool":%s,"method":%s,"origin":%s,"path":%s,"status":%d,"responseBytes":%d,"time":%d}
                """.formatted(entry.number(), Json.quote(entry.tool()), Json.quote(entry.method()),
                Json.quote(service == null ? "" : service.url()), Json.quote(entry.requestPath()),
                entry.status(), entry.responseLen(), entry.time().getTime()).strip();
    }

    private static String webSocketRow(osertsuite.core.WebSocketMessage frame) {
        return """
                {"connectionId":%d,"host":%s,"direction":%s,"opcode":%s,"payloadBytes":%d,"time":%d}
                """.formatted(frame.connectionId, Json.quote(frame.host), Json.quote(frame.direction.name()),
                Json.quote(frame.op.name()), frame.length(), frame.time).strip();
    }

    private String createRepeater(JsonValue arguments) {
        int id = integer(arguments, "id", -1);
        if (id < 1) throw new IllegalArgumentException();
        only(arguments, "id", "send", "timeoutSeconds");
        Target t = historyTarget(id);
        if (t == null) return toolError("No HTTP request found for this history ID.");
        return openInRepeater(t, null, arguments, "\"historyId\":" + id);
    }

    /** The request of a history entry, or null when there is none. */
    private Target historyTarget(int id) {
        for (var entry : context.store().all()) {
            if (entry.number() == id)
                return entry.request() == null || entry.service() == null ? null : new Target(entry.service(), entry.request(), "History #" + id);
        }
        return null;
    }

    private String createRepeaterTab(JsonValue arguments) {
        return openInRepeater(http1Target(without(arguments, "send", "timeoutSeconds")), null, arguments, null);
    }

    /** A request to open or send: where, what, and the name a tab for it is given. */
    private record Target(osertsuite.core.HttpService service, osertsuite.core.HttpMessage request, String caption) {}

    /** Open the supplied request, unsent, in the named tool ("repeater" or "intruder"). */
    private String createDraft(JsonValue arguments, String tool) {
        Target t = http1Target(arguments);
        context.sendTo(tool, t.service(), t.request(), null, t.caption());
        return toolResult("{\"status\":\"queued\",\"target\":" + Json.quote(t.service().url()) + "}");
    }

    private Target http1Target(JsonValue arguments) {
        if (arguments == null || !arguments.keys().containsAll(Set.of("content", "targetHostname", "targetPort", "usesHttps"))
                || arguments.keys().stream().anyMatch(key -> !Set.of("content", "targetHostname", "targetPort", "usesHttps", "tabName").contains(key))) {
            throw new IllegalArgumentException();
        }
        String host = string(arguments.get("targetHostname"));
        String content = string(arguments.get("content"));
        JsonValue portValue = arguments.get("targetPort");
        JsonValue secureValue = arguments.get("usesHttps");
        JsonValue nameValue = arguments.get("tabName");
        if (host == null || content == null || !portValue.isNumber() || !secureValue.isBoolean()
                || (nameValue != null && !nameValue.isString())) throw new IllegalArgumentException();
        int port = Integer.parseInt(portValue.raw());
        boolean secure = secureValue.asBoolean();
        String caption = nameValue == null ? null : nameValue.asString();
        if (host.isBlank() || port < 1 || port > 65535 || host.contains("/") || host.contains("\\")
                || host.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Invalid target.");
        }
        return new Target(new osertsuite.core.HttpService(host, port, secure),
                new osertsuite.core.HttpMessage(content.getBytes(StandardCharsets.UTF_8)), caption);
    }

    /** The most of a request shown to the person asked, in characters; the rest is counted, so nothing is hidden without saying so. */
    static final int MOST_SHOWN = 4000;

    /**
     * For a send, and for a Repeater tab that is opened to be sent, where it goes and the whole request (its headers and body, cut at
     * {@link #MOST_SHOWN} with the rest counted), and a note when its Host header names somewhere other than the target, so the person
     * asked sees what they allow; "" for any other tool. A call on a tab that is there already is told by {@link #aboutTab}.
     */
    private String detail(String tool, JsonValue arguments) {
        boolean opens = opensToSend(tool, arguments);
        if (!sends(tool) && !opens) return "";
        try {
            JsonValue bare = without(arguments, "send", "timeoutSeconds");
            Target t = switch (tool) {
                case "send_http1_request", "create_repeater_tab" -> http1Target(bare);
                case "create_repeater" -> historyTarget(integer(arguments, "id", -1));
                default -> http2Target(bare);
            };
            if (t == null) throw new Refused("No HTTP request found for this history ID.");
            return opens ? SENT_AT_ONCE + describe(t.service(), t.request()) + repeaterAdds(t.service()) : describe(t.service(), t.request());
        } catch (Refused e) {
            throw e;
        } catch (RuntimeException e) {
            return "";   // the call itself will be refused as invalid
        }
    }

    /** How the question starts for a call that opens a Repeater tab and sends it; the question then words it as a send. */
    static final String SENT_AT_ONCE = "The new tab is sent at once:\n";

    /**
     * For a send through Repeater, what Repeater does to the request on its way out, so the person asked is told: the session handling
     * rules that cover it (cookies, credentials, a signature), and that the platform logins stored in the settings are not offered.
     */
    private String repeaterAdds(osertsuite.core.HttpService service) {
        StringBuilder names = new StringBuilder();
        var sessions = context.sessions();
        if (sessions != null && service != null && !service.host().isEmpty())
            for (osertsuite.session.SessionRule r : List.copyOf(sessions.rules()))
                if (r.appliesTo("repeater", service)) names.append(names.length() == 0 ? "" : ", ").append(Json.quote(r.name));
        return "\n\n" + (names.length() == 0 ? "No session handling rule covers it."
                : "Session handling rules that cover it are applied as it is sent, and may add cookies, credentials or a signature: " + names + ".")
                + "\nPlatform logins stored in the settings are not used for an agent's send.";
    }

    /** Whether this call opens a Repeater tab and presses its Send. */
    private static boolean opensToSend(String tool, JsonValue arguments) {
        return tool.startsWith("create_repeater") && Boolean.TRUE.equals(flag(arguments, "send"));
    }

    static String describe(osertsuite.core.HttpService service, osertsuite.core.HttpMessage request) {
        String text = new String(request.raw(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        boolean nowhere = service.host().isEmpty();   // a tab whose target is not filled in yet
        StringBuilder out = new StringBuilder(nowhere ? "No target yet" : service.url()).append('\n');
        if (text.length() > MOST_SHOWN) out.append(text, 0, MOST_SHOWN).append("\n[").append(text.length() - MOST_SHOWN).append(" more characters not shown]");
        else out.append(text);
        String host = request.header("Host");
        if (!nowhere && host != null && !host.strip().equalsIgnoreCase(service.host()) && !host.strip().equalsIgnoreCase(service.host() + ":" + service.port()))
            out.append("\n\nNote: the Host header says ").append(host.strip()).append(", but the request goes to ").append(service.host()).append(':').append(service.port());
        return out.toString();
    }

    private String createRepeaterHttp2Tab(JsonValue arguments) {
        return openInRepeater(http2Target(without(arguments, "send", "timeoutSeconds")), osertsuite.core.HttpMode.HTTP_2, arguments, null);
    }

    /** The most of a response body returned to the agent; the history keeps what was received. */
    private static final int MAX_REPLY_BODY = 1 << 20;

    /** Send the request now, in the mode asked, and answer with what came back. The exchange is kept in the history. */
    private String sendRequest(Target t, osertsuite.core.HttpMode mode) {
        var options = new osertsuite.core.HttpClient.Options();
        options.mode = mode;
        options.followRedirects = false;
        options.unpackGzip = true;
        // The person's stored logins for a host are theirs, not the agent's to spend.
        options.platformAuth = false;
        var result = new osertsuite.core.HttpClient().send(t.service(), t.request(), options);
        if (!result.ok()) {
            String why = result.error.isEmpty() ? "no response" : result.error.replaceAll("[\"\\\\\\p{Cntrl}]", " ");
            return toolError("The request failed: " + why);
        }
        var entry = new osertsuite.core.LogEntry("mcp", t.service(), t.request());
        entry.setResponse(result.response);
        entry.setRemoteIp(result.remoteIp);
        context.store().add(entry);
        context.siteMapChanged(entry);
        var reply = result.response;
        boolean cut = reply.body().length > MAX_REPLY_BODY;
        if (cut) {
            byte[] raw = reply.raw();
            reply = new osertsuite.core.HttpMessage(java.util.Arrays.copyOf(raw, reply.bodyOffset() + MAX_REPLY_BODY));
        }
        return toolResult("{\"historyId\":" + entry.number() + ",\"status\":" + result.response.statusCode()
                + ",\"bodyTruncated\":" + cut + ",\"response\":" + McpContent.message(reply) + "}");
    }

    private Target http2Target(JsonValue arguments) {
        Set<String> required = Set.of("pseudoHeaders", "headers", "requestBody", "targetHostname", "targetPort", "usesHttps");
        Set<String> allowed = Set.of("pseudoHeaders", "headers", "requestBody", "targetHostname", "targetPort", "usesHttps", "tabName");
        if (arguments == null || !arguments.keys().containsAll(required)
                || arguments.keys().stream().anyMatch(key -> !allowed.contains(key))) throw new IllegalArgumentException();
        String host = string(arguments.get("targetHostname"));
        String body = string(arguments.get("requestBody"));
        JsonValue portValue = arguments.get("targetPort"), secureValue = arguments.get("usesHttps");
        JsonValue nameValue = arguments.get("tabName");
        if (host == null || body == null || !portValue.isNumber() || !secureValue.isBoolean()
                || (nameValue != null && !nameValue.isString())) throw new IllegalArgumentException();
        int port = Integer.parseInt(portValue.raw());
        boolean secure = secureValue.asBoolean();
        String caption = nameValue == null ? null : nameValue.asString();
        if (host.isBlank() || port < 1 || port > 65535 || host.contains("/") || host.contains("\\")
                || host.chars().anyMatch(Character::isWhitespace)) throw new IllegalArgumentException();

        var pseudo = stringMap(arguments.get("pseudoHeaders"));
        var headers = stringMap(arguments.get("headers"));
        String method = takePseudo(pseudo, "method");
        String path = takePseudo(pseudo, "path");
        String scheme = takePseudo(pseudo, "scheme");
        String authority = takePseudo(pseudo, "authority");
        if (!pseudo.isEmpty() || method == null || method.isBlank() || path == null || path.isBlank()
                || method.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))
                || !(path.startsWith("/") || path.equals("*")) || path.chars().anyMatch(Character::isISOControl)
                || (scheme != null && !scheme.equalsIgnoreCase(secure ? "https" : "http"))) throw new IllegalArgumentException();
        var service = new osertsuite.core.HttpService(host, port, secure);
        String targetAuthority = host + (service.defaultPort() ? "" : ":" + port);
        if (authority != null && !authority.equalsIgnoreCase(targetAuthority)) {
            throw new IllegalArgumentException("HTTP/2 :authority must match targetHostname and targetPort.");
        }
        StringBuilder raw = new StringBuilder(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: ")
                .append(targetAuthority).append("\r\n");
        for (var header : headers.entrySet()) {
            String key = header.getKey(), value = header.getValue();
            if (key.isBlank() || key.chars().anyMatch(c -> Character.isWhitespace(c) || c == ':' || Character.isISOControl(c))
                    || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) throw new IllegalArgumentException();
            if (key.equalsIgnoreCase("host")) {
                if (!value.equalsIgnoreCase(targetAuthority)) throw new IllegalArgumentException();
                continue;
            }
            raw.append(key).append(": ").append(value).append("\r\n");
        }
        raw.append("\r\n").append(body);
        return new Target(service, new osertsuite.core.HttpMessage(raw.toString().getBytes(StandardCharsets.UTF_8)), caption);
    }

    private static java.util.LinkedHashMap<String, String> stringMap(JsonValue value) {
        if (value == null || !value.isObject()) throw new IllegalArgumentException();
        var out = new java.util.LinkedHashMap<String, String>();
        for (String key : value.keys()) {
            String item = string(value.get(key));
            if (item == null) throw new IllegalArgumentException();
            out.put(key, item);
        }
        return out;
    }

    private static String takePseudo(java.util.Map<String, String> pseudo, String name) {
        String shortName = pseudo.remove(name);
        String fullName = pseudo.remove(":" + name);
        if (shortName != null && fullName != null) throw new IllegalArgumentException();
        return fullName != null ? fullName : shortName;
    }

    // ---- Repeater's tabs ----

    /** Why a step on a tab could not be made, in words for the agent. */
    private static final class Refused extends RuntimeException {
        Refused(String why) { super(why); }
    }

    /** How long a step on the event thread may take before the agent is told that OSERT Suite is busy. */
    private static final int STEP_SECONDS = 5;

    private osertsuite.core.RepeaterControl repeater() {
        var control = context.repeaterControl();
        if (control == null) throw new Refused("The Repeater tool is not available in this session.");
        return control;
    }

    /** A step on Repeater's tabs, made on the event thread. */
    private <T> T inRepeater(java.util.function.Function<osertsuite.core.RepeaterControl, T> step) {
        var control = repeater();
        var task = new java.util.concurrent.FutureTask<>(() -> step.apply(control));
        javax.swing.SwingUtilities.invokeLater(task);
        try {
            return task.get(STEP_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refused("Interrupted.");
        } catch (java.util.concurrent.TimeoutException e) {
            task.cancel(false);   // a step that has not begun is not made later, after the agent was told it was not
            throw new Refused("OSERT Suite was too busy to answer. Try again.");
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof Refused r) throw r;
            throw new Refused("OSERT Suite could not do that: " + e.getCause());
        }
    }

    private void openRepeater() {
        if (context.frame() instanceof osertsuite.ui.SuiteFrame f) f.selectTool("repeater");
    }

    private static osertsuite.core.RepeaterControl.TabInfo tab(osertsuite.core.RepeaterControl control, int id) {
        return control.tabs().stream().filter(t -> t.id() == id).findFirst()
                .orElseThrow(() -> new Refused("No Repeater tab has the number " + id + ". repeater_list_tabs lists them."));
    }

    private osertsuite.core.RepeaterControl.TabInfo tab(int id) { return inRepeater(c -> tab(c, id)); }

    private osertsuite.core.RepeaterControl.TabInfo requestTab(int id) {
        var t = tab(id);
        if (t.webSocket()) throw new Refused("That is a WebSocket tab. Only a request tab can be read, changed or sent here.");
        return t;
    }

    /** The tab a changing call works on, as it stands before the person is asked; null for a call that works on none. */
    private osertsuite.core.RepeaterControl.TabInfo askedTab(String tool, JsonValue arguments) {
        return switch (tool) {
            case "repeater_send", "repeater_edit_tab" -> {
                int id = integer(arguments, "tabId", -1);
                if (id < 1) throw new IllegalArgumentException();
                yield requestTab(id);
            }
            case "repeater_select_tab", "repeater_close_tab", "repeater_cancel" -> tab(requiredInteger(arguments, "tabId", 1));
            default -> null;
        };
    }

    /** What a call does to a tab, for the person asked: which tab it is, and for a send or a change the request it will then hold. */
    private String aboutTab(String tool, JsonValue arguments, osertsuite.core.RepeaterControl.TabInfo tab) {
        String which = "Repeater tab " + tab.id() + ", " + Json.quote(tab.title());
        boolean send = tool.equals("repeater_send");
        if (!send && !tool.equals("repeater_edit_tab")) return which;
        Change change = send ? sendChange(arguments) : editChange(arguments, tab);
        return which + (send ? ", is sent:\n" : ", is changed and not sent. It will hold:\n")
                + (change.title() == null ? "" : "Name: " + Json.quote(change.title()) + "\n")
                + (change.mode() == null ? "" : "Protocol: " + change.mode() + "\n")
                + describe(change.service() == null ? tab.service() : change.service(), change.content() == null ? tab.request()
                        : new osertsuite.core.HttpMessage(change.content().getBytes(StandardCharsets.UTF_8)))
                + (send ? repeaterAdds(change.service() == null ? tab.service() : change.service()) : "");
    }

    /** What a call puts in a tab; null where the tab keeps what it has. */
    private record Change(osertsuite.core.HttpService service, String content, osertsuite.core.HttpMode mode, String title) {}

    private static Change sendChange(JsonValue arguments) {
        only(arguments, "tabId", "content", "timeoutSeconds");
        timeout(arguments);
        return new Change(null, optionalText(arguments, "content"), null, null);
    }

    private static Change editChange(JsonValue arguments, osertsuite.core.RepeaterControl.TabInfo tab) {
        only(arguments, "tabId", "content", "targetHostname", "targetPort", "usesHttps", "mode", "tabName");
        if (arguments.keys().size() < 2) throw new IllegalArgumentException();
        String host = optionalText(arguments, "targetHostname"), mode = optionalText(arguments, "mode"), title = optionalText(arguments, "tabName");
        int port = integer(arguments, "targetPort", 0);
        Boolean secure = flag(arguments, "usesHttps");
        if (arguments.get("targetPort") != null && (port < 1 || port > 65535) || title != null && title.isBlank()) throw new IllegalArgumentException();
        if (host != null && (host.isBlank() || host.contains("/") || host.contains("\\") || host.chars().anyMatch(Character::isWhitespace)))
            throw new IllegalArgumentException();
        osertsuite.core.HttpService service = null;
        if (host != null || port > 0 || secure != null) {
            var now = tab.service();
            boolean tls = secure != null ? secure : now.secure();
            // A change of scheme alone moves a default port with it.
            int to = port > 0 ? port : now.defaultPort() && tls != now.secure() ? (tls ? 443 : 80) : now.port();
            service = new osertsuite.core.HttpService(host != null ? host : now.host(), to, tls);
        }
        return new Change(service, optionalText(arguments, "content"), mode == null ? null : osertsuite.core.HttpMode.valueOf(mode), title);
    }

    /**
     * Put a change in a tab, on the event thread and in one step with what is done next, and only while the tab still is as the person
     * was shown it: another call, allowed in between, may have put something else there.
     */
    private static void change(osertsuite.core.RepeaterControl control, osertsuite.core.RepeaterControl.TabInfo shown, Change change) {
        var now = tab(control, shown.id());
        if (now.sending()) throw new Refused("That tab is still sending. Wait for it, or use repeater_cancel.");
        if (!now.service().equals(shown.service()) || now.mode() != shown.mode() || !java.util.Arrays.equals(now.request().raw(), shown.request().raw()))
            throw new Refused("The tab was changed while this call waited for an answer, so nothing was done. Read it with repeater_get_tab and ask again.");
        control.edit(shown.id(), change.service(), change.content(), change.mode(), change.title());
    }

    private static String tabRow(osertsuite.core.RepeaterControl.TabInfo t) {
        String row = "\"tabId\":" + t.id() + ",\"title\":" + Json.quote(t.title()) + ",\"group\":" + (t.group() == null ? "null" : Json.quote(t.group()))
                + ",\"selected\":" + t.selected() + ",\"status\":" + Json.quote(t.status());
        if (t.webSocket()) return row + ",\"kind\":\"websocket\"";
        return row + ",\"kind\":\"http\",\"target\":" + Json.quote(t.service().host().isEmpty() ? "" : t.service().url()) + ",\"mode\":\"" + t.mode().name()
                + "\",\"requestLine\":" + Json.quote(t.request().startLine()) + ",\"sending\":" + t.sending() + ",\"sends\":" + t.sends();
    }

    private String repeaterTabs(JsonValue arguments) {
        requireEmpty(arguments);
        return toolResult("{\"tabs\":[" + String.join(",", inRepeater(osertsuite.core.RepeaterControl::tabs).stream()
                .map(t -> "{" + tabRow(t) + "}").toList()) + "]}");
    }

    private String repeaterTab(JsonValue arguments) {
        var t = requestTab(requiredInteger(arguments, "tabId", 1));
        boolean answered = t.response() != null && t.response().raw().length > 0;
        var reply = answered ? shortened(t.response()) : null;
        return toolResult("{" + tabRow(t) + ",\"request\":" + McpContent.message(t.request()) + ",\"response\":" + McpContent.message(reply)
                + ",\"bodyTruncated\":" + (reply != t.response() && answered) + "}");
    }

    private String repeaterStep(JsonValue arguments, java.util.function.BiFunction<osertsuite.core.RepeaterControl, Integer, Boolean> step, String done) {
        int id = requiredInteger(arguments, "tabId", 1);
        if (!inRepeater(c -> step.apply(c, tab(c, id).id()))) return toolError(switch (done) {
            case "closed" -> "The last tab cannot be closed.";
            case "cancelled" -> "Nothing is being sent in that tab.";
            default -> "That tab could not be " + done + ".";
        });
        return toolResult("{\"tabId\":" + id + ",\"status\":\"" + done + "\"}");
    }

    private String repeaterEdit(JsonValue arguments, osertsuite.core.RepeaterControl.TabInfo shown) {
        Change change = editChange(arguments, shown);
        return toolResult("{" + tabRow(inRepeater(c -> { change(c, shown, change); return tab(c, shown.id()); })) + "}");
    }

    private String repeaterSend(JsonValue arguments, osertsuite.core.RepeaterControl.TabInfo shown) {
        Change change = sendChange(arguments);
        return answer(shown.id(), timeout(arguments), null, inRepeater(c -> { change(c, shown, change); return c.send(shown.id()); }));
    }

    /** Open a request in Repeater and, when asked, send it there. Without Repeater's own control it is handed over as "Send to Repeater" does. */
    private String openInRepeater(Target t, osertsuite.core.HttpMode mode, JsonValue arguments, String more) {
        boolean send = Boolean.TRUE.equals(flag(arguments, "send"));
        int seconds = timeout(arguments);
        String extra = (more == null ? "" : more + ",") + "\"target\":" + Json.quote(t.service().url()) + (mode == null ? "" : ",\"mode\":\"HTTP/2\"");
        if (context.repeaterControl() == null) {
            if (send) return toolError("The Repeater tool is not available in this session.");
            if (mode == null) context.sendTo("repeater", t.service(), t.request(), null, t.caption());
            else context.sendTo("repeater", t.service(), t.request(), null, t.caption(), mode);
            return toolResult("{\"status\":\"queued\"," + extra + "}");
        }
        int id = inRepeater(c -> c.open(t.service(), t.request(), t.caption(), mode));
        context.arrived("repeater");
        return send ? answer(id, seconds, extra, inRepeater(c -> c.send(id))) : toolResult("{\"status\":\"opened\",\"tabId\":" + id + "," + extra + "}");
    }

    /** Wait for what comes back to a tab whose Send was pressed; {@code sent} is null when it was still sending. */
    private static String answer(int id, int seconds, String more, java.util.concurrent.CompletableFuture<osertsuite.core.RepeaterControl.Sent> sent) {
        String head = "{\"tabId\":" + id + "," + (more == null ? "" : more + ",");
        if (sent == null) return toolError("That tab is still sending. Wait for it, or use repeater_cancel.");
        osertsuite.core.RepeaterControl.Sent done;
        try {
            done = sent.get(seconds, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return toolError("Interrupted while waiting for the response.");
        } catch (java.util.concurrent.TimeoutException e) {
            return toolResult(head + "\"status\":\"sending\",\"note\":\"No response after " + seconds
                    + " seconds; the tab is still waiting. repeater_get_tab reads it later, repeater_cancel stops it.\"}");
        } catch (java.util.concurrent.ExecutionException e) {
            return toolError("The request failed: " + e.getCause());
        }
        if (!done.answered()) return toolError("The request in tab " + id + " got no response: " + done.status());
        var reply = shortened(done.response());
        return toolResult(head + "\"status\":" + done.response().statusCode() + ",\"historyId\":" + done.historyId() + ",\"millis\":" + done.millis()
                + ",\"tabStatus\":" + Json.quote(done.status()) + ",\"bodyTruncated\":" + (reply != done.response()) + ",\"response\":" + McpContent.message(reply) + "}");
    }

    private static int timeout(JsonValue arguments) {
        int seconds = integer(arguments, "timeoutSeconds", 60);
        if (seconds < 1 || seconds > 600) throw new IllegalArgumentException();
        return seconds;
    }

    /** The message itself, or a copy with its body cut at what is returned to an agent. */
    private static osertsuite.core.HttpMessage shortened(osertsuite.core.HttpMessage message) {
        if (message.body().length <= MAX_REPLY_BODY) return message;
        return new osertsuite.core.HttpMessage(java.util.Arrays.copyOf(message.raw(), message.bodyOffset() + MAX_REPLY_BODY));
    }

    // ---- arguments ----

    private static void only(JsonValue arguments, String... allowed) {
        if (arguments == null || !Set.of(allowed).containsAll(arguments.keys())) throw new IllegalArgumentException();
    }

    private static Boolean flag(JsonValue arguments, String field) { return arguments == null ? null : optionalBoolean(arguments, field); }

    private static String optionalText(JsonValue arguments, String field) {
        JsonValue value = arguments == null ? null : arguments.get(field);
        if (value == null) return null;
        if (!value.isString()) throw new IllegalArgumentException();
        return value.asString();
    }

    /** The arguments without these fields. */
    private static JsonValue without(JsonValue arguments, String... fields) {
        if (arguments == null) return null;
        var kept = new java.util.StringJoiner(",", "{", "}");
        for (String key : arguments.keys()) if (!Set.of(fields).contains(key)) kept.add(Json.quote(key) + ":" + arguments.get(key).raw());
        return JsonValue.parse(kept.toString());
    }

    private static String toolResult(String json) {
        return "{\"content\":[{\"type\":\"text\",\"text\":" + Json.quote(json) + "}],\"structuredContent\":" + json + "}";
    }

    private static String toolError(String message) {
        return "{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":" + Json.quote(message) + "}]}";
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
