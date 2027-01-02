package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.Debug;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;

/**
 * The scan engine's way out. The engine is told to send everything it sends (crawls, audits, logins, the browser crawl) through
 * this relay as its upstream proxy, and the relay sends each request on with OSERT Suite's own connection code. So every network
 * setting the user made holds for the engine's traffic as for the rest: DNS overrides, upstream proxy servers, the SOCKS proxy,
 * the TLS settings and platform authentication.
 *
 * <p>A request goes on as the engine wrote it and its response comes back as the server sent it. Nothing else OSERT Suite does to
 * traffic is done here: no session rules, no extensions' handlers, none of the proxy's own rules, and nothing is kept. A
 * connection to a server is kept for the next request to it, as the engine keeps its own.
 *
 * <p>It listens on this machine only and answers the engine alone: every request must give the password the engine was told,
 * so no other program on the machine can send through the user's settings and certificates.
 */
public final class EngineRelay {

    /** The realm the engine is told to give its password for. */
    public static final String REALM = "OSERT Suite engine";
    private static final int IDLE_MS = 120_000;

    private static volatile EngineRelay shared;

    /** How long a request the relay sends on may take, in seconds, as the engine was told; 0 is for ever, below 0 OSERT Suite's own timeouts. */
    private static volatile int timeoutSecs = -1;

    /** The engine's timeout, which the relay keeps to as well: a scan's own request timeout holds on its way through OSERT Suite. */
    public static void timeoutSecs(int seconds) { timeoutSecs = seconds; }

    /** The server the engine's out-of-band client was given, or null: the Collaborator's, which the tester chose. */
    private static volatile HttpService outOfBand;
    private static final java.util.concurrent.atomic.AtomicLong outOfBandAnswers = new java.util.concurrent.atomic.AtomicLong();
    private static volatile String outOfBandFault = "";

    /**
     * The server the engine's out-of-band client registers with and asks what has called. What the engine sends there is
     * OSERT Suite's own housekeeping, as the Collaborator's polling is, and not a request to what is being tested: it goes
     * out whatever "Drop all out-of-scope requests" says, or a scan of a scope would hear of no call back. Only the
     * client's own three addresses on that server are let by; anything else the engine sends there is judged as ever.
     */
    public static void outOfBandServer(HttpService svc) {
        if (!java.util.Objects.equals(outOfBand, svc)) { outOfBandFault = ""; forgetSilence(); }
        outOfBand = svc;
    }

    /** Another server: a silence of the one before is not this one's. */
    private static synchronized void forgetSilence() { downSince = 0; lastUnanswered = 0; }

    /** How many of the engine's requests to its out-of-band server have been answered well, since OSERT Suite started. */
    public static long outOfBandAnswers() { return outOfBandAnswers.get(); }

    /** Why the engine's last request to its out-of-band server came to nothing, or empty when it was answered well. */
    public static String outOfBandFault() { return outOfBandFault; }

    /**
     * A time the engine's out-of-band server did not answer: from its first unanswered request to the request it answered
     * again, and when the last unanswered one was, which tells which scan it belongs to.
     */
    public record Outage(long from, long to, long lastUnanswered) {
        public Outage(long from, long to) { this(from, to, to); }
    }

    private static final java.util.List<Outage> outages = new java.util.ArrayList<>();
    private static long downSince, lastUnanswered;

    /** Note how the engine's request to its out-of-band server went, at {@code now}: when it stopped answering, and when it was back. */
    public static synchronized void outOfBandAnswered(boolean answered, long now) {
        if (!answered) { if (downSince == 0) downSince = now; lastUnanswered = now; return; }
        if (downSince != 0) {
            outages.add(new Outage(downSince, now, lastUnanswered));
            if (outages.size() > 100) outages.remove(0);
            downSince = 0;
        }
    }

    /**
     * The times the out-of-band server stopped answering and came back, with a request unanswered at {@code since} or later;
     * one still going is not among them.
     */
    public static synchronized java.util.List<Outage> outOfBandOutages(long since) {
        java.util.List<Outage> out = new java.util.ArrayList<>();
        for (Outage o : outages) if (o.lastUnanswered() >= since) out.add(o);
        return out;
    }

