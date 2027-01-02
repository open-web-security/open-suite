package osertsuite.engine;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import osertsuite.core.Debug;
import osertsuite.core.JsonValue;

/**
 * Thin client for the ZAP JSON API over the loopback.
 *
 * <p>OSERT Suite drives ZAP purely as a headless scan engine: this talks to the
 * daemon's REST API ({@code /JSON/<component>/<view|action>/<name>/}) and parses
 * the JSON replies with the project's own {@link JsonValue} parser. Nothing of
 * ZAP's own code runs inside OSERT Suite; this is an HTTP conversation with a
 * separate process.
 */
public final class ZapApi {

    private final String base;     // e.g. http://127.0.0.1:8090
    private final String apiKey;   // may be null or empty (disabled key)
    private final java.net.http.HttpClient http =
            java.net.http.HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    // One connection to a call. The engine answers the calls of one
                    // connection one after another, so with them all on a single
                    // connection a slow call held up every other, the hold on a
                    // paused scan among them.
                    .version(java.net.http.HttpClient.Version.HTTP_1_1)
                    .build();

    public ZapApi(String base, String apiKey) {
        this.base = base;
        this.apiKey = apiKey;
    }

    public String base() { return base; }

    /** Call a ZAP JSON API endpoint. {@code kind} is "view" or "action". */
    public JsonValue call(String component, String kind, String name, Map<String, String> params)
            throws Exception {
        StringBuilder sb = new StringBuilder(base)
                .append("/JSON/").append(component).append('/')
                .append(kind).append('/').append(name).append("/?");
        if (apiKey != null && !apiKey.isEmpty()) {
            sb.append("apikey=").append(enc(apiKey)).append('&');
        }
        if (params != null) {
            for (Map.Entry<String, String> e : params.entrySet()) {
                sb.append(enc(e.getKey())).append('=').append(enc(e.getValue())).append('&');
            }
        }
        HttpRequest req;
        int q = sb.indexOf("?");
        if (sb.length() > 4000) {
            // Too long for a request line (a whole request passed as a parameter): post it as a form.
            req = HttpRequest.newBuilder(URI.create(sb.substring(0, q)))
                    .timeout(Duration.ofSeconds(120))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(sb.substring(q + 1))).build();
        } else {
            req = HttpRequest.newBuilder(URI.create(sb.toString()))
                    .timeout(Duration.ofSeconds(120))
                    .GET().build();
        }
        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
        return JsonValue.parse(r.body());
    }

    private static String enc(String s) {
        // A null parameter value must never crash a scan: URLEncoder.encode(null)
        // throws a NullPointerException, so treat null as the empty string.
        return s == null ? "" : URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static Map<String, String> p(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    // ----------------------------------------------------------- convenience

    public String version() throws Exception {
        return str(call("core", "view", "version", null), "version");
    }

    public void accessUrl(String url) throws Exception {
        call("core", "action", "accessUrl", p("url", url, "followRedirects", "true"));
    }

    /** How many links deep the spider follows (0 = unlimited). */
    public void setSpiderMaxDepth(int depth) throws Exception {
        call("spider", "action", "setOptionMaxDepth", p("Integer", String.valueOf(depth)));
    }

    /** Spider time budget in minutes (0 = no limit). */
    public void setSpiderMaxDuration(int minutes) throws Exception {
        call("spider", "action", "setOptionMaxDuration", p("Integer", String.valueOf(minutes)));
    }

    /** Concurrent crawler threads (resource pool). */
    public void setSpiderThreads(int n) throws Exception {
        call("spider", "action", "setOptionThreadCount", p("Integer", String.valueOf(Math.max(1, n))));
    }

    /** Concurrent active-scan threads per host (resource pool). */
    public void setActiveThreadPerHost(int n) throws Exception {
        call("ascan", "action", "setOptionThreadPerHost", p("Integer", String.valueOf(Math.max(1, n))));
    }

    /**
     * Start the spider (crawler) inside a context, so it never leaves the scope
     * the context holds; returns the scan id. Fails with the engine's own
     * message when the URL is outside the context.
     */
    public String spiderScan(String url, int maxChildren, String contextName) throws Exception {
        Map<String, String> q = p("url", url, "maxChildren", String.valueOf(maxChildren), "recurse", "true");
        if (contextName != null) q.put("contextName", contextName);
        return str(checked(call("spider", "action", "scan", q)), "scan");
    }

    /**
     * The engine answers an action it refused with an error object instead of
     * the result; turn that into an exception carrying its message, so a
     * refusal cannot pass as an empty result.
     */
    static JsonValue checked(JsonValue v) throws Exception {
        String code = str(v, "code");
        if (code != null && !code.isEmpty()) {
            String msg = str(v, "message");
            String detail = str(v, "detail");
            throw new Exception((msg == null || msg.isEmpty() ? code : msg)
                    + (detail == null || detail.isEmpty() ? "" : " (" + detail + ")"));
        }
        return v;
    }

    // ------------------------------------------------------------ contexts

    /** Create a context; returns its id. */
    public String newContext(String name) throws Exception {
        return str(checked(call("context", "action", "newContext", p("contextName", name))), "contextId");
    }

    /** Remove a context; a context that does not exist is not an error. */
    public void removeContext(String name) throws Exception {
        call("context", "action", "removeContext", p("contextName", name));
    }

    /** A whole-URL regex the context includes. */
    public void includeInContext(String name, String regex) throws Exception {
        checked(call("context", "action", "includeInContext", p("contextName", name, "regex", regex)));
    }

    /** A whole-URL regex the context excludes, even when an include covers it. */
    public void excludeFromContext(String name, String regex) throws Exception {
        checked(call("context", "action", "excludeFromContext", p("contextName", name, "regex", regex)));
    }

    /** Whether the context counts as the engine's scope. */
    public void setContextInScope(String name, boolean inScope) throws Exception {
        checked(call("context", "action", "setContextInScope",
                p("contextName", name, "booleanInScope", String.valueOf(inScope))));
    }

    public int spiderStatus(String id) throws Exception {
        return intOf(call("spider", "view", "status", p("scanId", id)), "status");
    }

    /** Stop the spider scan so the engine releases it and stops crawling. */
    public void spiderStop(String id) throws Exception {
        call("spider", "action", "stop", p("scanId", id));
    }

    public void spiderPause(String id) throws Exception {
        call("spider", "action", "pause", p("scanId", id));
    }

    public void spiderResume(String id) throws Exception {
        call("spider", "action", "resume", p("scanId", id));
    }

    /**
     * Start the active scan (audit) of the subtree under url, limited to the
     * context when one is given, so nothing outside it is ever attacked;
     * returns the scan id. Fails with the engine's own message when there is
     * nothing under the URL or it lies outside the context.
     */
    public String ascanScan(String url, String contextId) throws Exception { return ascanScan(url, contextId, null); }

    /** As {@link #ascanScan(String, String)}, under the scan policy of that name (see {@link #addScanPolicy}), or the engine's own when null. */
    public String ascanScan(String url, String contextId, String policy) throws Exception {
        Map<String, String> q = p("url", url, "recurse", "true",
                "inScopeOnly", String.valueOf(contextId != null));
        if (contextId != null) q.put("contextId", contextId);
        if (policy != null) q.put("scanPolicyName", policy);
        return str(checked(call("ascan", "action", "scan", q)), "scan");
    }

    /**
     * Start the active scan of one request the engine has already seen, and
     * nothing under it; returns the scan id. The method and body pick out the
     * exact request when the URL has been seen with more than one.
     */
    public String ascanScanOne(String url, String method, String postData) throws Exception { return ascanScanOne(url, method, postData, null); }

    /** As {@link #ascanScanOne(String, String, String)}, under the scan policy of that name, or the engine's own when null. */
    public String ascanScanOne(String url, String method, String postData, String policy) throws Exception {
        Map<String, String> q = p("url", url, "recurse", "false", "inScopeOnly", "false");
        if (policy != null) q.put("scanPolicyName", policy);
        if (method != null && !method.isEmpty()) q.put("method", method);
        if (postData != null && !postData.isEmpty()) q.put("postData", postData);
        return str(checked(call("ascan", "action", "scan", q)), "scan");
    }

    /** The add-on version that audits a request given whole ({@link #auditRequest}). */
    public static final int AUDIT_REQUEST_NEEDS_GATE = 16;

    /**
     * Audit one request the engine holds, found by the request itself and not by its address, method and body alone: the
     * engine's own action does not find a request whose content type and body disagree. The request line must carry the
     * full URL, as it did when the request was sent. Gives the audit's number.
     */
    public String auditRequest(String rawRequest, String policy) throws Exception {
        Map<String, String> q = p("request", rawRequest);
        if (policy != null) q.put("scanPolicyName", policy);
        return str(checked(call("osertsuitegate", "action", "auditRequest", q)), "scan");
    }

    /**
     * Have the engine send a request itself, so that it knows the request and
     * passively scans the response. The request line must carry the full URL.
     */
    public void sendRequest(String rawRequest) throws Exception {
        checked(call("core", "action", "sendRequest", p("request", rawRequest, "followRedirects", "false")));
    }

    // ------------------------------------------------- scanner-only headers

    /** The engine's request initiators that are scanning: active scan, spider and AJAX spider. */
    public static final String SCAN_INITIATORS = "2,3,10";

    /**
     * Set a header on every scanning request the engine sends to URLs matching
     * the pattern, replacing the header when the request already has one.
     * Requests the engine relays for the proxy are not touched.
     */
    public void addScanHeader(String ruleName, String urlRegex, String header, String value) throws Exception {
        checked(call("replacer", "action", "addRule", p(
                "description", ruleName, "enabled", "true", "matchType", "REQ_HEADER",
                "matchRegex", "false", "matchString", header, "replacement", value,
                "initiators", SCAN_INITIATORS, "url", urlRegex)));
    }

    public void removeScanHeader(String ruleName) throws Exception {
        call("replacer", "action", "removeRule", p("description", ruleName));
    }

    /** The names of every header rule in the engine. */
    public List<String> scanHeaderRules() throws Exception {
        List<String> out = new java.util.ArrayList<>();
        JsonValue r = call("replacer", "view", "rules", null);
        JsonValue rules = r == null ? null : r.get("rules");
        // An engine without the add-on answers with an error and no list.
        if (rules == null) throw new Exception("this scan engine does not support adding headers to its requests");
        if (rules != null && rules.isArray()) for (JsonValue v : rules.asArray()) out.add(str(v, "description"));
        return out;
    }

    // ------------------------------------------------- logging in with a browser

    /** One exchange the engine has recorded. */
    public record Recorded(String type, String requestHeader, String requestBody, String responseHeader, String responseBody) {}

    /** The kind the engine gives to what its login browser sends, as against a crawl's or a scan's requests. */
    public static final String LOGIN_TRAFFIC = "11";

    /** Whether this engine has the add-on that logs in with a browser. */
    public boolean canBrowserLogin() throws Exception {
        JsonValue r = call("authentication", "view", "getSupportedAuthenticationMethods", null);
        for (JsonValue v : arr(r, "supportedMethods")) if ("browserBasedAuthentication".equals(v.asString())) return true;
        return false;
    }

    /** Have the context's users log in by filling in the login page in a browser without a window. */
    public void setBrowserLogin(String contextId, String loginUrl) throws Exception {
        checked(call("authentication", "action", "setAuthenticationMethod", p("contextId", contextId,
                "authMethodName", "browserBasedAuthentication",
                "authMethodConfigParams", "loginPageUrl=" + enc(loginUrl) + "&browserId=chrome-headless&loginPageWait=5")));
    }

    /** Add a user with a username and a password to the context; returns the user's id. */
    public String newUser(String contextId, String username, String password) throws Exception {
        String id = str(checked(call("users", "action", "newUser", p("contextId", contextId, "name", username))), "userId");
        checked(call("users", "action", "setAuthenticationCredentials", p("contextId", contextId, "userId", id,
                "authCredentialsConfigParams", "username=" + enc(username) + "&password=" + enc(password))));
        checked(call("users", "action", "setUserEnabled", p("contextId", contextId, "userId", id, "enabled", "true")));
        return id;
    }

    /** Log the user in now. The engine answers the same whether or not the application accepted the login. */
    public void authenticateAsUser(String contextId, String userId) throws Exception {
        checked(call("users", "action", "authenticateAsUser", p("contextId", contextId, "userId", userId)));
    }

    /** When the user's login last ran to its end, in milliseconds, or 0 when it never has. */
    public long lastLogin(String contextId, String userId) throws Exception {
        String v = str(call("users", "view", "getAuthenticationState", p("contextId", contextId, "userId", userId)),
                "lastSuccessfulAuthTimeInMs");
        try { return Long.parseLong(v); } catch (RuntimeException e) { return 0; }
    }

    /** How many exchanges with the site the engine has recorded. */
    public int messageCount(String baseurl) throws Exception {
        return intOf(call("core", "view", "numberOfMessages", p("baseurl", baseurl)), "numberOfMessages");
    }

    /** The exchanges with the site the engine recorded after the first {@code skip} of them, oldest first. */
    public List<Recorded> messagesAfter(String baseurl, int skip, int count) throws Exception {
        List<Recorded> out = new java.util.ArrayList<>();
        JsonValue r = call("core", "view", "messages", p("baseurl", baseurl,
                "start", String.valueOf(skip + 1), "count", String.valueOf(count)));
        JsonValue ms = r == null ? null : r.get("messages");
        if (ms != null && ms.isArray()) for (JsonValue m : ms.asArray())
            out.add(new Recorded(str(m, "type"), osertsuite.proxy.EngineRelay.withoutOwnCredential(str(m, "requestHeader")), str(m, "requestBody"),
                    str(m, "responseHeader"), str(m, "responseBody")));
        return out;
    }

    /** Switch passive checks off by their ids. */
    public void disablePassiveChecks(String ids) throws Exception {
        call("pscan", "action", "disableScanners", p("ids", ids));
    }

    /** Whether the two crawlers pass over links and buttons that log out, by the engine's own reckoning of what those are. */
    public void setLogoutAvoidance(boolean on) throws Exception {
        call("spider", "action", "setOptionLogoutAvoidance", p("Boolean", String.valueOf(on)));
        call("ajaxSpider", "action", "setOptionLogoutAvoidance", p("Boolean", String.valueOf(on)));
    }

    /** Ask the address for its GraphQL schema and request what it describes; false when it is not such an endpoint. */
    public boolean importGraphql(String endpoint) {
        try { checked(call("graphql", "action", "importUrl", p("endurl", endpoint))); return true; }
        catch (Exception e) { return false; }
    }

    /** Fetch the address through the engine, so it is recorded with the site, and give the body of a 200 answer ("" for any other). */
    public String fetchBody(String url) throws Exception {
        List<JsonValue> got = arr(call("core", "action", "accessUrl", p("url", url, "followRedirects", "true")), "accessUrl");
        if (got.isEmpty()) return "";
        JsonValue last = got.get(got.size() - 1);
        String head = str(last, "responseHeader");
        String body = str(last, "responseBody");
        return head != null && head.matches("(?s)HTTP/\\S+ 200\\b.*") && body != null ? body : "";
    }

    /** Read the WSDL at the address and request each operation it describes; they join the site's addresses. */
    public void importWsdl(String url) throws Exception {
        call("soap", "action", "importUrl", p("url", url));
    }

    /** Where the crawler looks for addresses besides the links of a page: robots.txt, sitemap.xml and comments. */
    public void setSpiderSources(boolean robots, boolean sitemap, boolean comments) throws Exception {
        call("spider", "action", "setOptionParseRobotsTxt", p("Boolean", String.valueOf(robots)));
        call("spider", "action", "setOptionParseSitemapXml", p("Boolean", String.valueOf(sitemap)));
        call("spider", "action", "setOptionParseComments", p("Boolean", String.valueOf(comments)));
    }

    /** Whether the browser crawl clicks every element, or only the usual ones (links, buttons, inputs). */
    public void setAjaxClickAll(boolean all) throws Exception {
        call("ajaxSpider", "action", "setOptionClickDefaultElems", p("Boolean", String.valueOf(!all)));
    }

    private String ownAgent;      // the engine's User-Agent before a scan first changed it
    private String browserAgent;  // the User-Agent argument its browsers were last given

    /** The User-Agent of the engine's requests and of its browsers; empty puts back the engine's own. */
    public synchronized void setUserAgent(String agent) throws Exception {
        if (ownAgent == null) ownAgent = str(call("network", "view", "getDefaultUserAgent", null), "getDefaultUserAgent");
        boolean custom = agent != null && !agent.isBlank();
        call("network", "action", "setDefaultUserAgent", p("userAgent", custom ? agent.strip() : ownAgent == null ? "" : ownAgent));
        String arg = custom ? "--user-agent=" + agent.strip() : null;
        if (java.util.Objects.equals(arg, browserAgent)) return;
        if (browserAgent != null) setBrowserArgument(browserAgent, false);
        if (arg != null) setBrowserArgument(arg, true);
        browserAgent = arg;
    }

    /**
     * The SOCKS proxy the engine's own connections go through (its crawls, its audits and the traffic the
     * proxy sends on through it); null turns it off.
     *
     * @param dns whether names are left to the SOCKS proxy to resolve
     */
    public synchronized void setSocksProxy(osertsuite.core.UpstreamProxy proxy, boolean dns) throws Exception {
        if (proxy == null) {
            checked(call("network", "action", "setSocksProxyEnabled", p("enabled", "false")));
            return;
        }
        checked(call("network", "action", "setSocksProxy", p("host", proxy.host, "port", String.valueOf(proxy.port),
                "version", "5", "useDns", String.valueOf(dns),
                "username", proxy.user == null ? "" : proxy.user, "password", proxy.pass == null ? "" : proxy.pass)));
        checked(call("network", "action", "setSocksProxyEnabled", p("enabled", "true")));
    }

    /**
     * The upstream proxy everything the engine sends goes through, with the user name and password it must give there: Open
     * Suite's relay, which sends each request on following the user's network settings.
     */
    public synchronized void setHttpProxy(String host, int port, String realm, String user, String password) throws Exception {
        checked(call("network", "action", "setHttpProxy", p("host", host, "port", String.valueOf(port),
                "realm", realm, "username", user, "password", password)));
        checked(call("network", "action", "setHttpProxyAuthEnabled", p("enabled", "true")));
        checked(call("network", "action", "setHttpProxyEnabled", p("enabled", "true")));
    }

    private int ownTimeout = -1;  // the engine's timeout before a scan first changed it

    /** How long the engine waits on a connection, in seconds: 0 is for ever, and below 0 puts back the engine's own. */
    public synchronized void setTimeoutSecs(int seconds) throws Exception {
        if (ownTimeout < 0) ownTimeout = Math.max(0, intOf(call("network", "view", "getConnectionTimeout", null), "getConnectionTimeout"));
        int given = seconds < 0 ? ownTimeout : seconds;
        call("network", "action", "setConnectionTimeout", p("timeout", String.valueOf(given)));
        // The engine's requests go on through OSERT Suite's relay, which waits as long as the engine was told to.
        osertsuite.proxy.EngineRelay.timeoutSecs(given);
    }

    private List<String[]> ownSkips;   // the engine's list of parameters left alone, before a scan first changed it

    /** The parameters the audit sends no payload to; null puts back the engine's own list. */
    public synchronized void setSkippedParams(List<ScanConfig.Skip> skips) throws Exception {
        List<JsonValue> now = arr(call("ascan", "view", "excludedParams", null), "excludedParams");
        if (ownSkips == null) {
            ownSkips = new java.util.ArrayList<>();
            for (JsonValue e : now) ownSkips.add(new String[]{str(e, "parameter"), str(e.get("type"), "id"), str(e, "url")});
        }
        for (int i = now.size() - 1; i >= 0; i--) call("ascan", "action", "removeExcludedParam", p("idx", String.valueOf(i)));
        if (skips == null) {
            for (String[] e : ownSkips) call("ascan", "action", "addExcludedParam", p("name", e[0], "type", e[1], "url", e[2] == null ? "*" : e[2]));
            return;
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ScanConfig.Skip s : skips) {
            if (s.expression() == null || s.expression().isBlank() || !seen.add(s.typeId() + " " + s.regex())) continue;
            call("ascan", "action", "addExcludedParam", p("name", s.regex(), "type", String.valueOf(s.typeId()), "url", "*"));
        }
    }

    /** Whether the crawler keeps cookies it is sent; off while a session's own cookies are forced. */
    public void setSpiderAcceptCookies(boolean on) throws Exception {
        call("spider", "action", "setOptionAcceptCookies", p("Boolean", String.valueOf(on)));
    }

    public int ascanStatus(String id) throws Exception {
        return intOf(call("ascan", "view", "status", p("scanId", id)), "status");
    }

    /** Stop the active scan so the engine stops attacking and releases it. */
    public void ascanStop(String id) throws Exception {
        call("ascan", "action", "stop", p("scanId", id));
    }

    public void ascanPause(String id) throws Exception {
        call("ascan", "action", "pause", p("scanId", id));
    }

    public void ascanResume(String id) throws Exception {
        call("ascan", "action", "resume", p("scanId", id));
    }

    // ------------------------------------------------- AJAX spider (JavaScript)

    /**
     * Tell the engine where the browser and its driver are. The engine is also
     * told when it starts, but a browser fetched after that is known only here.
     */
    public void setBrowserPaths(String chrome, String driver) throws Exception {
        if (chrome != null) call("selenium", "action", "setOptionChromeBinaryPath", p("String", chrome));
        if (driver != null) call("selenium", "action", "setOptionChromeDriverPath", p("String", driver));
    }

    /** Pick the browser the AJAX spider drives, e.g. "chrome-headless". */
    public void setAjaxBrowser(String browserId) throws Exception {
        call("ajaxSpider", "action", "setOptionBrowserId", p("String", browserId));
    }

    /**
     * Let the engine's browser start without its sandbox, or put the sandbox
     * back. Some Linux systems refuse the sandbox, and the browser then does not
     * start at all.
     */
    public void setBrowserSandboxOff(boolean off) throws Exception {
        Map<String, String> q = p("browser", "chrome", "argument", "--no-sandbox");
        if (off) {
            q.put("enabled", "true");
            call("selenium", "action", "addBrowserArgument", q);
        } else {
            call("selenium", "action", "removeBrowserArgument", q);
        }
    }

    /** The engine's client for out-of-band servers of the Interactsh kind, by the name the engine gives it. */
    static final String OUT_OF_BAND_SERVICE = "Interactsh";

    /** The server the engine's out-of-band client is set to, or empty where it has none (as the engine comes). */
    public String outOfBandServer() throws Exception {
        String server = str(checked(call("oast", "view", "getInteractshOptions", p())), "server");
        return server == null ? "" : server;
    }

    /**
     * Give the engine's out-of-band client its server. The engine does not take an empty token, so a server that
     * has none is given a blank one: the engine then sends an empty Authorization header, which such a server does not read.
     */
    public void setOutOfBandServer(String server, String token, int pollSecs) throws Exception {
        checked(call("oast", "action", "setInteractshOptions", p("server", server, "pollInSecs", String.valueOf(pollSecs),
                "authToken", token == null || token.isBlank() ? " " : token)));
    }

    /** Version 13 of OSERT Suite's add-on says whether the engine's out-of-band client is registered, and has it ask its server at once. */
    public static final int OUT_OF_BAND_NEEDS_GATE = 13;

    /**
     * Have the engine's out-of-band client registered with its server now. Empty when it is, or else why not.
     *
     * @param fresh the server was changed while the engine ran: the client forgets what it kept for the earlier one
     */
    public String outOfBandRegister(boolean fresh) throws Exception {
        String failed = str(checked(call("osertsuitegate", "action", "outOfBandRegister", p("fresh", fresh ? "1" : "0"))), "failed");
        return failed == null ? "" : failed;
    }

    /** Version 17 of OSERT Suite's add-on has the engine's out-of-band client register again with a server that no longer knows it. */
    public static final int OUT_OF_BAND_AGAIN_NEEDS_GATE = 17;

    /**
     * The out-of-band server no longer holds the engine's registration: have the client register again, under the identifier
     * it has, so that what the scan has sent out is still heard of. Empty when it is registered, or else why not.
     */
    public String outOfBandRegisterAgain() throws Exception {
        if (gateVersion() < OUT_OF_BAND_AGAIN_NEEDS_GATE) return "the engine's add-on is older than this";
        String failed = str(checked(call("osertsuitegate", "action", "outOfBandRegister", p("again", "1"))), "failed");
        return failed == null ? "" : failed;
    }

    /** Have the engine ask its out-of-band server now what has called, and raise what it hears. Empty when asked, or else why not. */
    public String outOfBandPoll() throws Exception {
        String failed = str(checked(call("osertsuitegate", "action", "outOfBandPoll", p())), "failed");
        return failed == null ? "" : failed;
    }

    /** Have the active rules that need an out-of-band service use the engine's client, or none. */
    public void setOutOfBandChecks(boolean on) throws Exception {
        checked(call("oast", "action", "setActiveScanService", p("name", on ? OUT_OF_BAND_SERVICE : "None")));
    }

    /** The names of form fields the engine takes for anti-forgery tokens and refreshes before each test. */
    public List<String> formTokenNames() throws Exception {
        List<String> out = new java.util.ArrayList<>();
        JsonValue v = call("acsrf", "view", "optionTokensNames", p()).get("optionTokensNames");
        if (v != null && v.isArray()) for (JsonValue n : v.asArray()) out.add(n.asString());
        return out;
    }

    public void addFormToken(String name) throws Exception {
        call("acsrf", "action", "addOptionToken", p("String", name));
    }

    public void removeFormToken(String name) throws Exception {
        call("acsrf", "action", "removeOptionToken", p("String", name));
    }

    /** Set one of the engine's global variables, which its add-ons can read. */
    public void setGlobalVar(String key, String value) throws Exception {
        call("script", "action", "setGlobalVar", p("varKey", key, "varValue", value));
    }

    public void clearGlobalVar(String key) throws Exception {
        call("script", "action", "clearGlobalVar", p("varKey", key));
    }

    /** How many add-ons the marketplace offers this engine; 0 when it could not be reached. */
    public int marketplaceSize() throws Exception {
        return arr(call("autoupdate", "view", "marketplaceAddons", null), "marketplaceAddons").size();
    }

    /** Download an add-on from the marketplace, with whatever it needs, and install it in this engine. The engine checks each file's hash. */
    public void installAddon(String id) throws Exception {
        checked(call("autoupdate", "action", "installAddon", p("id", id)));
    }

    private volatile int gateVersion = -1;

    /**
     * The version of OSERT Suite's own add-on in this engine, or 0 when it is
     * not there. Version 2 applies a scan's session itself, sparing a header
     * or cookie that a check has changed, and holds one scan without holding
     * the others of the same site. Version 3 names the alerts raised since a
     * given one, so they need not all be listed again each time. Version 4
     * tells which rules an audit has started on which addresses. Version 5
     * lists the requests recorded since a given one, passing over any the
     * engine cannot read back. Version 6 tells the number of the last request
     * recorded.
     */
    public int gateVersion() {
        int v = gateVersion;
        if (v >= 0) return v;
        v = 0;
        try {
            for (JsonValue a : arr(call("autoupdate", "view", "installedAddons", null), "installedAddons")) {
                if (!"osertsuitegate".equalsIgnoreCase(str(a, "id"))) continue;
                String ver = str(a, "version");
                v = ver == null ? 1 : Integer.parseInt(ver.replaceAll("[^0-9].*$", ""));
            }
        } catch (Exception e) {
            return 0;   // asked again next time: the engine may only be busy
        }
        gateVersion = v;
        return v;
    }

    /** Add or take away an argument the engine starts its browsers with. */
    public void setBrowserArgument(String argument, boolean on) throws Exception {
        Map<String, String> q = p("browser", "chrome", "argument", argument);
        if (on) {
            q.put("enabled", "true");
            call("selenium", "action", "addBrowserArgument", q);
        } else {
            call("selenium", "action", "removeBrowserArgument", q);
        }
    }

    /** Bound the AJAX spider's concurrent headless-browser pool. */
    public void setAjaxBrowsers(int n) throws Exception {
        call("ajaxSpider", "action", "setOptionNumberOfBrowsers", p("Integer", String.valueOf(n)));
    }

    /**
     * Start the AJAX spider over the URL, kept inside the context when one is
     * given; it executes JavaScript as it crawls.
     */
    public void ajaxSpiderScan(String url, String contextName) throws Exception {
        Map<String, String> q = p("url", url, "inScope", "false");
        if (contextName != null) q.put("contextName", contextName);
        checked(call("ajaxSpider", "action", "scan", q));
    }

    /** "running" while the AJAX spider is working, "stopped" once it is done. */
    public String ajaxSpiderStatus() throws Exception {
        return str(call("ajaxSpider", "view", "status", null), "status");
    }

    /** Stop the AJAX spider early (e.g. when a time budget is reached). */
    public void ajaxSpiderStop() throws Exception {
        call("ajaxSpider", "action", "stop", null);
    }

    public int numberOfAlerts(String baseurl) throws Exception {
        return intOf(call("core", "view", "numberOfAlerts", p("baseurl", baseurl)), "numberOfAlerts");
    }

    /**
     * The number of unique locations (endpoints) under {@code baseurl} that ZAP
     * has discovered, counted at node granularity: a path plus its set of
     * parameter names, with parameter *values* collapsed. So {@code /p?id=2} and
     * {@code /p?id=3} count once, while {@code /p?d=1} counts separately. This
     * reads ZAP's site tree, so it combines the traditional and AJAX spiders
     * with no double counting.
     */
    /** Every URL the engine has in its site tree under this site. */
    public List<String> urls(String baseurl) throws Exception {
        List<String> out = new java.util.ArrayList<>();
        for (JsonValue u : arr(call("core", "view", "urls", p("baseurl", baseurl)), "urls")) {
            String url = u.asString();
            if (url != null) out.add(url);
        }
        return out;
    }

    /** Take a URL out of the engine's site tree, so it is neither counted nor audited. */
    public void deleteSiteNode(String url) throws Exception {
        call("core", "action", "deleteSiteNode", p("url", url));
    }

    /** The URLs a crawl found and did not request because they were outside what it may request. */
    public List<String> spiderOutOfScope(String scanId) throws Exception {
        List<String> out = new java.util.ArrayList<>();
        JsonValue r = call("spider", "view", "fullResults", p("scanId", scanId));
        for (JsonValue part : arr(r, "fullResults")) {
            if (part == null || !part.isObject()) continue;
            for (JsonValue u : arr(part, "urlsOutOfScope")) {
                String url = u.isObject() ? str(u, "url") : u.asString();
                if (url != null) out.add(url);
            }
        }
        return out;
    }

    public int uniqueLocations(String baseurl) throws Exception {
        java.util.Set<String> nodes = new java.util.HashSet<>();
        for (JsonValue u : arr(call("core", "view", "urls", p("baseurl", baseurl)), "urls")) {
            String url = u.asString();
            if (url != null) nodes.add(nodeKey(url));
        }
        return nodes.size();
    }

    /** host + path + the sorted set of query-parameter names (values dropped). */
    static String nodeKey(String url) {
        try {
            java.net.URI u = java.net.URI.create(url);
            StringBuilder b = new StringBuilder();
            if (u.getHost() != null) b.append(u.getHost());
            b.append(u.getRawPath() == null ? "/" : u.getRawPath());
            String q = u.getRawQuery();
            if (q != null && !q.isEmpty()) {
                java.util.TreeSet<String> names = new java.util.TreeSet<>();
                for (String pair : q.split("&")) {
                    if (pair.isEmpty()) continue;
                    int eq = pair.indexOf('=');
                    names.add(eq >= 0 ? pair.substring(0, eq) : pair);
                }
                b.append('?').append(String.join("&", names));
            }
            return b.toString();
        } catch (Exception e) {
            return url;   // unparseable: treat the raw URL as its own node
        }
    }

    public List<JsonValue> alerts(String baseurl, int start, int count) throws Exception {
        return arr(call("core", "view", "alerts",
                p("baseurl", baseurl, "start", String.valueOf(start), "count", String.valueOf(count))), "alerts");
    }

    public List<JsonValue> messages(String baseurl, int start, int count) throws Exception {
        return arr(call("core", "view", "messages",
                p("baseurl", baseurl, "start", String.valueOf(start), "count", String.valueOf(count))), "messages");
    }

    /** The alerts raised after a given one: their numbers, the last number looked at, and the highest there is. */
    public record NewAlerts(List<Integer> ids, int last, int top) {}

    /**
     * Ask OSERT Suite's add-on which alerts are newer than the one numbered
     * {@code after}, on URLs beginning with {@code baseurl} where one is given.
     * Needs version {@link AlertFeed#NEEDS_GATE} of the add-on.
     */
    public NewAlerts alertIdsAfter(int after, String baseurl) throws Exception {
        JsonValue v = call("osertsuitegate", "view", "alertIds",
                p("after", String.valueOf(after), "baseurl", baseurl == null ? "" : baseurl));
        String last = str(v, "last"), top = str(v, "top"), ids = str(v, "ids");
        if (last == null || top == null) throw new java.io.IOException("the engine did not list its new alerts");
        List<Integer> out = new java.util.ArrayList<>();
        if (ids != null) for (String id : ids.split(",")) if (!id.isBlank()) out.add(Integer.parseInt(id.trim()));
        return new NewAlerts(out, Integer.parseInt(last.trim()), Integer.parseInt(top.trim()));
    }

    /** One answer of the add-on about an audit's rules: see {@link RuleFeed#take}. */
    public record RuleSteps(String rules, String steps, String names, String addresses, int next, boolean more) {}

    /**
     * Ask OSERT Suite's add-on how the rules of an audit stand and which it has
     * started on which addresses since step {@code after}; the caller says how
     * many rule names and addresses it already holds. Needs version
     * {@link RuleFeed#NEEDS_GATE} of the add-on.
     */
    public RuleSteps ruleSteps(String scanId, int after, int names, int addresses) throws Exception {
        JsonValue v = call("osertsuitegate", "view", "ruleSteps", p("scanId", scanId, "after", String.valueOf(after),
                "names", String.valueOf(names), "addresses", String.valueOf(addresses)));
        String next = str(v, "next");
        if (next == null) throw new java.io.IOException("the engine did not report its rules");
        return new RuleSteps(str(v, "rules"), str(v, "steps"), str(v, "names"), str(v, "addresses"),
                Integer.parseInt(next.trim()), "1".equals(str(v, "more")));
    }

    /** How many requests were sent, answered and failed, and how many failed since the last answer; see {@link #outcomes}. */
    public record Outcome(long sent, long answered, long failed, long streak) {
        public static final Outcome NONE = new Outcome(0, 0, 0, 0);
    }

    /** The crawl's and the audit's {@link Outcome} for one site. */
    public record SiteOutcomes(Outcome crawl, Outcome audit) {}

    /**
     * Ask OSERT Suite's add-on how the requests the crawl and the audit sent to a site, given as host:port, have fared.
     * A request counts as failed once it has been waiting for its answer longer than the engine's timeout when it was
     * sent, and a little more; with no timeout, none fails. The counts run from when the engine started. Needs version {@link #OUTCOMES_NEEDS_GATE}
     * of the add-on.
     */
    public SiteOutcomes outcomes(String site) throws Exception {
        JsonValue v = call("osertsuitegate", "view", "outcomes", p("site", site));
        if (str(v, "crawl.sent") == null || str(v, "audit.sent") == null) throw new java.io.IOException("the engine did not report its requests' outcomes");
        return new SiteOutcomes(outcome(v, "crawl"), outcome(v, "audit"));
    }

    /** Addresses of requests that were not answered in time, and how many requests are still waiting and may yet fail; see {@link #takeFailedRequests}. */
    public record Failed(List<String> addresses, int waiting) {}

    /**
     * The addresses of the crawl's requests to a site, given as host:port, that were not answered in time, since the last
     * call: at most {@code most}, in the order their answers were due. Each is given once. Only plain GET requests are kept,
     * as those can be asked for again. It also says how many requests to the site are still waiting, which may yet fail: a
     * request counts as failed some time after the engine's own timeout. Needs version {@link #FAILED_NEEDS_GATE} of the add-on.
     */
    public Failed takeFailedRequests(String site, int most) throws Exception {
        JsonValue v = call("osertsuitegate", "action", "takeFailed", p("site", site, "count", String.valueOf(most)));
        String addresses = str(v, "addresses"), waiting = str(v, "waiting");
        if (addresses == null || waiting == null) throw new java.io.IOException("the engine did not give the requests that failed");
        List<String> out = new java.util.ArrayList<>();
        for (String line : addresses.split("\n")) if (!line.isBlank()) out.add(line.strip());
        return new Failed(out, Integer.parseInt(waiting.trim()));
    }

    private static Outcome outcome(JsonValue v, String what) {
        return new Outcome(Long.parseLong(str(v, what + ".sent")), Long.parseLong(str(v, what + ".answered")),
                Long.parseLong(str(v, what + ".failed")), Long.parseLong(str(v, what + ".streak")));
    }

    /** One alert by its number, or null where there is none. */
    public JsonValue alert(int id) throws Exception {
        JsonValue v = call("core", "view", "alert", p("id", String.valueOf(id)));
        return v == null ? null : v.get("alert");
    }

    public JsonValue message(String id) throws Exception {
        JsonValue v = call("core", "view", "message", p("id", id));
        return v == null ? null : v.get("message");
    }

    /** Total messages ZAP has recorded this session (all tools). */
    /** Requests recorded since a given one: the requests, the number of the last record looked at, how many were unreadable, and whether more wait. */
    public record History(List<JsonValue> messages, int next, int skipped, boolean more) {}

    /** The version of the add-on that lists the engine's requests from a given one on, passing over any it cannot read. */
    public static final int HISTORY_NEEDS_GATE = 5;
    public static final int LAST_MESSAGE_NEEDS_GATE = 6;
    /** Version 7 takes in copies of the proxy's traffic for the passive checks. */
    public static final int RECORD_NEEDS_GATE = 7;
    /** Version 8 tells how the requests sent to a site have fared. */
    public static final int OUTCOMES_NEEDS_GATE = 8;
    /** Version 9 gives the addresses of the crawl's requests that failed. */
    public static final int FAILED_NEEDS_GATE = 9;
    /** Version 9 limits the insertion points an audit uses. */
    public static final int POINT_LIMITS_NEEDS_GATE = 9;
    /** Version 10 can leave out all but the first element of an array. */
    public static final int ARRAY_POINTS_NEEDS_GATE = 10;

    /** Version 12 leaves out a point whose probes keep failing. */
    public static final int FAILING_POINTS_NEED_GATE = 12;

    /** The version of the add-on these limits need. */
    public static int gateNeededFor(ScanConfig.PointLimits limits) {
        if (limits.failChecks() > 0) return FAILING_POINTS_NEED_GATE;
        return limits.firstArrayElementOnly() ? ARRAY_POINTS_NEEDS_GATE : POINT_LIMITS_NEEDS_GATE;
    }

    /**
     * Limit the insertion points the audit uses from now on, or lift the limit with {@link ScanConfig.PointLimits#OFF}. The
     * engine itself has no such setting, so this is OSERT Suite's add-on's: it needs the version {@link #gateNeededFor} gives.
     * What the engine learnt of frequent points in an earlier scan is forgotten.
     *
     * @return whether the engine can apply the limits; false when the add-on could not put itself in front of the engine's points
     */
    public boolean setPointLimits(ScanConfig.PointLimits limits) throws Exception {
        JsonValue v = checked(call("osertsuitegate", "action", "pointLimits", p("max", String.valueOf(limits.maxPerRequest()),
                "frequentKinds", String.valueOf(engineKinds(limits.frequentKinds())),
                "frequentAfter", String.valueOf(limits.frequentKinds() == 0 ? 0 : ScanConfig.PointLimits.FREQUENT_AFTER),
                "firstArrayElement", limits.firstArrayElementOnly() ? "1" : "0",
                "failChecks", String.valueOf(limits.failChecks()))));
        return "true".equals(str(v, "applicable"));
    }

    /** Where the engine takes copies, and the most of a request's and of a response's body it keeps; asked once. */
    private volatile String[] copies;

    /**
     * Hand the engine a copy of one exchange the proxy made, the request and the response as they went over the wire: the
     * engine records it, and checks it passively, as it would traffic through its own proxy. The copy goes as a file in the
     * engine's folder for them, named at random, and the call names the file: a call's parameters are read as text, which
     * for a body of some megabytes takes the engine many seconds. A body larger than the engine keeps is not handed over,
     * as the engine would not have recorded it from its own proxy either. Returns whether the engine took the copy.
     */
    public boolean record(String url, byte[] request, byte[] response, long sentMillis, long tookMillis) throws Exception {
        String[] c = copies;
        if (c == null) {
            JsonValue v = checked(call("osertsuitegate", "view", "copies", null));
            c = new String[]{ str(v, "dir"), str(v, "requestBodySize"), str(v, "responseBodySize") };
            if (c[0] == null || c[0].isEmpty()) throw new Exception("the engine named no folder for copies");
            copies = c;
        }
        if (bodyLength(request) > Long.parseLong(c[1]) || bodyLength(response) > Long.parseLong(c[2])) return false;
        byte[] random = new byte[16];
        RANDOM.nextBytes(random);
        String name = java.util.HexFormat.of().formatHex(random) + ".copy";
        java.nio.file.Path file = java.nio.file.Path.of(c[0]).resolve(name);
        try {
            try (java.io.DataOutputStream out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(
                    java.nio.file.Files.newOutputStream(file, java.nio.file.StandardOpenOption.CREATE_NEW), 1 << 16))) {
                byte[] u = url.getBytes(StandardCharsets.UTF_8);
                out.writeInt(COPY_MARK);
                out.writeInt(u.length);
                out.write(u);
                out.writeLong(sentMillis);
                out.writeLong(tookMillis);
                out.writeInt(request.length);
                out.writeInt(response.length);
                out.write(request);
                out.write(response);
            }
            return "true".equals(str(checked(call("osertsuitegate", "action", "recordFile", p("file", name))), "recorded"));
        } finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    /** The mark a copy's file starts with: "OSC1". */
    static final int COPY_MARK = 0x4f534331;

    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    /** How long a message's body is: what follows the blank line after its head. */
    static int bodyLength(byte[] raw) {
        for (int i = 0; i + 3 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') return raw.length - (i + 4);
        }
        return 0;
    }

    /** The number of the last request the engine recorded. Needs version {@link #LAST_MESSAGE_NEEDS_GATE} of the add-on. */
    public int lastMessage() throws Exception {
        return intOf(call("osertsuitegate", "view", "lastMessage", null), "last");
    }


    /**
     * Ask OSERT Suite's add-on for the requests recorded after the one numbered
     * {@code after}. Needs version {@link #HISTORY_NEEDS_GATE} of the add-on.
     */
    public History messagesAfter(int after, int count) throws Exception {
        List<JsonValue> all = arr(call("osertsuitegate", "view", "messages",
                p("after", String.valueOf(after), "count", String.valueOf(count))), "messages");
        List<JsonValue> messages = new java.util.ArrayList<>();
        int next = after, skipped = 0;
        boolean more = false;
        for (JsonValue m : all) {
            String n = str(m, "next");
            if (n == null || n.isEmpty() || str(m, "requestHeader") != null && !str(m, "requestHeader").isEmpty()) { messages.add(m); continue; }
            try { next = Integer.parseInt(n.trim()); } catch (NumberFormatException e) { /* stays where it was */ }
            try { skipped = Integer.parseInt(String.valueOf(str(m, "skipped")).trim()); } catch (NumberFormatException e) { /* none said */ }
            more = "1".equals(str(m, "more"));
        }
        return new History(messages, next, skipped, more);
    }

    public int numberOfMessages() throws Exception {
        return intOf(call("core", "view", "numberOfMessages", null), "numberOfMessages");
    }

    /** A slice of ZAP's complete message history, for streaming into the logger. */
    public List<JsonValue> messages(int start, int count) throws Exception {
        return arr(call("core", "view", "messages",
                p("start", String.valueOf(start), "count", String.valueOf(count))), "messages");
    }

    public void shutdown() throws Exception {
        call("core", "action", "shutdown", null);
    }

    // ------------------------------------------------- passive scan-rule config

    /** Every passive rule ZAP has: id, name, enabled, alertThreshold, quality. */
    public List<JsonValue> passiveScanners() throws Exception {
        return arr(call("pscan", "view", "scanners", null), "scanners");
    }

    public void setPassiveEnabled(String id, boolean enabled) throws Exception {
        checked(call("pscan", "action", enabled ? "enableScanners" : "disableScanners", p("ids", id)));
    }

    /** threshold is one of OFF, DEFAULT, LOW, MEDIUM, HIGH. */
    public void setPassiveThreshold(String id, String threshold) throws Exception {
        checked(call("pscan", "action", "setScannerAlertThreshold", p("id", id, "alertThreshold", threshold)));
    }

    // -------------------------------------------------- active scan-rule config

    /** Every active rule ZAP has: id, name, enabled, attackStrength, alertThreshold. */
    public List<JsonValue> activeScanners() throws Exception {
        return arr(call("ascan", "view", "scanners", null), "scanners");
    }

    public void setActiveEnabled(String id, boolean enabled) throws Exception {
        checked(call("ascan", "action", enabled ? "enableScanners" : "disableScanners", p("ids", id)));
    }

    /** strength is one of LOW, MEDIUM, HIGH, INSANE, DEFAULT. */
    public void setActiveStrength(String id, String strength) throws Exception {
        checked(call("ascan", "action", "setScannerAttackStrength", p("id", id, "attackStrength", strength)));
    }

    /** threshold is one of OFF, DEFAULT, LOW, MEDIUM, HIGH. */
    public void setActiveThreshold(String id, String threshold) throws Exception {
        checked(call("ascan", "action", "setScannerAlertThreshold", p("id", id, "alertThreshold", threshold)));
    }

    /**
     * Set the attack strength (LOW, MEDIUM, HIGH, INSANE) on every active rule, so
     * the whole default scan policy probes at the one intensity. Applied rule by
     * rule because ZAP has no single global strength control; a rule ZAP refuses
     * is skipped rather than failing the whole call.
     */
    public void setAllAttackStrength(String strength) throws Exception {
        for (JsonValue s : activeScanners()) {
            String id = str(s, "id");
            if (id != null) try { setActiveStrength(id, strength); }
            catch (Exception e) { Debug.log("strength for active rule " + id + ": " + e); }
        }
        // Read back: a rule the engine left at another level is set once more.
        for (JsonValue s : activeScanners()) {
            String id = str(s, "id"), now = str(s, "attackStrength");
            if (id != null && now != null && !now.equalsIgnoreCase(strength) && !"DEFAULT".equalsIgnoreCase(now))
                try { setActiveStrength(id, strength); } catch (Exception e) { Debug.log("strength for active rule " + id + ": " + e); }
        }
    }

    /** Set the alert threshold (OFF, LOW, MEDIUM, HIGH) on every active rule. */
    public void setAllAlertThreshold(String threshold) throws Exception {
        for (JsonValue s : activeScanners()) {
            String id = str(s, "id");
            if (id != null) try { setActiveThreshold(id, threshold); }
            catch (Exception e) { Debug.log("threshold for active rule " + id + ": " + e); }
        }
    }

    // ------------------------------------------------------- scan policies

    /**
     * Make a scan policy of its own, which a scan can be started under, so that what it runs is chosen for that scan and the engine's own
     * policy is left as it was. The policy starts with every rule on at the engine's defaults; {@link ScanPolicy} sets it as wanted.
     */
    public void addScanPolicy(String name, String strength, String threshold) throws Exception {
        checked(call("ascan", "action", "addScanPolicy", p("scanPolicyName", name, "attackStrength", strength, "alertThreshold", threshold)));
    }

    /** Take a scan policy away. A policy a scan is running under is not taken away until it is over. */
    public void removeScanPolicy(String name) throws Exception {
        call("ascan", "action", "removeScanPolicy", p("scanPolicyName", name));
    }

    /** Turn the rules with these numbers on or off in a scan policy. */
    public void setPolicyEnabled(String policy, java.util.Collection<String> ids, boolean enabled) throws Exception {
        if (ids.isEmpty()) return;
        checked(call("ascan", "action", enabled ? "enableScanners" : "disableScanners", p("ids", String.join(",", ids), "scanPolicyName", policy)));
    }

    /** The strength of a rule in a scan policy (LOW, MEDIUM, HIGH, INSANE, DEFAULT). */
    public void setPolicyStrength(String policy, String id, String strength) throws Exception {
        checked(call("ascan", "action", "setScannerAttackStrength", p("id", id, "attackStrength", strength, "scanPolicyName", policy)));
    }

    /** The alert threshold of a rule in a scan policy (OFF, DEFAULT, LOW, MEDIUM, HIGH). */
    public void setPolicyThreshold(String policy, String id, String threshold) throws Exception {
        checked(call("ascan", "action", "setScannerAlertThreshold", p("id", id, "alertThreshold", threshold, "scanPolicyName", policy)));
    }

    // ----------------------------------------------- active scan engine options

    /**
     * Which request locations the active scan injects payloads into, as a bitmask
     * of query string, POST body, URL path, headers and cookies (see
     * {@link ScanConfig}). More locations means broader coverage and more requests.
     */
    public void setInjectableParams(int mask) throws Exception {
        // The names of parameters are not the engine's kind of insertion point: see setNameInsertionPoints.
        call("ascan", "action", "setOptionTargetParamsInjectable", p("Integer", String.valueOf(engineKinds(mask))));
    }

    /** Version 9 can use the names of parameters as insertion points. */
    public static final int NAMES_NEED_GATE = 9;
    /** Version 10 can use the leaves of JSON inside a parameter's value as insertion points. */
    public static final int NESTED_NEEDS_GATE = 10;
    /** Version 11 can move a parameter from one place of a request to another as an insertion point. */
    public static final int RELOCATION_NEEDS_GATE = 11;

    /**
     * Have audits also move a parameter from one place of a request (the URL query, the body, the cookies) to another, with each
     * payload as its value, as the bits of {@code ways} say (the configuration's {@link ScanConfig#RELOCATE_ALL} bits brought down
     * by {@link ScanConfig#RELOCATION_SHIFT}); 0 for none. The engine has no such kind, so this is OSERT Suite's add-on's, which needs
     * version {@link #RELOCATION_NEEDS_GATE}. It stays as set for every scan.
     */
    public void setRelocations(int ways) throws Exception {
        JsonValue v = checked(call("osertsuitegate", "action", "relocations", p("ways", String.valueOf(ways))));
        if (!String.valueOf(ways).equals(str(v, "ways"))) throw new java.io.IOException("the engine did not take the setting");
    }

    /**
     * Have audits use the leaves of the JSON that query parameters and form parameters carry, each on its own, as insertion points, or stop. The engine has no such
     * kind, so this is OSERT Suite's add-on's, which needs version {@link #NESTED_NEEDS_GATE}. It stays as set for every scan.
     */
    public void setNestedInsertionPoints(boolean inQuery, boolean inForm) throws Exception {
        JsonValue v = checked(call("osertsuitegate", "action", "nestedPoints", p("query", String.valueOf(inQuery), "form", String.valueOf(inForm))));
        if (!("query=" + inQuery + ",form=" + inForm).equals(str(v, "nested"))) throw new java.io.IOException("the engine did not take the setting");
    }

    /**
     * Have audits use the names of query parameters and of form parameters as insertion points, or stop, each on its own. The engine has no such kind,
     * so this is OSERT Suite's add-on's, which needs version {@link #NAMES_NEED_GATE}. It stays as set for every scan.
     */
    public void setNameInsertionPoints(boolean inQuery, boolean inForm) throws Exception {
        JsonValue v = checked(call("osertsuitegate", "action", "pointKinds", p("query", String.valueOf(inQuery), "form", String.valueOf(inForm))));
        if (!("query=" + inQuery + ",form=" + inForm).equals(str(v, "names"))) throw new java.io.IOException("the engine did not take the setting");
    }

    /**
     * The kinds of insertion point of a mask of OSERT Suite's {@code INJECT_*} bits, as the engine's own bits name them. The two
     * differ in the cookies and the URL path, which each has the other's bit for: the engine's cookies are 4 and its path is 16.
     * Everything else is the same.
     */
    static int engineKinds(int mask) {
        int engine = mask & (ScanConfig.INJECT_QUERY | ScanConfig.INJECT_BODY | ScanConfig.INJECT_HEADERS);
        if ((mask & ScanConfig.INJECT_COOKIE) != 0) engine |= ENGINE_COOKIE;
        if ((mask & ScanConfig.INJECT_PATH) != 0) engine |= ENGINE_PATH;
        return engine;
    }

    private static final int ENGINE_COOKIE = 4, ENGINE_PATH = 16;

    /**
     * Which request-body content types the active scan tests (JSON, XML, multipart
     * and so on), as a bitmask (see {@link ScanConfig}). A type only applies when a
     * request actually carries it.
     */
    public void setInjectableRpc(int mask) throws Exception {
        call("ascan", "action", "setOptionTargetParamsEnabledRPC", p("Integer", String.valueOf(mask)));
    }

    /** Throttle between active-scan requests in milliseconds (0 = fastest). */
    public void setActiveDelayMs(int ms) throws Exception {
        call("ascan", "action", "setOptionDelayInMs", p("Integer", String.valueOf(Math.max(0, ms))));
    }

    /** Active-scan time backstop in minutes (0 = no limit). */
    public void setActiveMaxScanDuration(int minutes) throws Exception {
        call("ascan", "action", "setOptionMaxScanDurationInMins", p("Integer", String.valueOf(Math.max(0, minutes))));
    }

    /** Whether the crawler fills and submits forms to reach more of the site. */
    public void setSpiderProcessForms(boolean on) throws Exception {
        call("spider", "action", "setOptionPostForm", p("Boolean", String.valueOf(on)));
        call("spider", "action", "setOptionProcessForm", p("Boolean", String.valueOf(on)));
    }

    // ------------------------------------------------- AJAX spider budget options

    /** How long the browser crawl waits after a click, and after a reload, for the page to settle, in milliseconds. */
    public void setAjaxWaits(int eventMs, int reloadMs) throws Exception {
        call("ajaxSpider", "action", "setOptionEventWait", p("Integer", String.valueOf(Math.max(0, eventMs))));
        call("ajaxSpider", "action", "setOptionReloadWait", p("Integer", String.valueOf(Math.max(0, reloadMs))));
    }

    /** Whether the browser crawl clicks each element once, and whether it fills inputs with random text. */
    public void setAjaxClicking(boolean elementsOnce, boolean randomInputs) throws Exception {
        call("ajaxSpider", "action", "setOptionClickElemsOnce", p("Boolean", String.valueOf(elementsOnce)));
        call("ajaxSpider", "action", "setOptionRandomInputs", p("Boolean", String.valueOf(randomInputs)));
    }

    /** AJAX crawl time budget in minutes (0 = no limit). */
    public void setAjaxMaxDuration(int minutes) throws Exception {
        call("ajaxSpider", "action", "setOptionMaxDuration", p("Integer", String.valueOf(Math.max(0, minutes))));
    }

    /** AJAX crawl click-depth from the seed (0 = unlimited). */
    public void setAjaxMaxCrawlDepth(int depth) throws Exception {
        call("ajaxSpider", "action", "setOptionMaxCrawlDepth", p("Integer", String.valueOf(Math.max(0, depth))));
    }

    /** How many distinct UI states the AJAX crawl explores (0 = unlimited). */
    public void setAjaxMaxCrawlStates(int states) throws Exception {
        call("ajaxSpider", "action", "setOptionMaxCrawlStates", p("Integer", String.valueOf(Math.max(0, states))));
    }

    // ----------------------------------------------------------- json helpers

    public static String str(JsonValue o, String k) {
        JsonValue v = (o == null) ? null : o.get(k);
        return v == null ? null : v.asString();
    }

    public static int intOf(JsonValue o, String k) {
        try { return Integer.parseInt(str(o, k)); } catch (Exception e) { return -1; }
    }

    static List<JsonValue> arr(JsonValue o, String k) {
        JsonValue v = (o == null) ? null : o.get(k);
        return (v == null || !v.isArray()) ? List.of() : v.asArray();
    }
}
