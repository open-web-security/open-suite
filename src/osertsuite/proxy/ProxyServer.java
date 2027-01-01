package osertsuite.proxy;

import osertsuite.core.*;
import osertsuite.proxy.h2.H2Session;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.*;
import java.net.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/**
 * The interception proxy.
 *
 * One accept loop per listener, one thread per connection. That is what the
 * original did and it stays comprehensible. The connection threads are virtual:
 * each blocks on its sockets for as long as the client keeps the connection
 * (keep-alive, a CONNECT tunnel, a WebSocket), and a virtual thread costs a few
 * kilobytes of heap there rather than a platform thread's stack. A permit per
 * connection bounds them, so a flood of connections cannot exhaust memory; past
 * the bound, new connections wait in the listen backlog until one ends.
 */
public class ProxyServer {

    public interface Observer {
        void exchangeLogged(LogEntry entry);
        void statusChanged(String text);
    }

    private final SuiteContext ctx;
    private final CertificateAuthority ca;
    private final InterceptQueue intercept = new InterceptQueue();
    /** The most connections handled at once; each holds one or two virtual threads. */
    static volatile int maxConnections = 4096;
    private final Semaphore connections = new Semaphore(maxConnections);
    /**
     * The connections that are waiting for the browser to say something: the start of a request, the rest of its head, or the
     * TLS hello after a CONNECT. One that is being served (a request read, a tunnel relaying, a WebSocket) is not in it.
     */
    private final Set<Connection> waiting = ConcurrentHashMap.newKeySet();
    private static final ThreadFactory CONNECTION_THREADS = Thread.ofVirtual().name("proxy-conn-", 0).factory();

    private final List<ProxyListener> listeners = new ArrayList<>();
    private final Map<Integer, ServerSocket> sockets = new ConcurrentHashMap<>();

    // Settings surfaced in the options tab.
    public volatile boolean interceptRequests = true;
    public volatile boolean interceptResponses = false;
    public volatile boolean interceptingEnabled = false;
    /** Whether a speed-up is on: it is, unless its system property says false (the way to switch it off should it ever misbehave, and the way the benchmark compares). */
    private static boolean enabled(String property) { return !"false".equalsIgnoreCase(System.getProperty(property)); }

    /** Whether a request offers a login the server ties to the connection it came over: NTLM or Negotiate, to the server or to a proxy. */
    static boolean connectionBound(HttpMessage request) {
        for (String name : new String[]{"Authorization", "Proxy-Authorization"}) {
            for (String v : request.headers(name)) {
                String scheme = v.trim().split("\\s+", 2)[0];
                if (scheme.equalsIgnoreCase("NTLM") || scheme.equalsIgnoreCase("Negotiate")) return true;
            }
        }
        return false;
    }

    /** Tidy a request's trailing new lines when it is forwarded after editing. */
    public volatile boolean fixRequestNewlines = false;
    public volatile boolean updateContentLengthRequests = true;
    public volatile boolean updateContentLengthResponses = true;
    public volatile boolean unpackGzip = true;
    public volatile boolean http10 = false;
    public volatile boolean logOutOfScope = true;
    public volatile boolean stripProxyHeaders = true;
    // Settings > Tools > Proxy > Miscellaneous, each by its name there.
    public volatile boolean http10Responses = false;
    public volatile boolean closeResponses = false;
    public volatile boolean closeRequests = false;
    public volatile boolean removeUnsupportedEncodings = true;
    public volatile boolean stripWsExtensions = true;
    public volatile boolean unpackRequests = false;
    public volatile boolean disableWebInterface = false;
    public volatile boolean suppressErrors = false;
    public volatile boolean dontLog = false;
    // Response modification rules beyond the first six.
    public volatile boolean highlightUnhidden = false;
    public volatile boolean httpsLinksToHttp = false;
    public volatile boolean removeSecureFlag = false;