    private static volatile Runnable whenForgotten;
    private static long forgottenAt;
    /** How long after the engine was last told to register again it is told once more: its own asking goes on meanwhile. */
    static volatile long forgottenEveryMs = 20_000;

    /**
     * What to do when the out-of-band server answers that it no longer holds the engine's registration, as after a restart:
     * the engine goes on asking and is refused each time, and hears of no call back until it registers again.
     */
    public static void whenOutOfBandForgotten(Runnable then) { whenForgotten = then; }

    private static void forgotten(long now) {
        Runnable then = whenForgotten;
        synchronized (EngineRelay.class) {
            if (then == null || forgottenAt != 0 && now - forgottenAt < forgottenEveryMs) return;
            forgottenAt = now;
        }
        Thread t = new Thread(then, "out-of-band-register");   // not on the engine's connection: registering goes through here too
        t.setDaemon(true);
        t.start();
    }

    static boolean toOutOfBand(HttpService svc, HttpMessage request) {
        HttpService o = outOfBand;
        if (o == null || svc == null || o.port() != svc.port() || o.secure() != svc.secure() || !o.host().equalsIgnoreCase(svc.host())) return false;
        String path = request.path();
        if (path == null) return false;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        return path.equals("/register") || path.equals("/poll") || path.equals("/deregister");
    }

    private final ServerSocket server;
    private final CertificateAuthority ca;
    private final String user = "engine";
    private final String password;
    private final byte[] expected;

    /** The relay for this run of OSERT Suite, started the first time it is asked for. */
    public static synchronized EngineRelay shared() throws Exception {
        if (shared == null) shared = new EngineRelay(Path.of(System.getProperty("user.home"), ".osertsuite", "engine-relay"));
        return shared;
    }

