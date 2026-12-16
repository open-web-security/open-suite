package opensuite.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The REST API of Settings &gt; Suite &gt; REST API: other tools start scans,
 * follow their progress and read issues and traffic over HTTP.
 *
 * Paths are {@code /v0.1/...}, or {@code /<api key>/v0.1/...} when keys are
 * required. The service only ever listens on the address in the service URL,
 * which is the loopback address unless changed, and it has no access beyond
 * what the endpoints below give. A request from a web page (it carries an Origin),
 * one whose Host is a name other than an address or localhost, and a POST that is
 * not {@code application/json} are refused, see {@link #refusal}.
 *
 * <pre>
 * GET  /v0.1/                                   this list of endpoints
 * GET  /v0.1/knowledge_base/issue_definitions   every kind of issue reported so far
 * POST /v0.1/scan                               {"urls": ["http://..."], "audit": true}; 201 with the task id in Location.
 *                                               Optional: "scan_configurations": [{"name": "Deep", "type": "NamedConfiguration"}]
 *                                               and "application_logins": [{"username": "...", "password": "..."}]
 * GET  /v0.1/scan/{task id}                     the scan's status, counts and the issues found on its hosts
 *                                               ("failed" with a "message" when the scan could not start)
 * GET  /v0.1/issues                             every issue in the project
 * GET  /v0.1/history?limit=N                    the newest N requests of the history (100 unless given)
 * </pre>
 */
public final class RestApi {

    public static final String RUNNING = "rest.running", URL = "rest.url", NO_KEY = "rest.noKey", KEYS = "rest.keys";
    public static final String DEFAULT_URL = "http://127.0.0.1:1337";

    private final SuiteContext ctx;
    private volatile ServerSocket server;
    private volatile String boundTo = "";
    private volatile String problem = "";
    /** The most requests served at once; a client past that is turned away, so a flood cannot take every thread. */
    static final int MOST_AT_ONCE = 64;
    private final Semaphore serving = new Semaphore(MOST_AT_ONCE);

    /** The scans started here: task id to the URLs asked for and the first task number that belongs to it. */
    private record Started(List<String> urls, int afterTask, long at) {}
    private final Map<Integer, Started> scans = new ConcurrentHashMap<>();
    private final AtomicInteger nextScan = new AtomicInteger(1);

    public RestApi(SuiteContext ctx) {
        this.ctx = ctx;
        ctx.settings().addListener(key -> { if (key != null && (key.equals(RUNNING) || key.equals(URL))) sync(); });
    }

    /** Why the service is not running although asked to, or empty. */
    public String problem() { return problem; }
    public boolean running() { return server != null; }

    /** Start, stop or move the service so that it is as the settings say. */
    public synchronized void sync() {
        boolean want = ctx.settings().getBool(RUNNING, false);
        String url = ctx.settings().get(URL, DEFAULT_URL);
        if (server != null && (!want || !url.equals(boundTo))) {
            try { server.close(); } catch (IOException ignored) { }
            server = null;
        }
        problem = "";
        if (!want || server != null) return;
        try {
            URI u = URI.create(url.trim());
            int port = u.getPort() < 0 ? 1337 : u.getPort();
            ServerSocket s = new ServerSocket(port, 50, InetAddress.getByName(u.getHost() == null ? "127.0.0.1" : u.getHost()));
            server = s;
            boundTo = url;
            Thread t = new Thread(() -> accept(s), "rest-api");
            t.setDaemon(true);
            t.start();
            ctx.alert("rest api", "listening on " + url);
        } catch (Exception e) {
            problem = String.valueOf(e.getMessage());
            ctx.alert("rest api", "could not listen on " + url + ": " + e.getMessage());
        }
    }

    /** The port the service is listening on, or -1; a service URL with port 0 gets one from the system. */
    public int port() { ServerSocket s = server; return s == null ? -1 : s.getLocalPort(); }

    /** The number of requests being served just now. */
    int serving() { return MOST_AT_ONCE - serving.availablePermits(); }

    /** The answer to a client that comes when the service is full. */
    static String busyAnswer() {
        byte[] out = "{\"error\":\"The service is serving as many requests as it takes at once. Try again shortly.\"}".getBytes(StandardCharsets.UTF_8);
        return "HTTP/1.1 503 Service Unavailable\r\nRetry-After: 1\r\nContent-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + out.length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n" + new String(out, StandardCharsets.UTF_8);
    }

    /** How long the accept loop waits for what a client sent before it was turned away, so closing does not reset the answer away. */
    private static final int TURN_AWAY_DRAIN_MS = 20;

    /** Say that the service is full, in a few bytes that cannot wait on the client, and close. */
    private static void turnAway(Socket c) {
        try (c) {
            c.setSoTimeout(1_000);
            c.getOutputStream().write(busyAnswer().getBytes(StandardCharsets.UTF_8));
            c.shutdownOutput();
            c.setSoTimeout(TURN_AWAY_DRAIN_MS);
            c.getInputStream().read(new byte[8192]);
        } catch (IOException ignored) { }
    }

    private void accept(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                Socket c = s.accept();
                if (!serving.tryAcquire()) { turnAway(c); continue; }
                try {
                    Thread t = new Thread(() -> { try { serve(c); } finally { serving.release(); } }, "rest-api-request");
                    t.setDaemon(true);
                    t.start();
                } catch (Throwable noThread) {
                    // Without a thread the client is not served, and its place is given back.
                    serving.release();
                    try { c.close(); } catch (IOException ignored) { }
                    if (!(noThread instanceof Exception) && !(noThread instanceof OutOfMemoryError)) throw noThread;
                }
            } catch (IOException e) {
                return;
            } catch (Throwable fatal) {
                Debug.error("rest api stopped accepting", fatal);
                return;
            }
        }
    }

    /** The longest request head, and request body, taken in; a longer one is answered, not cut short. */
    static final int MAX_HEAD = 64 * 1024, MAX_BODY = 1024 * 1024;
    /** How long a client has to send the whole request, however slowly it sends it. */
    static final long READ_DEADLINE_MS = 20_000;
    /** The deadline in force: {@link #READ_DEADLINE_MS}, except where a test shortens it. */
    static volatile long readDeadlineMs = READ_DEADLINE_MS;

    private void serve(Socket c) {
        try (c) {
            long deadline = System.nanoTime() + readDeadlineMs * 1_000_000L;
            InputStream in = c.getInputStream();
            String[] answer = readAndAnswer(c, in, deadline);
            byte[] out = answer[1].getBytes(StandardCharsets.UTF_8);
            StringBuilder h = new StringBuilder("HTTP/1.1 ").append(answer[0]).append("\r\n")
                    .append("Content-Type: application/json; charset=utf-8\r\n")
                    .append("Content-Length: ").append(out.length).append("\r\n")
                    .append("X-Content-Type-Options: nosniff\r\n")
                    .append("Cache-Control: no-store\r\n")
                    .append("Connection: close\r\n");
            if (answer.length > 2) h.append("Location: ").append(answer[2]).append("\r\n");
            OutputStream os = c.getOutputStream();
            os.write(h.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));
            os.write(out);
            os.flush();
            drain(c, in);
        } catch (java.net.SocketException | java.net.SocketTimeoutException gone) {
            Debug.log("rest api client went away: " + gone.getMessage());
        } catch (Exception e) {
            Debug.error("rest api request failed", e);
        }
    }

    /**
     * Take in, for a moment, what the client is still sending, so that closing does not reset the
     * connection and take the answer with it: a refusal comes before the body is read, and a client
     * that was refused is often still writing.
     */
    private static void drain(Socket c, InputStream in) {
        try {
            c.shutdownOutput();
            c.setSoTimeout(DRAIN_MS);
            long until = System.nanoTime() + DRAIN_MS * 1_000_000L;
            byte[] sink = new byte[8192];
            for (int total = 0; total < MAX_DRAINED && System.nanoTime() < until; ) {
                int n = in.read(sink);
                if (n < 0) return;
                total += n;
            }
        } catch (IOException ignored) { }
    }

    private static final int DRAIN_MS = 1_000, MAX_DRAINED = 256 * 1024;

    private static final String[] TIMED_OUT = error("408 Request Timeout", "The whole request has to arrive within " + (READ_DEADLINE_MS / 1000) + " seconds.");

    /** Read one request within the deadline and answer it, or say why it cannot be. */
    private String[] readAndAnswer(Socket c, InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            if (!within(c, deadline)) return TIMED_OUT;
            int b;
            try { b = in.read(); } catch (java.net.SocketTimeoutException idle) { return TIMED_OUT; }
            if (b < 0) return error("400 Bad Request", "The request ended before its head did.");
            head.write(b);
            state = (b == '\r' && (state == 0 || state == 2)) || (b == '\n' && (state == 1 || state == 3)) ? state + 1 : (b == '\r' ? 1 : 0);
            if (head.size() > MAX_HEAD) return error("431 Request Header Fields Too Large", "The request head is longer than " + MAX_HEAD + " bytes.");
        }
        HttpMessage req = new HttpMessage(head.toByteArray());
        String[] refused = refusal(req, boundTo);
        if (refused != null) return refused;
        int length = bodyLength(req);
        byte[] body = new byte[length];
        for (int got = 0; got < length; ) {
            if (!within(c, deadline)) return TIMED_OUT;
            int n;
            try { n = in.read(body, got, length - got); } catch (java.net.SocketTimeoutException idle) { return TIMED_OUT; }
            if (n < 0) return error("400 Bad Request", "The request body is shorter than its Content-Length.");
            got += n;
        }
        return handle(req.method(), req.requestTarget(), new String(body, StandardCharsets.UTF_8));
    }

    /** Leave the client what is left of its time to send the next bytes; false when none is. */
    private static boolean within(Socket c, long deadline) throws IOException {
        long left = (deadline - System.nanoTime()) / 1_000_000L;
        if (left <= 0) return false;
        c.setSoTimeout((int) Math.min(left, Integer.MAX_VALUE));
        return true;
    }

    /** The body length a request announces; refusal has already ruled out any that is not a plain number. */
    private static int bodyLength(HttpMessage req) {
        String cl = req.header("Content-Length");
        return cl == null ? 0 : Integer.parseInt(cl.trim());
    }

    /**
     * Why a request is turned away before its path is looked at, or null. The service listens on the
     * loopback address, which a web page open in the user's own browser can reach too: a page may post
     * to it from any site, and a name that the page's server moves to 127.0.0.1 afterwards (DNS
     * rebinding) lets it read the answers. So a request must name an address or {@code localhost} as its
     * host (or the host the service was told to listen on), must come from no web page (which would send
     * an Origin or a Sec-Fetch-Site other than none), and a POST must be JSON, which a page can only send
     * after a check the service never passes. The framing is checked too: one Host, one plain
     * Content-Length no longer than {@link #MAX_BODY}, and no Transfer-Encoding, which is not taken.
     */
    static String[] refusal(HttpMessage req, String boundTo) {
        List<String> hosts = req.headers("Host");
        if (hosts.size() > 1) return error("400 Bad Request", "The request has more than one Host header.");
        String host = hosts.isEmpty() ? null : hostOfHeader(hosts.get(0));
        if (!hosts.isEmpty() && (host == null || host.isEmpty() || (!loopbackName(host) && !host.equalsIgnoreCase(hostOf(boundTo)))))
            return error("403 Forbidden", "The Host \"" + String.valueOf(hosts.get(0)).replaceAll("[^\\x20-\\x7e]", "?") + "\" is not allowed. Use 127.0.0.1, localhost or the host of the Service URL.");
        if (req.header("Origin") != null)
            return error("403 Forbidden", "A request made by a web page is refused. Call from a script, without an Origin or Sec-Fetch-Site header.");
        String site = req.header("Sec-Fetch-Site");
        if (site != null && !site.equalsIgnoreCase("none"))
            return error("403 Forbidden", "A request made by a web page is refused. Call from a script, without an Origin or Sec-Fetch-Site header.");
        if (req.header("Transfer-Encoding") != null)
            return error("501 Not Implemented", "Send the body with a Content-Length; Transfer-Encoding is not taken.");
        List<String> lengths = req.headers("Content-Length");
        if (lengths.size() > 1) return error("400 Bad Request", "The request has more than one Content-Length.");
        if (!lengths.isEmpty()) {
            String cl = lengths.get(0);
            if (!cl.matches("\\d{1,10}")) return error("400 Bad Request", "The Content-Length is not a number.");
            if (Long.parseLong(cl) > MAX_BODY) return error("413 Content Too Large", "The body is longer than " + MAX_BODY + " bytes.");
        }
        if ("POST".equalsIgnoreCase(req.method())) {
            String type = String.valueOf(req.header("Content-Type")).toLowerCase(Locale.ROOT);
            int semi = type.indexOf(';');
            if (!(semi < 0 ? type : type.substring(0, semi)).trim().equals("application/json"))
                return error("415 Unsupported Media Type", "Send the request as application/json, for example with -H \"Content-Type: application/json\".");
        }
        return null;
    }

    /** {@code host[:port]} or {@code [ipv6][:port]}, as a Host header may be written; the host, or null for anything else. */
    private static final Pattern HOST_HEADER = Pattern.compile("(\\[[0-9a-fA-F:.]+\\]|[A-Za-z0-9._-]+)(?::\\d{1,5})?");

    static String hostOfHeader(String value) {
        Matcher m = HOST_HEADER.matcher(value.trim());
        if (!m.matches()) return null;
        String h = m.group(1);
        return h.startsWith("[") ? h.substring(1, h.length() - 1) : h;
    }

    /** The host of a Host header or a URL, without port or brackets, or null. */
    private static String hostOf(String hostOrUrl) {
        if (hostOrUrl == null) return null;
        String h = hostOrUrl.trim();
        int scheme = h.indexOf("://");
        if (scheme >= 0) {
            h = h.substring(scheme + 3);
            int slash = h.indexOf('/');
            if (slash >= 0) h = h.substring(0, slash);
        }
        if (h.startsWith("[")) {
            int close = h.indexOf(']');
            return close < 0 ? h : h.substring(1, close);
        }
        int colon = h.lastIndexOf(':');
        return colon >= 0 && h.indexOf(':') == colon ? h.substring(0, colon) : h;
    }

    private static final Pattern IPV6 = Pattern.compile("(?=.*:)[0-9a-fA-F:.]+");
    private static final Pattern IPV4 = Pattern.compile("(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)");

    /** An address written out, or localhost: a name the page's own server cannot move to this machine. */
    private static boolean loopbackName(String host) {
        return host.equalsIgnoreCase("localhost") || host.equalsIgnoreCase("localhost.") || IPV4.matcher(host).matches() || IPV6.matcher(host).matches();
    }

    /** One request: the status line's code and text, the JSON body, and for a new scan its Location. */
    String[] handle(String method, String target, String body) {
        String path = target == null ? "/" : target;
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) { query = path.substring(q + 1); path = path.substring(0, q); }
        List<String> parts = new ArrayList<>();
        for (String p : path.split("/")) if (!p.isEmpty()) parts.add(p);

        boolean open = ctx.settings().getBool(NO_KEY, false);
        if (!parts.isEmpty() && !parts.get(0).equals("v0.1")) {
            if (!open && !validKey(parts.get(0))) return error("401 Unauthorized", "The API key is not valid.");
            parts.remove(0);
        } else if (!open) {
            return error("401 Unauthorized", "An API key is required: /<api key>/v0.1/...");
        }
        if (parts.isEmpty() || !parts.get(0).equals("v0.1")) return error("404 Not Found", "Unknown path. The API is under /v0.1/.");
        parts.remove(0);
        String what = String.join("/", parts);
        boolean get = "GET".equalsIgnoreCase(method), post = "POST".equalsIgnoreCase(method);

        if (what.isEmpty()) {
            if (!get) return error("405 Method Not Allowed", "Use GET.");
            return ok("{\"version\":\"0.1\",\"endpoints\":["
                    + "{\"method\":\"GET\",\"path\":\"/v0.1/knowledge_base/issue_definitions\"},"
                    + "{\"method\":\"POST\",\"path\":\"/v0.1/scan\"},"
                    + "{\"method\":\"GET\",\"path\":\"/v0.1/scan/{task_id}\"},"
                    + "{\"method\":\"GET\",\"path\":\"/v0.1/issues\"},"
                    + "{\"method\":\"GET\",\"path\":\"/v0.1/history\"}]}");
        }
        if (what.equals("knowledge_base/issue_definitions")) {
            if (!get) return error("405 Method Not Allowed", "Use GET.");
            Map<String, Issue> kinds = new LinkedHashMap<>();
            for (Issue i : ctx.issues()) kinds.putIfAbsent(i.title(), i);
            StringBuilder sb = new StringBuilder("[");
            for (Issue i : kinds.values()) {
                if (sb.length() > 1) sb.append(',');
                sb.append("{\"name\":").append(str(i.title())).append(",\"issue_type_id\":").append(i.moduleId())
                  .append(",\"description\":").append(str(i.background())).append(",\"remediation\":").append(str(i.remediation()))
                  .append(",\"references\":").append(str(i.references())).append('}');
            }
            return ok(sb.append(']').toString());
        }
        if (what.equals("issues")) {
            if (!get) return error("405 Method Not Allowed", "Use GET.");
            return ok(issues(ctx.issues()));
        }
        if (what.equals("history")) {
            if (!get) return error("405 Method Not Allowed", "Use GET.");
            int limit = 100;
            Matcher m = Pattern.compile("(?:^|&)limit=(\\d{1,6})").matcher(query);
            if (m.find()) limit = Integer.parseInt(m.group(1));
            List<LogEntry> all = ctx.store().all();
            StringBuilder sb = new StringBuilder("[");
            for (int i = Math.max(0, all.size() - limit); i < all.size(); i++) {
                LogEntry e = all.get(i);
                if (sb.length() > 1) sb.append(',');
                HttpMessage rq = e.request(), rp = e.response();
                sb.append("{\"tool\":").append(str(e.tool())).append(",\"url\":").append(str(e.service().url() + (rq == null ? "" : rq.requestTarget())))
                  .append(",\"method\":").append(str(rq == null ? "" : rq.method()))
                  .append(",\"status\":").append(rp == null ? 0 : rp.statusCode())
                  .append(",\"length\":").append(rp == null ? 0 : rp.length())
                  .append(",\"time\":").append(e.time() == null ? 0 : e.time().getTime()).append('}');
            }
            return ok(sb.append(']').toString());
        }
        if (what.equals("scan")) {
            if (!post) return error("405 Method Not Allowed", "Use POST.");
            if (!ctx.canScan()) return error("503 Service Unavailable", "The scanner is not ready yet.");
            List<String> urls = new ArrayList<>();
            Matcher list = Pattern.compile("\"urls\"\\s*:\\s*\\[(.*?)\\]", Pattern.DOTALL).matcher(body);
            if (list.find()) {
                Matcher one = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(list.group(1));
                while (one.find()) urls.add(one.group(1).replace("\\/", "/"));
            }
            if (urls.isEmpty()) return error("400 Bad Request", "Specify the URLs to scan: {\"urls\": [\"http://example.test/\"]}");
            for (String u : urls) {
                String l = u.toLowerCase(Locale.ROOT);
                if (!(l.startsWith("http://") || l.startsWith("https://"))) return error("400 Bad Request", "Not an http or https URL: " + u);
            }
            boolean audit = !Pattern.compile("\"audit\"\\s*:\\s*false").matcher(body).find();
            String configuration = field(section(body, "scan_configurations"), "name");
            String logins = section(body, "application_logins");
            String username = field(logins, "username"), password = field(logins, "password");
            // Said before anything starts: a scan under another configuration than the one asked for is not what was asked for.
            if (!configuration.isBlank() && !ctx.knowsScanConfiguration(configuration))
                return error("400 Bad Request", "There is no scan configuration called " + configuration + ".");
            int after = 0;
            for (ScanTask t : ctx.tasks()) after = Math.max(after, t.number);
            int id = nextScan.getAndIncrement();
            scans.put(id, new Started(urls, after, System.currentTimeMillis()));
            if (configuration.isEmpty() && username.isEmpty()) for (String u : urls) ctx.launchScan(u, audit);
            else for (String u : urls) ctx.launchScan(u, audit, configuration, username, password);
            return new String[] { "201 Created", "{\"task_id\":" + id + "}", String.valueOf(id) };
        }
        if (parts.size() == 2 && parts.get(0).equals("scan")) {
            if (!get) return error("405 Method Not Allowed", "Use GET.");
            Started st;
            try { st = scans.get(Integer.parseInt(parts.get(1))); } catch (NumberFormatException e) { st = null; }
            if (st == null) return error("404 Not Found", "No scan matches that task ID.");
            int requests = 0, total = 0, done = 0;
            boolean any = false, running = false, paused = false;
            String failure = "";
            for (ScanTask t : ctx.tasks()) {
                // A scan is one task: a crawl while it crawls, an audit once it goes on to audit.
                if (t.number <= st.afterTask() || t.type() == ScanTask.Type.LIVE_PASSIVE) continue;
                any = true;
                requests += t.requests(); total += t.itemsTotal(); done += t.itemsDone();
                running |= t.state() == ScanTask.State.RUNNING;
                paused |= t.state() == ScanTask.State.PAUSED;
                if (failure.isEmpty()) failure = t.failure();
            }
            // A scan that could not start has found nothing because it looked at nothing: that is not success.
            String status = !any ? "initializing" : running ? "running" : paused ? "paused"
                    : failure.isEmpty() ? "succeeded" : "failed";
            List<Issue> found = new ArrayList<>();
            for (Issue i : ctx.issues()) {
                if (i.time() < st.at()) continue;
                for (String u : st.urls()) {
                    try { if (URI.create(u).getHost().equalsIgnoreCase(i.host())) { found.add(i); break; } } catch (Exception ignored) { }
                }
            }
            return ok("{\"task_id\":" + parts.get(1) + ",\"scan_status\":" + str(status)
                    + ",\"scan_metrics\":{\"audit_requests_made\":" + requests + ",\"audit_queue_items_completed\":" + done
                    + ",\"audit_queue_items_waiting\":" + Math.max(0, total - done) + ",\"issue_events\":" + found.size() + "}"
                    + ",\"issue_events\":" + issues(found)
                    + ("failed".equals(status) ? ",\"message\":" + str(failure) : "") + "}");
        }
        return error("404 Not Found", "Unknown path. GET /v0.1/ lists the endpoints.");
    }

    /**
     * Where the value of the key called {@code name} starts in {@code json}
     * when that value opens with {@code open}, looking from {@code from}; or
     * -1. The text is walked a character at a time and never handed to a
     * pattern: a request body is a client's to write and may be a megabyte.
     */
    private static int valueAfter(String json, String name, char open, int from) {
        String key = "\"" + name + "\"";
        for (int at = json.indexOf(key, from); at >= 0; at = json.indexOf(key, at + 1)) {
            int i = at + key.length();
            while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
            if (i >= json.length() || json.charAt(i) != ':') continue;
            i++;
            while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
            if (i < json.length() && json.charAt(i) == open) return i + 1;
        }
        return -1;
    }

    /**
     * The text of the array called {@code name} in a request body, or empty. The array ends at the bracket that
     * closes it: one inside a quoted value, a password say, or closing an array within, is passed over.
     */
    static String section(String body, String name) {
        if (body == null) return "";
        for (int from = 0; ; ) {
            int start = valueAfter(body, name, '[', from);
            if (start < 0) return "";
            int depth = 1;
            boolean quoted = false;
            for (int i = start; i < body.length(); i++) {
                char c = body.charAt(i);
                if (quoted) {
                    if (c == '\\') i++;
                    else if (c == '"') quoted = false;
                } else if (c == '"') quoted = true;
                else if (c == '[') depth++;
                else if (c == ']' && --depth == 0) return body.substring(start, i);
            }
            from = start;
        }
    }

    /** The first string value called {@code name} in {@code json}, unescaped, or empty. */
    static String field(String json, String name) {
        if (json == null) return "";
        String v = null;
        for (int from = 0; v == null; ) {
            int start = valueAfter(json, name, '"', from);
            if (start < 0) return "";
            int end = start;
            while (end < json.length() && json.charAt(end) != '"') end += json.charAt(end) == '\\' ? 2 : 1;
            if (end < json.length()) v = json.substring(start, end);
            else from = start;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c != '\\' || i + 1 >= v.length()) { sb.append(c); continue; }
            char n = v.charAt(++i);
            switch (n) {
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case 'r' -> sb.append('\r');
                case 'u' -> {
                    if (i + 4 < v.length()) {
                        try { sb.append((char) Integer.parseInt(v.substring(i + 1, i + 5), 16)); i += 4; }
                        catch (NumberFormatException e) { sb.append('u'); }
                    } else sb.append('u');
                }
                default -> sb.append(n);
            }
        }
        return sb.toString();
    }

    private static String issues(List<Issue> list) {
        StringBuilder sb = new StringBuilder("[");
        for (Issue i : list) {
            if (sb.length() > 1) sb.append(',');
            sb.append("{\"name\":").append(str(i.title())).append(",\"severity\":").append(str(i.severity().label().toLowerCase(Locale.ROOT)))
              .append(",\"confidence\":").append(str(i.confidence().label().toLowerCase(Locale.ROOT)))
              .append(",\"origin\":").append(str(i.service() == null ? "" : i.service().url())).append(",\"path\":").append(str(i.path()))
              .append(",\"parameter\":").append(str(i.param())).append(",\"description\":").append(str(i.detail()))
              .append(",\"evidence\":").append(str(i.evidence())).append('}');
        }
        return sb.append(']').toString();
    }

    private static String[] ok(String json) { return new String[] { "200 OK", json }; }
    private static String[] error(String status, String message) { return new String[] { status, "{\"error\":" + str(message) + "}" }; }

    static String str(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> { if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch)); else sb.append(ch); }
            }
        }
        return sb.append('"').toString();
    }

    // ---- keys ----

    /** A new API key: 32 random characters. Only its hash is kept. */
    public static String newKey() {
        byte[] raw = new byte[24];
        new java.security.SecureRandom().nextBytes(raw);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    public static String hash(String key) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Rows of the key table are: enabled, name, created, hash of the key. */
    private boolean validKey(String key) {
        byte[] want = hash(key).getBytes(StandardCharsets.UTF_8);
        boolean valid = false;
        for (String line : ctx.settings().get(KEYS, "").split("\n")) {
            String[] cells = line.split("\t", -1);
            if (cells.length < 4 || "false".equals(cells[0])) continue;
            // Compared in constant time, and every row is compared, so timing tells nothing about a key.
            valid |= MessageDigest.isEqual(want, cells[3].getBytes(StandardCharsets.UTF_8));
        }
        return valid;
    }
}