    /** The encodings the suite can unpack; anything else is taken out of Accept-Encoding so bodies stay readable. */
    static String supportedEncodings(String acceptEncoding) {
        if (acceptEncoding == null) return null;
        StringBuilder sb = new StringBuilder();
        for (String part : acceptEncoding.split(",")) {
            String name = part.trim().split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
            if (name.equals("gzip") || name.equals("deflate") || name.equals("identity") || name.equals("x-gzip")) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(part.trim());
            }
        }
        return sb.toString();
    }

    public final List<ProxyRule> requestRules = new ArrayList<>();
    public final List<ProxyRule> responseRules = new ArrayList<>();
    public final List<MatchReplaceRule> matchReplace = new ArrayList<>(MatchReplaceRule.defaults());
    public final List<MatchReplaceRule> wsMatchReplace = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Apply the HTTP / WebSocket rules only to traffic that is in the target scope. */
    public volatile boolean matchReplaceInScopeOnly, wsMatchReplaceInScopeOnly;

    /** Whether the rules of one kind apply to a message for this service and path. */
    private boolean rulesApply(boolean inScopeOnly, HttpService svc, HttpMessage request) {
        if (!inScopeOnly) return true;
        try { return ctx.scope().isInScope(svc, request.path()); } catch (RuntimeException e) { return true; }
    }

    // Response modification toggles.
    public volatile boolean unhideHiddenFields = false;
    public volatile boolean enableDisabledFields = false;
    public volatile boolean removeLengthLimits = false;
    public volatile boolean removeJsValidation = false;
    public volatile boolean removeAllJavaScript = false;
    public volatile boolean removeObjectTags = false;
    // Strip the response headers that stop an injected payload running in the
    // browser (CSP, X-Frame-Options, and friends), so a proof of concept
    // actually fires. The scanner still audits the server's original response,
    // so this never produces a false "header missing" finding.
    public volatile boolean stripSecurityHeaders = false;

    private Observer observer;

    // Responses staged for "show in browser". A captured response is parked
    // under a random token; opening the sentinel http://osertsuite/show/<token>
    // through the proxy redirects the browser to the genuine URL and arms a
    // one-shot so the very next hit on that URL is answered with the stored
    // bytes instead of the live server. The address bar then shows the real
    // URL while the page is exactly what was captured, and sub-resources load
    // live, which is how the response is meant to be viewed.
    private static final class Staged {
        final String url;        // the genuine absolute URL, or null to serve inline
        final byte[] bytes;      // the full captured response (status line, headers, body)
        Staged(String url, byte[] bytes) { this.url = url; this.bytes = bytes; }
    }
    // Bounded so a long session of "open in browser" clicks cannot pin an
    // unbounded amount of captured response bytes in memory; the oldest staged
    // response falls off once the cap is reached.
    private static final int MAX_STAGED = 16;
    private final Map<String, Staged> showByToken = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, false) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Staged> e) {
                    return size() > MAX_STAGED;
                }
            });
    private final Map<String, byte[]> pendingShowByUrl = new ConcurrentHashMap<>();

    /**
     * Park a captured response for viewing in a proxied browser and return the
     * sentinel URL to open. When {@code realUrl} is non-null the sentinel
     * redirects to it and the stored response is served for that one hit, so
     * the browser shows the genuine address; when null the bytes are served at
     * the sentinel itself.
     */
    public String stageShow(String realUrl, byte[] responseBytes) {
        String token = UUID.randomUUID().toString().replace("-", "");
        showByToken.put(token, new Staged(realUrl, responseBytes));
        return "http://osertsuite/show/" + token;
    }

    /** The suite's settings, for what is launched on the proxy's behalf. */
    public osertsuite.core.Settings settings() { return ctx.settings(); }

    public ProxyServer(SuiteContext ctx, Path caDir) throws Exception {
        this.ctx = ctx;
        this.ca = new CertificateAuthority(caDir);
        if (ca.setAside() != null) {
            ctx.alert("proxy", "The CA store could not be read, so a new CA certificate was generated. Install the new"
                    + " certificate in any browser or tool that trusted the old one. The unreadable store was kept as "
                    + ca.setAside());
        }
        requestRules.add(new ProxyRule(true, "or", "file extension", "does not match",
                "(^gif$|^jpg$|^png$|^css$|^js$|^ico$|^svg$|^eot$|^woff$|^woff2$|^ttf$)"));
        requestRules.add(new ProxyRule(false, "or", "request", "contains parameters", ""));
        requestRules.add(new ProxyRule(false, "or", "HTTP method", "does not match", "(get|post)"));
        requestRules.add(new ProxyRule(false, "and", "URL", "is in target scope", ""));
        responseRules.add(new ProxyRule(true, "or", "content type", "matches", "text"));
        responseRules.add(new ProxyRule(false, "or", "request", "was modified", ""));
        responseRules.add(new ProxyRule(false, "or", "request", "was intercepted", ""));
        responseRules.add(new ProxyRule(false, "and", "response code", "does not match", "^304$"));
        responseRules.add(new ProxyRule(false, "and", "URL", "is in target scope", ""));
        listeners.add(new ProxyListener(defaultPort()));
    }

    /**
     * The port of the listener created at startup: {@link ProxyListener#DEFAULT_PORT}
     * unless the {@code osertsuite.port} system property names a valid port.
     */
    public static int defaultPort() {
        try {
            int p = Integer.parseInt(System.getProperty("osertsuite.port", "").trim());
            if (p >= 1 && p <= 65535) return p;
        } catch (Exception ignored) {}
        return ProxyListener.DEFAULT_PORT;
    }

    public CertificateAuthority ca()       { return ca; }
    public InterceptQueue interceptQueue() { return intercept; }
    public List<ProxyListener> listeners() { return listeners; }
    public void setObserver(Observer o)    { this.observer = o; }

    private void status(String s) { if (observer != null) observer.statusChanged(s); }

    // ---------------- lifecycle ----------------

    /**
     * Starts every listener that is switched on, as the suite opens. A
     * listener whose port something else already holds moves to the next
     * free port by itself and says so, so the proxy is working from the
     * start instead of waiting for the user to pick another port.
     */
    public void startAll() {
        for (ProxyListener l : listeners) {
            if (!l.running) continue;
            if (!sockets.containsKey(l.port) && !free(l, l.port)) {
                int wanted = l.port;
                int next = nextFree(l);
                if (next > 0) {
                    l.port = next;
                    ctx.alert("proxy", "port " + wanted + " is in use by another service, so the proxy listener moved to port " + next);
                }
            }
            start(l);
        }
    }

    /** The first port above the listener's own that nothing holds, or -1 when the next fifty are all taken. */
    private int nextFree(ProxyListener l) {
        for (int p = l.port + 1; p <= Math.min(65535, l.port + 50); p++) {
            boolean ours = false;
            for (ProxyListener o : listeners) if (o != l && o.port == p) ours = true;
            if (!ours && !sockets.containsKey(p) && free(l, p)) return p;
        }
        return -1;
    }

    /** Whether the listener's address can be taken on this port right now. */
    private static boolean free(ProxyListener l, int port) {
        try (ServerSocket probe = l.bind == ProxyListener.Bind.ALL
                ? new ServerSocket(port, 1)
                : new ServerSocket(port, 1, InetAddress.getByName(l.bindHost()))) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Starts the listener; false when its port or address could not be taken. */
    public synchronized boolean start(ProxyListener cfg) {
        if (sockets.containsKey(cfg.port)) return true;
        boolean ok = true;
        try {
            // ALL binds every interface, which is what a null bind address
            // means to ServerSocket; the other two name one address.
            ServerSocket ss = cfg.bind == ProxyListener.Bind.ALL
                    ? new ServerSocket(cfg.port, 100)
                    : new ServerSocket(cfg.port, 100, InetAddress.getByName(cfg.bindHost()));
            ss.setReuseAddress(true);
            sockets.put(cfg.port, ss);
            cfg.running = true;
            Thread t = new Thread(() -> acceptLoop(cfg, ss), "proxy-accept-" + cfg.port);
            t.setDaemon(true);
            t.start();
            ctx.alert("proxy", "proxy service started on port " + cfg.port);
        } catch (IOException e) {
            cfg.running = false;
            ok = false;
            ctx.alert("proxy", "failed to start proxy service on port " + cfg.port
                    + ". Check whether another service is already using this port.");
        }
        listenersChanged();
        return ok;
    }

    public synchronized void stop(ProxyListener cfg) {
        ServerSocket ss = sockets.remove(cfg.port);
        cfg.running = false;
        if (ss != null) {
            try { ss.close(); } catch (IOException ignored) {}
            ctx.alert("proxy", "proxy service stopped on port " + cfg.port);
        }
        listenersChanged();
    }

    public void stopAll() {
        for (ProxyListener l : new ArrayList<>(listeners)) stop(l);
        intercept.releaseAll();
    }

    public boolean anyRunning() { return !sockets.isEmpty(); }

    private final List<Runnable> listenerHooks = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Run {@code r} on the event thread whenever a listener starts or stops. */
    public void onListenersChanged(Runnable r) { listenerHooks.add(r); }

    private void listenersChanged() {
        for (Runnable r : listenerHooks) javax.swing.SwingUtilities.invokeLater(r);
    }

    /**
     * Restrict the handshake to the protocols a listener names.
     *
     * <p>Names the runtime does not know are dropped rather than refused: a
     * configuration mentioning a protocol this Java has no support for should
     * narrow the handshake, not break every connection through the listener.
     * Naming nothing usable leaves the runtime's own defaults alone.
     */
    static void applyProtocols(SSLSocket socket, ProxyListener cfg) {
        if (cfg == null || cfg.tlsProtocols == null || cfg.tlsProtocols.isBlank()) return;
        java.util.Set<String> supported =
                new java.util.HashSet<>(java.util.Arrays.asList(socket.getSupportedProtocols()));
        java.util.List<String> wanted = new ArrayList<>();
        for (String p : cfg.tlsProtocols.split("[,\\s]+")) {
            String name = p.trim();
            if (!name.isEmpty() && supported.contains(name) && !wanted.contains(name)) wanted.add(name);
        }
        if (!wanted.isEmpty()) socket.setEnabledProtocols(wanted.toArray(new String[0]));
    }

    static final String H2_PROTOCOL = "h2";

    /**
     * Tell the browser in the handshake which application protocols this listener speaks, HTTP/2 first when the
     * listener supports it. A browser that does not ask for h2 gets HTTP/1.1 as before.
     */
    static void offerApplicationProtocols(SSLSocket socket, ProxyListener cfg) {
        if (cfg == null || !cfg.http2) return;
        javax.net.ssl.SSLParameters params = socket.getSSLParameters();
        params.setApplicationProtocols(new String[]{H2_PROTOCOL, "http/1.1"});
        socket.setSSLParameters(params);
    }

    /**
     * Give an edited request exactly one blank line between its headers and its
     * body, and no stray new lines after it. Hand-editing a request in the
     * intercept editor is where these creep in, and a server is entitled to
     * reject the result.
     */
    static byte[] tidyTrailingNewlines(byte[] raw) {
        String s = new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1);
        int sep = s.indexOf("\r\n\r\n");
        if (sep < 0) return raw;
        String head = s.substring(0, sep);
        String body = s.substring(sep + 4);
        // Trailing new lines belong to the body only when it has content.
        while (body.endsWith("\r\n")) body = body.substring(0, body.length() - 2);
        while (body.endsWith("\n") || body.endsWith("\r")) body = body.substring(0, body.length() - 1);
        return (head + "\r\n\r\n" + body).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /**
     * Describe the running listeners in {@code list}: every address and port, or
     * a clear statement that none is running. Shown on the intercept and options
     * tabs so the port is never in doubt.
     */
    public static String summary(List<ProxyListener> list) {
        StringBuilder sb = new StringBuilder();
        for (ProxyListener l : list) {
            if (!l.running) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(l.interfaceLabel());
        }
        return sb.length() == 0
                ? "no proxy listeners are running - add one on the options tab"
                : "listening on " + sb;
    }

    /** Wait before accepting again; false when interrupted, so the loop ends. */
    private static boolean pause(long ms) {
        try { Thread.sleep(ms); return true; }
        catch (InterruptedException ie) { Thread.currentThread().interrupt(); return false; }
    }

    private void acceptLoop(ProxyListener cfg, ServerSocket ss) {
        while (!ss.isClosed()) {
            try {
                Socket client = ss.accept();
                // A place is taken once there is a connection to put in it. At the cap, the connection that has waited longest for its
                // client to say something makes room: a process that opens the cap's worth of silent sockets must not keep every honest
                // client out for as long as silence is allowed. Waiting for a place, it looks again every tenth of a second.
                boolean placed;
                try {
                    placed = connections.tryAcquire();
                    while (!placed && !ss.isClosed()) {
                        evictLongestWaiting();
                        placed = connections.tryAcquire(100, TimeUnit.MILLISECONDS);
                    }
                } catch (Throwable t) {
                    try { client.close(); } catch (IOException ignored) { }
                    throw t;
                }
                if (!placed) {   // the listener was stopped while the connection waited for a place
                    try { client.close(); } catch (IOException ignored) { }
                    return;
                }
                try { HttpClient.tune(client); } catch (IOException ignored) { }
                Runnable handle = () -> {
                    try { new Connection(cfg, client).run(); }
                    // Per-connection isolation: one broken exchange must not
                    // affect the listener. Anything reaching here is a bug or
                    // resource exhaustion, so it is logged, never swallowed.
                    catch (Throwable t) {
                        Debug.error("proxy connection handling failed for "
                                + client.getRemoteSocketAddress(), t);
                    } finally {
                        connections.release();
                    }
                };
                try { CONNECTION_THREADS.newThread(handle).start(); }
                catch (Throwable t) {
                    connections.release();
                    try { client.close(); } catch (IOException ignored) {}
                    throw t;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException e) {
                if (ss.isClosed()) return;
                // A persistent failure (too many open files, say) would otherwise
                // retry at once forever, holding a core at full load.
                Debug.log("proxy accept failed: " + e);
                if (!pause(200)) return;
            } catch (OutOfMemoryError e) {
                System.gc();
                ctx.alert("proxy", "failed to allocate memory - consider saving your work");
                if (!pause(1000)) return;
            }
        }
    }

    /** Close the connection that has been waiting longest for its client; the thread serving it ends and gives its place back. */
    private void evictLongestWaiting() {
        // A connection that starts to be served between the look and the cut is left alone, and the next longest is tried.
        for (int tries = 0; tries < 8; tries++) {
            long now = System.nanoTime();
            Connection longest = null;
            long longestFor = -1;
            for (Connection c : waiting) {
                long since = c.waitingSince;
                if (since == 0) continue;
                long waited = now - since;
                if (waited > longestFor) { longestFor = waited; longest = c; }
            }
            if (longest == null || longest.evict()) return;
        }
    }

    // ---------------- per-connection handling ----------------

    /** What HTTP/1.1 handling writes for a request that came over HTTP/2, handed on whole the first time it is flushed. */
    private static final class Http1Answer extends ByteArrayOutputStream {
        private final H2Session.Responder respond;
        private boolean sent;

        Http1Answer(H2Session.Responder respond) { this.respond = respond; }

        @Override public void flush() throws IOException {
            if (sent || size() == 0) return;
            sent = true;
            respond.send(toByteArray());
        }
    }

    /** Request bytes held for HTTP/2 streams, across every browser connection: twice what one request may hold. */
    private final H2Session.Budget h2Bodies = new H2Session.Budget(() -> 2 * HttpClient.bodyLimit());

    private class Connection {
        private final ProxyListener cfg;
        private final Socket client;
        private HttpService tunnelService;
        private Socket readSide;   // the socket the browser's bytes are read from: client, or the TLS layer over it
        /** The server connections of a login the server ties to a connection (NTLM, Negotiate), one for each server: kept for this browser connection from the first request that carries one, and ended with it. */
        private HttpClient.Pin pin;
        private boolean pinClosed;

        /** When this connection began to wait for its client (nanoTime, never 0); 0 while it is being served. */
        volatile long waitingSince;

        Connection(ProxyListener cfg, Socket client) {
            this.cfg = cfg; this.client = client; this.readSide = client;
        }

        /** The client is to speak: a request, or the rest of one. This connection may give way to a new one at the cap. */
        private synchronized void awaitClient() {
            waitingSince = System.nanoTime() | 1;
            waiting.add(this);
        }

        /** The client has spoken, or the connection is relaying: it is being served, and is left alone. */
        private synchronized void serving() {
            waitingSince = 0;
            waiting.remove(this);
        }

        /**
         * Cut this connection off, from another thread, if it is still waiting for its client: what it was reading fails, and the
         * connection ends as any dropped one does. A connection that has begun to be served in the meantime is not touched.
         */
        synchronized boolean evict() {
            if (waitingSince == 0) return false;
            waitingSince = 0;
            waiting.remove(this);
            try { client.close(); } catch (IOException ignored) { }
            return true;
        }

        void run() {
            awaitClient();
            try {
                client.setSoTimeout(120000);
                InputStream raw = client.getInputStream();
                OutputStream out = client.getOutputStream();

                // "Support invisible proxying": a client that does not know it is going through a proxy (sent here by DNS, say)
                // opens TLS straight away, with no CONNECT first. Its first byte says so.
                if (cfg.invisible) {
                    int first = raw.read();
                    if (first < 0) return;
                    if (first == ClientHello.HANDSHAKE) { handleInvisibleTls(raw); return; }
                    raw = new SequenceInputStream(new ByteArrayInputStream(new byte[] { (byte) first }), raw);
                }

                // Read the request line first, so the rest of a plain head can
                // be read through a buffer. Without one, a socket with a read
                // timeout costs a poll per byte. A CONNECT handshake is left
                // unread-ahead: TLS reads the ClientHello that follows the
                // head, and a buffer would swallow bytes beyond it.
                byte[] startLine = readStartLine(raw);
                if (startLine.length == 0) return;
                InputStream in = new SequenceInputStream(new ByteArrayInputStream(startLine), raw);
                if (!isConnect(startLine)) in = new BufferedInputStream(in, 32768);

                byte[] head;
                try { head = readHead(in); }
                catch (HeadTooLarge tooLong) { refuseHead(out); return; }
                if (head.length == 0) return;
                serving();
                HttpMessage first = new HttpMessage(head);

                if ("CONNECT".equalsIgnoreCase(first.method())) {
                    handleConnect(first, in, out);
                    return;
                }
                // A plain connection carries one exchange after another while the
                // response's end is framed, as the tunnel's loop does. Closing after
                // the first one made every non-TLS page pay a new connection.
                boolean keep = handlePlain(first, in, out, false, null);
                while (keep) {
                    byte[] next;
                    awaitClient();
                    try { next = readHead(in); }
                    catch (HeadTooLarge tooLong) { refuseHead(out); return; }
                    if (next.length == 0) return;
                    serving();
                    keep = handlePlain(new HttpMessage(next), in, out, false, null);
                }
            } catch (Exception e) {
                // A protocol-level failure ends this exchange; the client sees a
                // dropped connection. Routine client-side garbage (truncated
                // requests, bogus headers) lands here too, so trace it at debug
                // level rather than reporting every malformed request.
                Debug.log("proxy exchange failed: " + e);
            } finally {
                serving();
                closePin();
                try { client.close(); } catch (IOException ignored) {}
            }
        }

        /** Establish a TLS tunnel, then read decrypted requests from inside it. */
        private void handleConnect(HttpMessage req, InputStream in, OutputStream out) throws Exception {
            String target = req.requestTarget();
            String host = target;
            int port = 443;
            int c = target.lastIndexOf(':');
            if (c > 0) {
                host = target.substring(0, c);
                try { port = Integer.parseInt(target.substring(c + 1)); } catch (Exception ignored) {}
            }
            tunnelService = new HttpService(host, port, true);
            if (pointsAtAListener(host, port)) { writeError(out, "a request for one of this proxy's own listeners (" + host + ":" + port + ") is not forwarded; its web interface is at http://osertsuite"); return; }
            if (TlsPassThrough.matches(TlsPassThrough.entries(ctx.settings()), host, port)) {
                passThrough(host, port, in, out);
                return;
            }
            out.write(Bytes.bytes("HTTP/1.1 200 Connection established\r\n\r\n"));
            out.flush();

            // What comes through the tunnel says what it carries. TLS opens with a handshake record; anything else is a
            // client speaking plainly to that host and port, as a browser does for ws:// through a proxy.
            awaitClient();
            int opening = in.read();
            if (opening < 0) return;
            if (opening != ClientHello.HANDSHAKE) {
                tunnelService = new HttpService(host, port, false);
                InputStream plain = new BufferedInputStream(new SequenceInputStream(new ByteArrayInputStream(new byte[] { (byte) opening }), in), 32768);
                while (true) {
                    byte[] head;
                    try { head = readHead(plain); }
                    catch (HeadTooLarge tooLong) { refuseHead(out); return; }
                    if (head.length == 0) return;
                    serving();
                    if (!handlePlain(new HttpMessage(head), plain, out, false, tunnelService)) return;
                    awaitClient();
                }
            }

            SSLContext sslCtx;
            try {
                sslCtx = ca.contextFor(host, cfg);
            } catch (Exception e) {
                // A listener pointed at a certificate that cannot be loaded
                // would otherwise fail every connection silently.
                ctx.alert("proxy", "listener on port " + cfg.port
                        + " could not load its certificate: " + e.getMessage());
                return;
            }
            SSLSocketFactory f = sslCtx.getSocketFactory();
            SSLSocket tls;
            try {
                // The byte already read is handed back to the TLS layer, which reads the rest of the handshake from the socket.
                tls = (SSLSocket) f.createSocket(client, new ByteArrayInputStream(new byte[] { (byte) opening }), true);
                tls.setUseClientMode(false);
                applyProtocols(tls, cfg);
                offerApplicationProtocols(tls, cfg);
                tls.setSoTimeout(120000);
                tls.startHandshake();
                serving();
            } catch (Exception e) {
                // The client rejected our certificate, or pins its own. With
                // auto-add on, its next connection to this host is relayed
                // untouched instead of failing again.
                if (TlsPassThrough.autoAdd(ctx.settings())
                        && TlsPassThrough.addObserved(ctx.settings(), host)) {
                    ctx.alert("proxy", "TLS negotiation with the client failed for " + host
                            + "; added it to the TLS pass-through list");
                }
                return;
            }

            serveTls(tls, tunnelService);
        }

        /**
         * The requests inside a TLS connection the proxy has ended, over HTTP/2 or HTTP/1.1. {@code known} is where they go, or null for
         * each request's own Host header (a client that did not ask for a tunnel).
         */
        private void serveTls(SSLSocket tls, HttpService known) throws Exception {
            InputStream tin = new BufferedInputStream(tls.getInputStream(), 32768);
            OutputStream tout = new BufferedOutputStream(tls.getOutputStream(), 32768);
            tls.setSoTimeout(120000);
            readSide = tls;
            serving();   // an HTTP/2 session is not waiting for a request; the HTTP/1.1 loop below says when it is
            if (H2_PROTOCOL.equals(tls.getApplicationProtocol())) {
                new H2Session(tin, tout, client, this::answerOverHttp2, HttpClient.bodyLimit(), h2Bodies, msg -> ctx.alert("proxy", msg)).run();
                try { tls.close(); } catch (IOException ignored) {}
                return;
            }
            while (true) {
                byte[] head;
                awaitClient();
                try { head = readHead(tin); }
                catch (HeadTooLarge tooLong) { refuseHead(tout); break; }
                if (head.length == 0) break;
                serving();
                HttpMessage m = new HttpMessage(head);
                if (!handlePlain(m, tin, tout, true, known)) break;
            }
            try { tls.close(); } catch (IOException ignored) {}
        }

        /**
         * TLS from a client that did not ask for a tunnel, on a listener with invisible proxying on. The server name its ClientHello asks
         * for decides the certificate (and the TLS pass-through list); each request then goes where its Host header says, over TLS,
         * as after a CONNECT. With no server name the listener's redirect host, or else the address the client reached, names it.
         */
        private void handleInvisibleTls(InputStream raw) throws Exception {
            byte[] hello = ClientHello.readRecord(raw);
            String named = ClientHello.serverName(hello);
            String host = named != null ? named
                    : cfg.redirectHost != null && !cfg.redirectHost.isBlank() ? cfg.redirectHost.trim()
                    : client.getLocalAddress().getHostAddress();
            int port = cfg.redirectPort > 0 ? cfg.redirectPort : 443;
            tunnelService = new HttpService(host, port, true);
            if (pointsAtAListener(host, port)) { Debug.log("invisible TLS for this proxy's own listener " + host + ":" + port + " not forwarded"); return; }
            InputStream fromClient = new SequenceInputStream(new ByteArrayInputStream(hello), raw);
            if (TlsPassThrough.matches(TlsPassThrough.entries(ctx.settings()), host, port)) {
                serving();   // a relay in use is not waiting for the client to speak
                relay(host, port, fromClient, client.getOutputStream());
                return;
            }
            SSLContext sslCtx;
            try {
                sslCtx = ca.contextFor(host, cfg);
            } catch (Exception e) {
                ctx.alert("proxy", "listener on port " + cfg.port + " could not load its certificate: " + e.getMessage());
                return;
            }
            SSLSocket tls;
            try {
                // The record already read is handed back to the TLS layer, which reads the rest of the handshake from the socket.
                tls = (SSLSocket) sslCtx.getSocketFactory().createSocket(client, new ByteArrayInputStream(hello), true);
                tls.setUseClientMode(false);
                applyProtocols(tls, cfg);
                offerApplicationProtocols(tls, cfg);
                tls.setSoTimeout(120000);
                tls.startHandshake();
            } catch (Exception e) {
                if (named != null && TlsPassThrough.autoAdd(ctx.settings()) && TlsPassThrough.addObserved(ctx.settings(), host)) {
                    ctx.alert("proxy", "TLS negotiation with the client failed for " + host + "; added it to the TLS pass-through list");
                }
                return;
            }
            serveTls(tls, null);
        }

        /**
         * One HTTP/2 request taken through the same handling as an HTTP/1.1 one inside this tunnel, which writes its answer as
         * HTTP/1.1. The answer goes to {@code respond} when handling flushes it, before what is left to do after answering
         * (telling the listeners, with "respond first" set) and not after. A dropped request answers nothing.
         */
        private void answerOverHttp2(byte[] head, byte[] body, H2Session.Responder respond) throws Exception {
            Http1Answer answer = new Http1Answer(respond);
            handlePlain(new HttpMessage(head), new ByteArrayInputStream(body), answer, true, tunnelService);
            answer.flush();
        }

        /**
         * Relay a CONNECT tunnel byte for byte without intercepting its TLS.
         * The upstream leg honours the upstream proxy settings.
         */
        private void passThrough(String host, int port, InputStream in, OutputStream out) throws Exception {
            tunnel(host, port, in, out, true);
        }

        /** Relay a client's TLS untouched to the server it names, for a client that did not ask for a tunnel: nothing is written back but the server's own bytes. */
        private void relay(String host, int port, InputStream in, OutputStream out) throws Exception {
            tunnel(host, port, in, out, false);
        }

        private void tunnel(String host, int port, InputStream in, OutputStream out, boolean announce) throws Exception {
            Socket upstream;
            try {
                // A tunnel's requests cannot be seen, so "drop out-of-scope requests" judges the host alone (its root).
                if (HttpClient.refusedReason(new HttpService(host, port, false), null) != null) throw new IOException("dropped: out of scope");
                upstream = HttpClient.openSocket(new HttpService(host, port, false), 15000, 0);
            } catch (Exception e) {
                if (announce) {
                    out.write(Bytes.bytes("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n"));
                    out.flush();
                }
                return;
            }
            try (Socket up = upstream) {
                if (announce) {
                    out.write(Bytes.bytes("HTTP/1.1 200 Connection established\r\n\r\n"));
                    out.flush();
                }
                client.setSoTimeout(0);
                InputStream uin = up.getInputStream();
                OutputStream uout = up.getOutputStream();
                Thread back = Thread.ofVirtual().name("proxy-passthrough").start(() -> {
                    pump(uin, out);
                    try { client.close(); } catch (IOException ignored) {}
                });
                pump(in, uout);
                try { up.close(); } catch (IOException ignored) {}
                back.join(2000);
            }
        }

        private void pump(InputStream from, OutputStream to) {
            byte[] buf = new byte[16384];
            try {
                int n;
                while ((n = from.read(buf)) >= 0) { to.write(buf, 0, n); to.flush(); }
            } catch (IOException ignored) {
                // Either side closing ends the relay.
            }
        }

        /** The pin for this browser connection, made at the first request that needs one; HTTP/2 requests share the connection from several threads. */
        private synchronized void closePin() {
            pinClosed = true;
            if (pin != null) pin.close();
        }

        private synchronized HttpClient.Pin pinFor(HttpMessage request) {
            // After the browser connection is gone a request still running gets no pin of its own, as none would be closed.
            if (pin == null && !pinClosed && connectionBound(request)) pin = new HttpClient.Pin();
            return pin;
        }

        /** Returns true when the connection may be reused for another request. */
        private boolean handlePlain(HttpMessage headMsg, InputStream in, OutputStream out,
                                    boolean secure, HttpService known) throws Exception {
            byte[] requestBody;
            // A request whose browser went away before it was whole is not sent on, as there is no one to answer; it is listed in the
            // history as it came, with what happened to it, so nothing the browser sent goes unseen.
            String cutShort = headIsWhole(headMsg.raw()) ? null : "The browser closed the connection before the request's head was complete. It was not sent.";
            if (cutShort != null) requestBody = new byte[0];
            else try { requestBody = readBody(in, headMsg); }
            catch (CutShort gone) {
                requestBody = gone.got;
                cutShort = "The browser closed the connection before the request's body was complete (" + gone.getMessage() + "). It was not sent.";
            }
            catch (HttpClient.CappedBody.Full tooLarge) {
                // A request body past the limit is refused rather than held in memory.
                out.write(Bytes.bytes("HTTP/1.1 413 Content Too Large\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
                out.flush();
                ctx.alert("proxy", "Refused a request body larger than " + (HttpClient.bodyLimit() >> 20) + " MB");
                return false;
            }
            HttpMessage request = new HttpMessage(Bytes.concat(headMsg.raw(), requestBody));
            final boolean clientEnds = clientEndsConnection(request);   // before the proxy edits the connection headers

            HttpService svc = known;
            if (svc == null) {
                String t = request.requestTarget();
                if (t.startsWith("http://") || t.startsWith("https://")) {
                    svc = HttpService.parse(t);
                    // An absolute-form target becomes origin-form upstream.
                    try {
                        URI u = URI.create(t);
                        String p = (u.getRawPath() == null || u.getRawPath().isEmpty()) ? "/" : u.getRawPath();
                        if (u.getRawQuery() != null) p += "?" + u.getRawQuery();
                        request.setRequestTarget(p);
                    } catch (Exception ignored) {}
                } else {
                    String hostHeader = request.header("Host");
                    if (hostHeader == null) { writeError(out, "no Host header in request"); return false; }
                    svc = parseHostHeader(hostHeader, secure);
                }
            }
            if (svc == null) { writeError(out, "could not determine target host"); return false; }
            if (cutShort != null) {
                LogEntry entry = new LogEntry("proxy", svc, request);
                entry.setListenerPort(client.getLocalPort());
                entry.setNotes(cutShort);
                logEntry(entry, svc, request);   // the same scope rule as every other exchange
                return false;
            }

            if (cfg.redirectHost != null && !cfg.redirectHost.isBlank()) {
                svc = new HttpService(cfg.redirectHost,
                        cfg.redirectPort > 0 ? cfg.redirectPort : svc.port(), svc.secure());
            } else if (cfg.redirectPort > 0) {
                svc = new HttpService(svc.host(), cfg.redirectPort, svc.secure());
            }
            // "Force use of TLS": the request goes on over TLS, however it came in.
            if (cfg.forceTls && !svc.secure()) svc = new HttpService(svc.host(), svc.port(), true);

            // Serve our own CA so the user can install it without a side
            // channel, and the "show in browser" sentinel.
            if (isLocalRequest(request, svc)) {
                if (disableWebInterface) {
                    out.write(Bytes.bytes("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
                    out.flush();
                    return false;
                }
                String p = request.path();
                if (p.startsWith("/show/")) serveShow(out, p);
                else serveCertificate(out, p);
                return false;
            }

            if (pointsAtAListener(svc.host(), svc.port())) { writeError(out, "a request for one of this proxy's own listeners (" + svc.host() + ":" + svc.port() + ") is not forwarded; its web interface is at http://osertsuite"); return false; }

            // A response staged for viewing: answer this one hit from the store
            // (consuming the one-shot) so the browser renders exactly what was
            // captured while showing the genuine URL.
            byte[] staged = pendingShowByUrl.remove(svc.url() + request.requestTarget());
            if (staged != null) {
                out.write(staged);
                out.flush();
                return false;
            }

            if (stripProxyHeaders) stripProxyHeaders(request);
            if (closeRequests) request.setHeader("Connection", "close");
            if (removeUnsupportedEncodings && request.header("Accept-Encoding") != null) {
                String kept = supportedEncodings(request.header("Accept-Encoding"));
                if (kept.isEmpty()) request.removeHeader("Accept-Encoding"); else request.setHeader("Accept-Encoding", kept);
            }
            if (stripWsExtensions && isWebSocketUpgrade(request)) request.removeHeader("Sec-WebSocket-Extensions");
            if (unpackRequests) unpackRequestBody(request);
            if (http10) {
                String sl = request.startLine().replace("HTTP/1.1", "HTTP/1.0");
                byte[] rest = Bytes.slice(request.raw(),
                        Bytes.indexOf(request.raw(), Bytes.bytes("\n")) + 1, request.raw().length);
                request.setRaw(Bytes.concat(Bytes.bytes(sl + "\r\n"), rest));
            }

            HttpMessage original = request.copy();
            final boolean rulesOn = rulesApply(matchReplaceInScopeOnly, svc, request);
            if (rulesOn) MatchReplaceRule.applyAll(matchReplace, request, true);

            boolean wasIntercepted = false;
            boolean holdResponse = false;
            String heldNotes = "", heldHighlight = "";
            boolean wasModified = !Arrays.equals(original.raw(), request.raw());

            if (interceptingEnabled && interceptRequests
                    && ProxyRule.evaluateChain(requestRules, svc, request, null, "", false, wasModified, ctx.scope())) {
                wasIntercepted = true;
                InterceptQueue.Pending p = new InterceptQueue.Pending(svc, request, true, null);
                InterceptQueue.Action a = intercept.submit(p);
                if (a == InterceptQueue.Action.DROP) {
                    intercept.completed(p);
                    return false;
                }
                if (p.editedBytes() != null) {
                    request.setRaw(p.editedBytes());
                    wasModified = true;
                    if (fixRequestNewlines) request.setRaw(tidyTrailingNewlines(request.raw()));
                    if (updateContentLengthRequests) request.updateContentLength();
                }
                // "Edit target" and "Intercept the response to this request": where the request goes, and whether its answer is held.
                // Scope and the request rules were judged on the server it was asked for; from here the exchange (response rules, scan, history) is
                // filed under the server it is really sent to, with the Host header as it was.
                if (p.target() != null) svc = p.target();
                holdResponse = p.holdsResponse();
                heldNotes = p.notes();
                heldHighlight = p.highlight();
                intercept.completed(p);
            }

            // A WebSocket upgrade leaves HTTP behind: hand the connection to the
            // relay, which streams and records frames both ways until it closes.
            if (isWebSocketUpgrade(request)) {
                handleWebSocket(request, in, out, svc, client.getLocalPort(), client, readSide);
                return false;
            }

            LogEntry entry = new LogEntry("proxy", svc, request);
            entry.setListenerPort(client.getLocalPort());
            // What the tester noted or marked on the request while it was held.
            if (!heldNotes.isEmpty()) entry.setNotes(heldNotes);
            if (!heldHighlight.isEmpty()) entry.setHighlight(heldHighlight);
            // The pre-edit request is kept only when something changed it, as
            // the response side does below: an unmodified original would just
            // duplicate the bytes the entry already holds, for every entry.
            if (wasModified) entry.setOriginalRequest(original);
            entry.setEdited(wasModified);

            HttpClient.Options opt = new HttpClient.Options();
            opt.updateContentLength = false;
            opt.unpackGzip = unpackGzip;
            opt.followRedirects = false;
            opt.session = ctx.sessions();
            opt.sessionTool = "proxy";
            // With "Use keep-alive for HTTP/1" ticked under Settings > Network > HTTP, the connection to the server is kept for the
            // next request: a page of sixty resources no longer pays sixty handshakes. Unticked, each request has its own connection.
            if (!enabled("osertsuite.proxy.upstreamKeepAlive")) opt.keepAlive = false;
            // A login the server ties to a connection only works over the one connection: from the first request that offers one, this browser connection has a connection of its own to each server it sends to.
            opt.pin = pinFor(request);
            long t0 = System.currentTimeMillis();
            HttpClient.Result res = new HttpClient().send(svc, request, opt);
            entry.setDurationMillis(System.currentTimeMillis() - t0);
            entry.setRemoteIp(res.remoteIp);

            if (!res.ok()) {
                entry.setError(res.error);
                logEntry(entry, svc, request);
                writeError(out, res.error);
                return false;
            }

            HttpMessage response = res.response;
            // Keep the server's response as it arrived, so the scanner audits
            // the real headers even when response modification or security-header
            // stripping changes what the browser is handed.
            HttpMessage serverResponse = response.copy();
            // Live passive scanning: the scan engine is handed a copy of the exchange, the request as it was sent and the
            // response as it came back. The traffic itself went where the user's settings send it, not through the engine.
            SuiteContext.LiveCopies live = ctx.liveCopies();
            if (live != null) live.offer(svc, res.finalRequest != null ? res.finalRequest : request, serverResponse, res.sentAt, res.millis);
            if (rulesOn) MatchReplaceRule.applyAll(matchReplace, response, false);
            applyResponseModification(response);
            stripSecurityResponseHeaders(response);
            if (!Arrays.equals(serverResponse.raw(), response.raw())) {
                entry.setOriginalResponse(serverResponse);
            }

            if (interceptingEnabled && (holdResponse || interceptResponses
                    && ProxyRule.evaluateChain(responseRules, svc, request, response,
                                               res.remoteIp, wasIntercepted, wasModified, ctx.scope()))) {
                InterceptQueue.Pending p = new InterceptQueue.Pending(svc, response, false, request);
                InterceptQueue.Action a = intercept.submit(p);
                if (a == InterceptQueue.Action.DROP) {
                    intercept.completed(p);
                    return false;
                }
                if (p.editedBytes() != null) {
                    response.setRaw(p.editedBytes());
                    if (updateContentLengthResponses) response.updateContentLength();
                }
                intercept.completed(p);
            }

            entry.setResponse(response);
            final boolean cut = stillCut(res.cut, serverResponse, response);
            if (cut) {
                entry.setNotes(res.note);
                if (cutReported.add(svc.host())) {
                    ctx.alert("proxy", "A response from " + svc.host() + " was larger than " + (HttpClient.bodyLimit() >> 20)
                            + " MB: only the first part was kept, and the browser's download was ended with an error. Later ones from this host are not reported again.");
                }
            }
            // The exchange takes its place in the history, then the browser is handed its answer, then every listener is told: none of them can slow a page, and the history keeps the order the answers came in.
            final boolean respondFirst = enabled("osertsuite.proxy.respondFirst");
            final boolean kept = record(entry, svc, request);   // in the history in the order the answers arrived, before the browser sees one
            if (kept && !respondFirst) announce(entry);

            // A body cut at the limit is shorter than the head says: not handed on as a whole one, and not left to be waited for.
            if (cut) {
                try { writeCutResponse(out, response); }
                finally { if (kept && respondFirst) announce(entry); }
                return false;
            }
            // What the browser is handed may differ in protocol and connection handling from what is recorded.
            if (http10Responses || closeResponses) {
                response = response.copy();
                if (closeResponses) response.setHeader("Connection", "close");
                if (http10Responses && response.startLine().startsWith("HTTP/1.1")) {
                    byte[] rawResponse = response.raw();
                    int eol = Bytes.indexOf(rawResponse, Bytes.bytes("\n"));
                    if (eol > 0) response.setRaw(Bytes.concat(Bytes.bytes(response.startLine().replaceFirst("HTTP/1\\.1", "HTTP/1.0") + "\r\n"),
                            Bytes.slice(rawResponse, eol + 1, rawResponse.length)));
                }
            }
            // A response with no Content-Length and no chunked encoding is delimited
            // by the connection closing. Handing it on over a kept connection leaves
            // the browser unable to tell where the body ended, and the next response
            // is read as part of it. So say so, and let the connection close with it.
            boolean keep = !clientEnds && keepConnectionAfter(request, response);
            if (!keep) {
                response = response.copy();
                response.setHeader("Connection", "close");
            }
            try {
                out.write(response.raw());
                out.flush();
            } finally {
                if (kept && respondFirst) announce(entry);
            }
            return keep;
        }

        /** Whether the target is a running listener of this proxy, however the client wrote the address: forwarding it would loop. */
        private boolean pointsAtAListener(String host, int port) {
            ServerSocket listening = sockets.get(port);
            return listening != null && OwnAddress.reaches(host, listening.getInetAddress());
        }

        private boolean isLocalRequest(HttpMessage req, HttpService svc) {
            String h = svc.host();
            return h.equals("osertsuite") || h.equals("osertsuite.proxy")
                || ((h.equals("localhost") || h.equals("127.0.0.1")) && svc.port() == cfg.port);
        }

        private void serveShow(OutputStream out, String path) throws Exception {
            String token = path.substring("/show/".length());
            int slash = token.indexOf('/');
            if (slash >= 0) token = token.substring(0, slash);
            Staged s = showByToken.get(token);
            if (s == null) {
                byte[] b = Bytes.bytes("<html><body><h2>OSERT Suite</h2>"
                        + "<p>This response is no longer staged for viewing.</p></body></html>");
                out.write(Bytes.bytes("HTTP/1.1 404 Not Found\r\nContent-Type: text/html; charset=utf-8\r\n"
                        + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n"));
                out.write(b);
                out.flush();
                return;
            }
            if (s.url == null) {
                // No genuine URL to show; serve the captured bytes directly.
                out.write(s.bytes);
                out.flush();
                return;
            }
            // Arm the one-shot and send the browser to the genuine URL.
            pendingShowByUrl.put(s.url, s.bytes);
            String head = "HTTP/1.1 302 Found\r\nLocation: " + s.url
                    + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(Bytes.bytes(head));
            out.flush();
        }

        private void serveCertificate(OutputStream out, String path) throws Exception {
            if (path.startsWith("/cert/der") || path.startsWith("/cert/download")) {
                byte[] der = ca.caCertificateDer();
                String head = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: application/x-x509-ca-cert\r\n"
                        + "Content-Disposition: attachment; filename=\"osertsuite-ca.der\"\r\n"
                        + "Content-Length: " + der.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(Bytes.bytes(head));
                out.write(der);
            } else {
                String body = StartPage.html(cfg.port, ca.caCertificatePem());
                byte[] b = Bytes.bytes(body);
                String head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                        + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n";
                out.write(Bytes.bytes(head));
                out.write(b);
            }
            out.flush();
        }

        private void writeError(OutputStream out, String message) {
            // "Suppress error messages in browser": the connection is closed with nothing said.
            if (suppressErrors) return;
            try {
                String body = "<html><body><h2>OSERT Suite proxy error</h2><p>"
                        + message.replace("<", "&lt;") + "</p></body></html>";
                byte[] b = Bytes.bytes(body);
                out.write(Bytes.bytes("HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/html\r\n"
                        + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n"));
                out.write(b);
                out.flush();
            } catch (IOException ignored) {}
        }
    }

    void applyResponseModification(HttpMessage response) {
        if (removeSecureFlag) {
            // Cookies the server marks Secure are sent over plain HTTP too once the flag is gone.
            java.util.List<String> cookies = response.headers("Set-Cookie");
            boolean changed = false;
            java.util.List<String> rewritten = new java.util.ArrayList<>();
            for (String c : cookies) {
                String r = c.replaceAll("(?i);\\s*secure(?=\\s*(;|$))", "");
                changed |= !r.equals(c);
                rewritten.add(r);
            }
            if (changed) {
                response.removeHeader("Set-Cookie");
                StringBuilder head = new StringBuilder(response.headerText().replaceAll("(\r?\n)+$", ""));
                for (String c : rewritten) head.append("\r\nSet-Cookie: ").append(c);
                response.setRaw(Bytes.concat(Bytes.bytes(head + "\r\n\r\n"), response.body()));
            }
        }
        if (!unhideHiddenFields && !enableDisabledFields && !removeLengthLimits
                && !removeJsValidation && !removeAllJavaScript && !removeObjectTags && !httpsLinksToHttp) return;
        if (!"HTML".equals(response.mimeType())) return;
        String b = response.bodyText();
        if (httpsLinksToHttp)
            b = b.replaceAll("(?i)((?:href|src|action)\\s*=\\s*[\"']?)https://", "$1http://");
        if (unhideHiddenFields && highlightUnhidden)
            b = b.replaceAll("(?i)type\\s*=\\s*([\"']?)hidden\\1", "type=$1text$1 style=$1border:2px solid #e8590c;background:#fff4e6$1 title=$1hidden field$1");
        else if (unhideHiddenFields)
            b = b.replaceAll("(?i)type\\s*=\\s*([\"']?)hidden\\1", "type=$1text$1");
        if (enableDisabledFields)
            b = b.replaceAll("(?i)\\s+disabled(\\s*=\\s*[\"']?[^\"'>\\s]*[\"']?)?", "");
        if (removeLengthLimits)
            b = b.replaceAll("(?i)\\s+maxlength\\s*=\\s*[\"']?\\d+[\"']?", "");
        if (removeJsValidation)
            b = b.replaceAll("(?i)\\s+onsubmit\\s*=\\s*\"[^\"]*\"", "");
        if (removeObjectTags)
            b = b.replaceAll("(?is)<object.*?</object>", "").replaceAll("(?i)<embed[^>]*>", "");
        if (removeAllJavaScript) {
            b = b.replaceAll("(?is)<script.*?</script>", "");
            b = b.replaceAll("(?i)\\s+on[a-z]+\\s*=\\s*\"[^\"]*\"", "");
        }
        response.setBody(Bytes.bytes(b));
        response.setHeader("Content-Length", String.valueOf(response.body().length));
    }

    /**
     * Response headers whose only purpose is to make the browser refuse to run
     * or display attacker-influenced content. Stripping them lets a proof of
     * concept fire in a current browser, which is how you demonstrate a
     * reflected cross-site scripting or a clickjacking flaw to the team that
     * has to fix it on the server.
     *
     * <p>The browser's own cross-site-scripting auditor was removed from
     * Chromium in 2019, so for a reflected payload it is the target's
     * Content-Security-Policy that stands in the way, not the browser; removing
     * the header here is what reproduces how a legacy browser, or any browser
     * before the policy was added, would have run the payload.
     *
     * <p>This changes only what the browser receives. The scanner audits the
     * server's original response, so a header removed here is still reported as
     * present, and a header the server never sent is still reported as missing.
     */
    private static final String[] SECURITY_RESPONSE_HEADERS = {
        "Content-Security-Policy",
        "Content-Security-Policy-Report-Only",
        "X-Frame-Options",
        "X-XSS-Protection",
        "Cross-Origin-Opener-Policy",
        "Cross-Origin-Embedder-Policy",
        "Cross-Origin-Resource-Policy",
        "X-WebKit-CSP",
    };

    private void stripSecurityResponseHeaders(HttpMessage response) {
        if (!stripSecurityHeaders) return;
        for (String h : SECURITY_RESPONSE_HEADERS) response.removeHeader(h);
        // Deliberately no change to the CORS headers. A genuine cross-origin
        // misconfiguration is exploitable in a normal browser against the
        // server's real Access-Control-Allow-Origin and -Allow-Credentials
        // headers, so forging those here would only manufacture a finding the
        // target does not actually have.
    }

    private static HttpService parseHostHeader(String hostHeader, boolean secure) {
        String h = hostHeader.trim();
        int port = secure ? 443 : 80;
        int c = h.lastIndexOf(':');
        if (c > 0 && c > h.lastIndexOf(']')) {
            try { port = Integer.parseInt(h.substring(c + 1).trim()); h = h.substring(0, c); }
            catch (Exception ignored) {}
        }
        return new HttpService(h, port, secure);
    }

    /** Read bytes up to and including the header terminator. */
    /**
     * Record an exchange, HTTP or WebSocket handshake alike. With no scope
     * defined nothing is out of scope, so everything is recorded whatever the
     * out-of-scope setting says.
     */
    private void logEntry(LogEntry entry, HttpService svc, HttpMessage request) {
        if (record(entry, svc, request)) announce(entry);
    }

    /**
     * Put the exchange in the history, in the place it arrived. This is the part that fixes the history's order, so it is done
     * before the browser is handed its answer: a request the browser makes after seeing an answer can never be listed before it.
     * Returns whether the exchange was kept.
     */
    private boolean record(LogEntry entry, HttpService svc, HttpMessage request) {
        if (dontLog) return false;
        boolean inScope = ctx.scope().isEmpty() || ctx.scope().isInScope(svc, request.path());
        if (!inScope && !logOutOfScope) return false;
        ctx.store().add(entry);
        return true;
    }

    /** Tell everything that follows the exchange (the site map, the proxy tab, extensions' listeners): the part that may be slow, and may wait for the answer to be sent. */
    private void announce(LogEntry entry) {
        ctx.siteMapChanged(entry);
        if (observer != null) observer.exchangeLogged(entry);
    }

    /** A request body sent gzip or deflate encoded, unpacked so it can be read and edited. */
    static void unpackRequestBody(HttpMessage request) { unpackRequestBody(request, MAX_UNPACKED); }

    /** The most a packed request body may unpack to; a bigger one is passed on as it came. */
    static final int MAX_UNPACKED = 64 * 1024 * 1024;

    static void unpackRequestBody(HttpMessage request, int max) {
        String enc = request.header("Content-Encoding");
        if (enc == null || request.body().length == 0) return;
        String e = enc.trim().toLowerCase(java.util.Locale.ROOT);
        if (!(e.equals("gzip") || e.equals("x-gzip") || e.equals("deflate"))) return;
        try {
            // Bounded, for each body and for all being unpacked at once, so small packed bodies cannot
            // be made to fill the memory. One that does not fit goes on packed, not cut short.
            byte[] plain = osertsuite.core.HttpClient.decodeBody(e, request.body(), max);
            if (plain == null) return;
            request.setBody(plain);
            request.removeHeader("Content-Encoding");
            request.setHeader("Content-Length", String.valueOf(plain.length));
        } catch (java.io.IOException ignored) {
            // Not what it claimed to be: left as it arrived.
        }
    }

    /**
     * Take out the headers meant for the proxy itself. A client that asked the
     * proxy to keep its connection open, and said nothing of the connection to
     * the server, is taken to want the same there: the request goes on with
     * "Connection: keep-alive".
     */
    static void stripProxyHeaders(HttpMessage request) {
        String kept = request.header("Proxy-Connection");
        request.removeHeader("Proxy-Connection");
        request.removeHeader("Proxy-Authorization");
        if (kept != null && kept.toLowerCase(java.util.Locale.ROOT).contains("keep-alive")
                && request.header("Connection") == null) {
            request.setHeader("Connection", "keep-alive");
        }
    }

    static boolean isWebSocketUpgrade(HttpMessage request) {
        String up = request.header("Upgrade");
        String con = request.header("Connection");
        return up != null && up.toLowerCase(java.util.Locale.ROOT).contains("websocket")
                && con != null && con.toLowerCase(java.util.Locale.ROOT).contains("upgrade");
    }

    /**
     * Relay an upgraded WebSocket: forward the handshake to the upstream server,
     * return its 101 to the browser, then stream frames both ways through the
     * {@link WebSocketConnection} relay until either side closes.
     */
    private void handleWebSocket(HttpMessage request, InputStream clientIn, OutputStream clientOut, HttpService svc, int listenerPort,
                                 java.net.Socket client, java.net.Socket readSide) {
        java.net.Socket up = null;
        try {
            // The connect and read timeouts bound the handshake (including a
            // TLS handshake stalled before it starts): an upstream that accepts
            // and then says nothing must not hold this thread and its
            // connection permit forever. The read timeout is lifted below,
            // once the upgrade completes, because WebSockets idle between frames.
            String refused = HttpClient.refusedReason(svc, request);   // "drop out-of-scope requests" covers an upgrade as it does any request
            if (refused != null) {
                clientOut.write(Bytes.bytes("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
                clientOut.flush();
                return;
            }
            up = HttpClient.openSocket(svc, 15000, 15000);
            OutputStream upOut = up.getOutputStream();
            InputStream upIn = new BufferedInputStream(up.getInputStream(), 32768);
            upOut.write(request.raw());
            upOut.flush();

            byte[] respHead = readHead(upIn);
            // An interim answer (103 Early Hints) comes before the one that counts.
            for (int i = 0; i < 5 && isInterim(respHead); i++) respHead = readHead(upIn);
            if (respHead.length == 0) return;
            HttpMessage resp = new HttpMessage(respHead);
            LogEntry entry = new LogEntry("proxy", svc, request);
            entry.setListenerPort(listenerPort);
            if (resp.statusCode() != 101) { // server declined the upgrade
                boolean whole = readRefusal(entry, respHead, upIn, up);
                logEntry(entry, svc, request);   // before the browser is answered: it may have left
                HttpMessage answer = entry.response().copy();
                if (!whole) { writeCutResponse(clientOut, answer); return; }
                answer.setHeader("Connection", "close");
                clientOut.write(answer.raw());
                clientOut.flush();
                return;
            }
            clientOut.write(resp.raw());
            clientOut.flush();
            entry.setResponse(resp);
            logEntry(entry, svc, request);   // same scope rule as every other exchange
            up.setSoTimeout(0); // upgraded: frames may idle indefinitely in either direction
            readSide.setSoTimeout(0); // a push-only WebSocket can sit silent longer than the idle timeout
            ctx.alert("proxy", "WebSocket connected to " + svc.host());
            WebSocketConnection relay = new WebSocketConnection(ctx, svc, clientOut, upOut,
                    rulesApply(wsMatchReplaceInScopeOnly, svc, request) ? wsMatchReplace : List.of());
            relay.setHandshakeRequest(request);
            relay.setListenerPort(listenerPort);
            relay.setClientSide(client);   // the raw socket, so closing it also ends a TLS read blocked above it
            relay.run(clientIn, upIn);
        } catch (Exception e) {
            ctx.alert("proxy", "WebSocket relay error: " + e.getMessage());
        } finally {
            if (up != null) try { up.close(); } catch (Exception ignored) {}
        }
    }

    private static boolean isInterim(byte[] head) {
        int status = head.length == 0 ? 0 : new HttpMessage(head).statusCode();
        return status >= 100 && status < 200 && status != 101;
    }

    /** How long the body of a refused upgrade is read for in all: a browser is waiting to be told no, and a stream has no end to wait for. */
    static volatile long refusalMs = 5000;

    /**
     * Read a server's ordinary answer to a WebSocket upgrade (a 403 that says why, a page from a server that knows no WebSockets) with its
     * body, into the history's entry. False when the body did not come whole, which the entry then says.
     */
    private static boolean readRefusal(LogEntry entry, byte[] head, InputStream upIn, java.net.Socket up) {
        InTime body = new InTime(upIn, up, System.nanoTime() + refusalMs * 1_000_000);
        HttpClient.takeBodyCut();
        HttpMessage answer;
        boolean whole;
        try {
            answer = new HttpMessage(HttpClient.readResponse(
                    new java.io.SequenceInputStream(new java.io.ByteArrayInputStream(head), body), entry.request().method()));
            whole = !HttpClient.takeBodyCut() && !body.gaveUp;
        } catch (IOException malformed) {
            answer = new HttpMessage(head);
            whole = false;
        }
        entry.setResponse(answer);
        if (!whole) entry.setNotes("The server's answer is not whole: its body was too long, too slow, malformed or broken off.");
        return whole;
    }

    /** A server's stream that ends, rather than fails, at a set time or when the connection breaks, so that what has arrived is kept. */
    private static final class InTime extends InputStream {
        private final InputStream in;
        private final java.net.Socket socket;
        private final long until;
        /** The end reported was not the server's. */
        boolean gaveUp;

        InTime(InputStream in, java.net.Socket socket, long until) { this.in = in; this.socket = socket; this.until = until; }

        @Override public int read() {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override public int read(byte[] b, int off, int len) {
            long left = (until - System.nanoTime()) / 1_000_000;
            if (!gaveUp && left > 0) {
                try {
                    socket.setSoTimeout((int) left);
                    return in.read(b, off, len);
                } catch (IOException e) { /* too slow, or broken off */ }
            }
            gaveUp = true;
            return -1;
        }
    }

    /** The most a request or response head may hold; one longer is refused, not cut. */
    static final int MAX_HEAD = 1024 * 1024;

    /** How long one head may take to arrive in all, from its first byte, however steadily it trickles. */
    static volatile long headDeadlineMs = 120_000;

    /**
     * Whether the client asked for its connection to end after this exchange: "Connection: close" (or "Proxy-Connection: close"),
     * or HTTP/1.0 without a keep-alive. A client that reads to the end of the stream waits for that end, and the connection and its
     * thread are held until the idle timeout otherwise. Read before the proxy edits the request's connection headers.
     */
    static boolean clientEndsConnection(HttpMessage request) {
        String direct = request.header("Connection");
        String viaProxy = request.header("Proxy-Connection");
        java.util.Set<String> asked = new java.util.HashSet<>();
        for (String field : new String[] { direct, viaProxy }) {
            if (field == null) continue;
            for (String token : field.toLowerCase(Locale.ROOT).split(",")) asked.add(token.trim());
        }
        if (asked.contains("close")) return true;
        return request.startLine().trim().endsWith("HTTP/1.0") && !asked.contains("keep-alive");
    }

    /**
     * Whether the browser's connection may carry another exchange after this
     * response. It may when the response's end is marked by its own bytes and
     * neither side asked to close.
     */
    static boolean keepConnectionAfter(HttpMessage request, HttpMessage response) {
        String conn = response.header("Connection");
        boolean serverCloses = conn != null && conn.toLowerCase(Locale.ROOT).contains("close");
        return hasBodyFraming(request, response) && !serverCloses;
    }

    /**
     * Whether the response's end is marked by its own bytes: a Content-Length, a
     * chunked body, or a status and method that carry no body at all. When it is
     * not, only the connection closing ends it.
     */
    static boolean hasBodyFraming(HttpMessage request, HttpMessage response) {
        int status = response.statusCode();
        if ("HEAD".equalsIgnoreCase(request.method())) return true;
        if (status == 204 || status == 304 || (status >= 100 && status < 200)) return true;
        return response.header("Content-Length") != null || response.header("Transfer-Encoding") != null;
    }

    /**
     * A response whose body was cut at the limit: the head, what was kept as one chunk, and no last chunk, and then the connection is
     * closed by the caller. A body that ended short under its Content-Length, or under a length made to fit, would be taken by the browser
     * for the whole file (HTTP/2) or waited for (HTTP/1.1); a chunked body that is not finished is an error to both.
     */
    static void writeCutResponse(OutputStream out, HttpMessage response) throws IOException {
        byte[] kept = response.body();
        HttpMessage head = response.copy();
        head.setBody(new byte[0]);
        head.removeHeader("Content-Length");
        head.setHeader("Transfer-Encoding", "chunked");
        head.setHeader("Connection", "close");
        out.write(head.raw());
        if (kept.length > 0) {
            out.write(Bytes.bytes(Integer.toHexString(kept.length) + "\r\n"));
            out.write(kept);
            out.write(Bytes.bytes("\r\n"));
        }
        out.flush();
    }

    /** Whether the response about to be handed on is still the server's own cut one, and not one a rule or an edit has put in its place. */
    static boolean stillCut(boolean cutByServer, HttpMessage fromServer, HttpMessage handedOn) {
        return cutByServer && Arrays.equals(fromServer.body(), handedOn.body());
    }

    /** The hosts whose cut responses have been reported, so a page with many large resources raises one alert, not one for each. */
    private final Set<String> cutReported = ConcurrentHashMap.newKeySet();

    /** A head longer than {@link #MAX_HEAD}. */
    static final class HeadTooLarge extends IOException {
        HeadTooLarge() { super("the head is longer than " + MAX_HEAD + " bytes"); }
    }

    /** Refuse a request whose head is too long: say so and let the connection close. */
    private static void refuseHead(OutputStream out) {
        try {
            out.write(Bytes.bytes("HTTP/1.1 431 Request Header Fields Too Large\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
            out.flush();
        } catch (IOException ignored) { /* the client has gone */ }
    }

    /**
     * Read the request line of a plain connection, so the caller can decide
     * whether the rest may be buffered. It stops at the line feed that ends
     * the request line (blank lines a client sends before it are kept and
     * read past), and never holds more than a request line needs, so no body
     * or next request is consumed here.
     */
    static byte[] readStartLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        boolean text = false;
        int b;
        try {
            while ((b = in.read()) >= 0) {
                line.write(b);
                if (b != 10 && b != 13) text = true;
                if ((b == 10 && text) || line.size() >= 8192) break;
            }
        } catch (SocketTimeoutException idle) {
            // An idle kept connection: whatever did not arrive is no request.
        }
        return line.toByteArray();
    }

    /** Whether a request line, after any blank lines before it, is the CONNECT whose tunnel must not read ahead. */
    static boolean isConnect(byte[] startLine) {
        String line = new String(startLine, java.nio.charset.StandardCharsets.ISO_8859_1).replaceFirst("^[\\r\\n]+", "");
        return line.regionMatches(true, 0, "CONNECT ", 0, 8);
    }

    /** A body whose sender went away before it was whole, with what had come. */
    static final class CutShort extends java.io.EOFException {
        final byte[] got;
        CutShort(String why, byte[] got) { super(why); this.got = got; }
    }

    /** True when a head read from a client ends at its blank line, so it came whole. */
    static boolean headIsWhole(byte[] head) {
        int n = head.length;
        return n >= 2 && head[n - 1] == '\n' && (head[n - 2] == '\n' || n >= 3 && head[n - 2] == '\r' && head[n - 3] == '\n');
    }

    static byte[] readHead(InputStream in) throws IOException {
        // An overall deadline on top of the socket's idle timeout: the
        // timeout restarts on every byte, so a head trickled a byte at a
        // time just inside it would otherwise hold this connection and its
        // permit indefinitely. Past the deadline the head is abandoned,
        // exactly as when the idle timeout fires. The clock starts with the
        // first byte, so a kept connection waiting for its next request, or
        // a slow server thinking about its answer, is left to the idle timeout.
        long deadline = 0;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int consecutive = 0;
        while (true) {
            // Consult the clock only when nothing is waiting to be read: a
            // clock read per byte adds up over a large head. When bytes are
            // already buffered, the head is making progress and a read cannot
            // block, so the deadline is checked again as soon as the buffer
            // runs dry.
            if (deadline != 0 && in.available() == 0 && System.nanoTime() > deadline) return new byte[0];
            int b;
            try { b = in.read(); } catch (SocketTimeoutException e) { return new byte[0]; }
            if (b < 0) break;   // gone before the blank line: what came is returned as it came, and the request side tells it apart (headIsWhole)
            if (deadline == 0) deadline = System.nanoTime() + headDeadlineMs * 1_000_000L;
            buf.write(b);
            if (b == 10) {
                consecutive++;
                if (consecutive == 2) break;
            } else if (b != 13) {
                consecutive = 0;
            }
            if (buf.size() > MAX_HEAD) throw new HeadTooLarge();
        }
        return buf.toByteArray();
    }

    /** Read a request body framed by Content-Length or chunked encoding.
     *  A size claimed in the framing is never trusted for allocation: the
     *  body is streamed through a small buffer, so a bogus Content-Length or
     *  chunk header from a client costs nothing beyond the bytes that
     *  actually arrive. */
    static byte[] readBody(InputStream in, HttpMessage head) throws IOException {
        String te = head.header("Transfer-Encoding");
        if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
            HttpClient.CappedBody out = new HttpClient.CappedBody(HttpClient.bodyLimit());
            byte[] buf = new byte[8192];
            while (true) {
                String sz = HttpClient.readChunkLine(in);
                if (sz == null) throw new CutShort("request body ended before its last chunk", out.toByteArray());
                sz = sz.trim();
                int semi = sz.indexOf(';');
                if (semi >= 0) sz = sz.substring(0, semi);
                int n;
                try { n = Integer.parseInt(sz.trim(), 16); } catch (Exception e) { break; }
                if (n < 0) break;
                out.write(Bytes.bytes(Integer.toHexString(n) + "\r\n"));
                if (n == 0) {
                    // Read the whole trailer section: any field line after the
                    // last chunk and the blank line that ends it. Leaving them
                    // on the connection made the next request start in the
                    // middle of this one, and it was answered 502.
                    String trailer;
                    long trailerBytes = 0;
                    while ((trailer = HttpClient.readChunkLine(in)) != null && !trailer.trim().isEmpty()) {
                        // Bounded as a whole, as in HttpClient: a peer that never
                        // sends the blank line must not hold this connection.
                        trailerBytes += trailer.length();
                        if (trailerBytes > HttpClient.MAX_TRAILER_BYTES) {
                            throw new IOException("trailer section longer than " + HttpClient.MAX_TRAILER_BYTES + " bytes");
                        }
                        out.write(Bytes.bytes((trailer.endsWith("\r")
                                ? trailer.substring(0, trailer.length() - 1) : trailer) + "\r\n"));
                    }
                    out.write(Bytes.bytes("\r\n"));
                    break;
                }
                int remaining = n;
                while (remaining > 0) {
                    int k = in.read(buf, 0, Math.min(buf.length, remaining));
                    if (k < 0) throw new CutShort("request body ended inside a chunk", out.toByteArray());
                    out.write(buf, 0, k);
                    remaining -= k;
                }
                out.write(Bytes.bytes("\r\n"));
                in.read(); in.read();
            }
            return out.toByteArray();
        }
        String cl = head.header("Content-Length");
        if (cl == null) return new byte[0];
        int n;
        try { n = Integer.parseInt(cl.trim()); } catch (Exception e) { return new byte[0]; }
        if (n <= 0) return new byte[0];
        HttpClient.CappedBody out = new HttpClient.CappedBody(HttpClient.bodyLimit());
        byte[] buf = new byte[8192];
        int remaining = n;
        while (remaining > 0) {
            int k = in.read(buf, 0, Math.min(buf.length, remaining));
            if (k < 0) throw new CutShort("request body ended " + remaining + " bytes before its Content-Length", out.toByteArray());
            out.write(buf, 0, k);
            remaining -= k;
        }
        return out.toByteArray();
    }
}