    /** A relay presenting, to the engine, certificates its own authority in {@code caDir} signs. */
    EngineRelay(Path caDir) throws Exception {
        ca = new CertificateAuthority(caDir);
        byte[] secret = new byte[24];
        new SecureRandom().nextBytes(secret);
        password = HexFormat.of().formatHex(secret);
        expected = ("Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.ISO_8859_1)))
                .getBytes(StandardCharsets.ISO_8859_1);
        server = new ServerSocket(0, 200, InetAddress.getLoopbackAddress());
        Thread t = new Thread(this::accept, "engine-relay");
        t.setDaemon(true);
        t.start();
    }

    public String host() { return server.getInetAddress().getHostAddress(); }
    public int port() { return server.getLocalPort(); }
    public String user() { return user; }
    public String password() { return password; }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                Thread.startVirtualThread(() -> serve(s));
            } catch (IOException e) {
                if (server.isClosed()) return;
            }
        }
    }

    private void serve(Socket client) {
        try (client) {
            client.setSoTimeout(IDLE_MS);
            // As every socket the suite accepts: an answer is sent when written, not held for the engine's acknowledgement.
            HttpClient.tune(client);
            relay(client, new BufferedInputStream(client.getInputStream()), client.getOutputStream(), null);
        } catch (Exception e) {
            Debug.log("engine relay: " + e);
        }
    }

    /**
     * The requests on one connection from the engine, each sent on and answered, until the connection ends. {@code tunnel} is the
     * server a CONNECT named, for the requests inside it; null for the requests to the relay itself.
     */
    private void relay(Socket client, InputStream in, OutputStream out, HttpService tunnel) throws Exception {
        // A connection that has given the password once is the engine's: the requests after it on the same connection are not asked again.
        boolean known = tunnel != null;
        while (true) {
            byte[] head = ProxyServer.readHead(in);
            if (head.length == 0) return;
            HttpMessage request = new HttpMessage(head);
            if (request.startLine().isBlank()) return;
            if (!known && allowed(request)) known = true;
            if (!known) {
                // Asked again with the password, on the same connection; a body sent along is read past first.
                if (!"CONNECT".equalsIgnoreCase(request.method())) ProxyServer.readBody(in, request);
                out.write(Bytes.bytes("HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"" + REALM
                        + "\"\r\nContent-Length: 0\r\n\r\n"));
                out.flush();
                continue;
            }
            if (tunnel == null && "CONNECT".equalsIgnoreCase(request.method())) {
                connect(client, in, out, request);
                return;
            }
            if ("100-continue".equalsIgnoreCase(String.valueOf(request.header("Expect")).trim())) {
                out.write(Bytes.bytes("HTTP/1.1 100 Continue\r\n\r\n"));
                out.flush();
            }
            byte[] body = ProxyServer.readBody(in, request);
            if (body.length > 0) request = new HttpMessage(Bytes.concat(head, body));
            HttpService svc = tunnel;
            if (svc == null) {
                // To a proxy a request names its server in full; to the server it names the path alone.
                String target = request.requestTarget();
                svc = server(target);
                if (svc == null) return;
                request.setRequestTarget(path(target));
            }
            request.removeHeader("Proxy-Authorization");
            request.removeHeader("Proxy-Connection");
            if ("websocket".equalsIgnoreCase(String.valueOf(request.header("Upgrade")).trim())) {
                upgrade(client, in, out, svc, request);
                return;
            }
            if (!send(svc, request, out)) return;
        }
    }

    /** CONNECT: the engine speaks TLS to the relay, which takes the requests out of it and sends each on as a request to that server. */
    private void connect(Socket client, InputStream in, OutputStream out, HttpMessage connect) throws Exception {
        HttpService svc = server("https://" + connect.requestTarget().trim());
        if (svc == null) return;
        out.write(Bytes.bytes("HTTP/1.1 200 Connection established\r\n\r\n"));
        out.flush();
        // A client waits for the answer before it starts TLS, so nothing of the handshake has been read ahead.
        if (in.available() > 0) return;
        SSLSocket tls = (SSLSocket) ca.contextFor(svc.host()).getSocketFactory().createSocket(client, svc.host(), svc.port(), true);
        tls.setUseClientMode(false);
        tls.setSoTimeout(IDLE_MS);
        tls.startHandshake();
        relay(tls, new BufferedInputStream(tls.getInputStream()), tls.getOutputStream(), svc);
    }

    /** One request sent on with OSERT Suite's connection code; false when the connection to the engine is to end. */
    private boolean send(HttpService svc, HttpMessage request, OutputStream out) throws IOException {
        HttpClient.Options opt = new HttpClient.Options();
        opt.followRedirects = false;
        opt.unpackGzip = false;
        opt.keepAlive = true;
        opt.handlers = false;
        opt.keepChunks = true;
        opt.sessionTool = "scanner";
        int secs = timeoutSecs;
        if (secs >= 0) opt.connectTimeoutMs = opt.readTimeoutMs = secs == 0 ? Integer.MAX_VALUE : (int) Math.min(Integer.MAX_VALUE, secs * 1000L);
        boolean ours = toOutOfBand(svc, request);
        opt.ungated = ours;
        HttpClient.Result r = new HttpClient().send(svc, request, opt);
        if (ours) {
            int status = r.ok() ? r.response.statusCode() : 0;
            if (status >= 200 && status < 300) { outOfBandAnswers.incrementAndGet(); outOfBandFault = ""; }
            else outOfBandFault = r.ok() ? "it answered " + status : String.valueOf(r.error);
            outOfBandAnswered(status >= 200 && status < 300, System.currentTimeMillis());
            if (r.ok() && status >= 400 && r.response.bodyText().contains(osertsuite.oast.Interactsh.FORGOTTEN)) forgotten(System.currentTimeMillis());
        }
        // A server that cannot be reached: the engine sees the connection end, as it would have trying the server itself.
        if (!r.ok()) return false;
        HttpMessage response = r.response;
        // A body cut at the limit is shorter than its head says: the engine is told so by the connection ending, not left to wait for the rest.
        boolean keep = !r.cut && keep(request, response);
        if (!keep) {
            response = response.copy();
            response.setHeader("Connection", "close");
        }
        out.write(response.raw());
        out.flush();
        return keep;
    }

    /** A WebSocket: the handshake goes to the server over a connection made as any other, and then the two ends are joined. */
    private void upgrade(Socket client, InputStream in, OutputStream out, HttpService svc, HttpMessage request) throws Exception {
        if (HttpClient.refusedReason(svc, request) != null) {
            out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            out.flush();
            return;
        }
        try (Socket up = HttpClient.openSocket(svc, HttpClient.defaultConnectTimeoutMs, 0)) {
            up.getOutputStream().write(request.raw());
            up.getOutputStream().flush();
            client.setSoTimeout(0);
            Thread back = Thread.startVirtualThread(() -> pump(up, out));
            pump(in, up.getOutputStream());
            try { up.close(); } catch (IOException ignored) { }
            back.join(2000);
        }
    }

    private static void pump(Socket from, OutputStream to) {
        try { pump(from.getInputStream(), to); } catch (IOException ignored) { }
    }

    private static void pump(InputStream from, OutputStream to) {
        byte[] buf = new byte[16384];
        try {
            int n;
            while ((n = from.read(buf)) >= 0) { to.write(buf, 0, n); to.flush(); }
        } catch (IOException ignored) {
            // Either side closing ends it.
        }
    }

    /**
     * A request's header block as the engine recorded it, without the line that gives this relay's password: the engine adds it
     * for the relay alone, and it must not travel on with a copy of the request (to Repeater, an export, an outside fetch). Any
     * other Proxy-Authorization, one the tester set, is left as it is.
     */
    public static String withoutOwnCredential(String headers) {
        EngineRelay r = shared;
        if (headers == null || r == null) return headers;
        String own = new String(r.expected, StandardCharsets.ISO_8859_1);
        StringBuilder out = new StringBuilder(headers.length());
        for (String line : headers.split("(?<=\n)")) {
            String bare = line.strip();
            int colon = bare.indexOf(':');
            if (colon > 0 && bare.substring(0, colon).trim().equalsIgnoreCase("Proxy-Authorization")
                    && bare.substring(colon + 1).trim().equals(own)) continue;
            out.append(line);
        }
        return out.toString();
    }

    /** Whether the request gives the relay's password, compared in constant time. */
    private boolean allowed(HttpMessage request) {
        String given = request.header("Proxy-Authorization");
        return given != null && MessageDigest.isEqual(given.trim().getBytes(StandardCharsets.ISO_8859_1), expected);
    }

    /** The server an address names, read from its scheme and authority alone, so a path no parser would take does not matter. */
    static HttpService server(String target) {
        int scheme = target.indexOf("://");
        if (scheme < 0) return null;
        int end = target.length();
        for (int i = scheme + 3; i < target.length(); i++) {
            char c = target.charAt(i);
            if (c == '/' || c == '?' || c == '#') { end = i; break; }
        }
        return HttpService.parse(target.substring(0, end));
    }

    /** What follows the authority in an address, or "/" when nothing does. */
    static String path(String target) {
        int scheme = target.indexOf("://");
        if (scheme < 0) return target;
        for (int i = scheme + 3; i < target.length(); i++) {
            char c = target.charAt(i);
            if (c == '/') return target.substring(i);
            if (c == '?') return "/" + target.substring(i);
            if (c == '#') return "/";
        }
        return "/";
    }

    /** Whether the connection to the engine may carry another request after this response. */
    static boolean keep(HttpMessage request, HttpMessage response) {
        if (has(request.header("Connection"), "close") || has(response.header("Connection"), "close")) return false;
        String version = response.startLine();
        if (version.startsWith("HTTP/1.0") && !has(response.header("Connection"), "keep-alive")) return false;
        int status = response.statusCode();
        if (request.method().equalsIgnoreCase("HEAD") || status / 100 == 1 || status == 204 || status == 304) return true;
        // A body that ends only when the server closes cannot be told apart from the next response on a kept connection.
        return response.header("Content-Length") != null || has(response.header("Transfer-Encoding"), "chunked");
    }

    private static boolean has(String value, String token) {
        if (value == null) return false;
        for (String t : value.split(",")) if (t.trim().toLowerCase(Locale.ROOT).equals(token)) return true;
        return false;
    }
}
