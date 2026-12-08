package opensuite.proxy;

import opensuite.core.Debug;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.core.WebSocketMessage;
import opensuite.core.WebSocketMessage.Direction;
import opensuite.core.WebSocketMessage.Op;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One upgraded WebSocket connection. It pumps frames both ways between the
 * browser and the upstream server, recording each into the suite's WebSocket
 * store, optionally pausing text/binary frames for interception, and letting the
 * tester inject new frames (the WebSocket equivalent of Repeater).
 */
public final class WebSocketConnection {

    private static final AtomicInteger IDS = new AtomicInteger();
    private static final List<WebSocketConnection> LIVE = new CopyOnWriteArrayList<>();
    private static final List<Runnable> LIVE_LISTENERS = new CopyOnWriteArrayList<>();

    /** Global toggle, driven by the WebSocket tool's intercept checkbox. */
    public static volatile boolean intercepting = false;
    /** Settings > Tools > Proxy > WebSocket interception rules. */
    public static volatile boolean interceptClientToServer = true, interceptServerToClient = true, interceptInScopeOnly = false;
    /** Says whether a host is in the target scope, for "Only intercept in-scope messages". */
    public static volatile java.util.function.Predicate<String> inScope;

    private boolean held(Direction dir) { return holds(dir == Direction.C2S, host()); }

    /** Whether a message in that direction, to or from that host, is one the interception rules stall. */
    static boolean holds(boolean clientToServer, String host) {
        if (clientToServer ? !interceptClientToServer : !interceptServerToClient) return false;
        if (!interceptInScopeOnly) return true;
        java.util.function.Predicate<String> test = inScope;
        try { return test == null || test.test(host); } catch (RuntimeException e) { return true; }
    }
    private static volatile WsInterceptor interceptor;

    public static List<WebSocketConnection> live()            { return LIVE; }
    /** Connections seen since the suite started, newest last, open or closed, for Repeater's "Select WebSocket". */
    public static List<WebSocketConnection> seen()            { return SEEN; }
    /** The next connection ID, so a connection Repeater opens itself is numbered with the proxy's. */
    public static int nextId()                                 { return IDS.incrementAndGet(); }
    private static final List<WebSocketConnection> SEEN = new CopyOnWriteArrayList<>();
    private static final int SEEN_LIMIT = 200;
    public static void setInterceptor(WsInterceptor i)        { interceptor = i; }
    public static void addLiveListener(Runnable r)            { LIVE_LISTENERS.add(r); }
    private static void liveChanged() { for (Runnable r : LIVE_LISTENERS) r.run(); }

    public final int id = IDS.incrementAndGet();
    /** When the connection was made. */
    public final long created = System.currentTimeMillis();
    public final HttpService service;
    private final SuiteContext ctx;
    private final OutputStream clientOut; // to the browser (frames unmasked)
    private final OutputStream serverOut; // to the upstream server (frames masked)
    private final List<MatchReplaceRule> rules; // WebSocket match and replace, shared with the proxy
    private volatile boolean open = true;

    public WebSocketConnection(SuiteContext ctx, opensuite.core.HttpService service,
                               OutputStream clientOut, OutputStream serverOut,
                               List<MatchReplaceRule> rules) {
        this.ctx = ctx;
        this.service = service;
        this.clientOut = clientOut;
        this.serverOut = serverOut;
        this.rules = rules;
    }

    @Override public String toString() { return "#" + id + " " + (service == null ? "" : service.host()); }

    /** The proxy listener port the browser connected through, for the history's Listener port column. */
    private volatile int listenerPort;
    public void setListenerPort(int port) { listenerPort = port; }
    public int listenerPort() { return listenerPort; }

    /** The address as the history shows it: http or https, the host, and the path without its query. */
    public String historyUrl() {
        String scheme = service != null && service.secure() ? "https" : "http";
        String host = service == null ? "" : service.host();
        int port = service == null ? 80 : service.port();
        int defaultPort = service != null && service.secure() ? 443 : 80;
        String target = handshake == null || handshake.requestTarget() == null || handshake.requestTarget().isBlank()
                ? "/" : handshake.requestTarget();
        int q = target.indexOf('?');
        if (q >= 0) target = target.substring(0, q);
        return scheme + "://" + host + (port == defaultPort ? "" : ":" + port) + target;
    }

    /** The full address with its query, as the Intercept queue shows it. */
    public String fullUrl() {
        String scheme = service != null && service.secure() ? "https" : "http";
        String host = service == null ? "" : service.host();
        int port = service == null ? 80 : service.port();
        int defaultPort = service != null && service.secure() ? 443 : 80;
        String target = handshake == null || handshake.requestTarget() == null || handshake.requestTarget().isBlank()
                ? "/" : handshake.requestTarget();
        return scheme + "://" + host + (port == defaultPort ? "" : ":" + port) + target;
    }

    /** A message on this connection, marked with where it travelled. */
    private WebSocketMessage message(Direction dir, Op op, byte[] payload, boolean edited) {
        return new WebSocketMessage(id, host(), dir, op, payload, edited)
                .from(historyUrl(), service != null && service.secure(), listenerPort);
    }

    /** Relay until either side closes. Blocks the calling thread on the C2S pump. */
    public void run(InputStream clientIn, InputStream serverIn) {
        LIVE.add(this);
        SEEN.add(this);
        while (SEEN.size() > SEEN_LIMIT) SEEN.remove(0);
        liveChanged();
        Thread s2c = new Thread(() -> {
            try { pump(serverIn, Direction.S2C); }
            catch (RuntimeException e) {
                // Normally the IOException path in pump() ends a relay; a
                // runtime failure would otherwise vanish and look like a
                // silently dead direction.
                Debug.error("websocket s2c relay failed for " + service, e);
            }
            finally { serverGone(); }
        }, "ws-s2c-" + id);
        s2c.setDaemon(true);
        s2c.start();
        try {
            pump(clientIn, Direction.C2S); // this thread handles client-to-server
        } finally {
            // Every exit path lands here: a runtime failure in the pump must
            // not leave a stale "live" entry in the WebSockets panel.
            open = false;
            clientDone.countDown();
            try { s2c.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            LIVE.remove(this);
            liveChanged();
        }
    }

    /** The browser's end of the connection, closed once the server's end is gone. */
    private volatile java.io.Closeable clientSide;
    public void setClientSide(java.io.Closeable c) { clientSide = c; }
    private final java.util.concurrent.CountDownLatch clientDone = new java.util.concurrent.CountDownLatch(1);

    /**
     * The server's end has closed. The browser learns of that only when its own
     * connection ends: left alone, the client-to-server pump waits on a browser
     * that has no reason to speak, the relay thread never returns, and the
     * connection stays listed as live. A Close frame the server sent is
     * answered by the browser at once, so it is given a moment to do so first.
     */
    private void serverGone() {
        try { if (clientDone.await(2, java.util.concurrent.TimeUnit.SECONDS)) return; }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        java.io.Closeable c = clientSide;
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }

    private void pump(InputStream in, Direction dir) {
        try {
            while (open) {
                WebSocketFrame f = WebSocketFrame.read(in);
                if (f == null) break;
                Op op = WebSocketMessage.opFrom(f.opcode);
                byte[] payload = f.payload;
                boolean edited = false;

                // Match and replace runs on whole text messages only (a single
                // unfragmented frame), before interception sees them.
                if (f.fin && op == Op.TEXT && rules != null && !rules.isEmpty()) {
                    String text = new String(payload, StandardCharsets.UTF_8);
                    String replaced = MatchReplaceRule.applyAllWs(rules, text, dir == Direction.C2S);
                    if (!replaced.equals(text)) {
                        payload = replaced.getBytes(StandardCharsets.UTF_8);
                        edited = true;
                    }
                }

                if (intercepting && interceptor != null && (op == Op.TEXT || op == Op.BINARY) && held(dir)) {
                    WebSocketMessage probe = message(dir, op, payload, false);
                    WsInterceptor.Decision d = interceptor.intercept(probe);
                    if (d != null && d.drop) continue; // drop: do not forward or log
                    if (d != null && d.payload != null && !Arrays.equals(d.payload, payload)) {
                        payload = d.payload;
                        edited = true;
                    }
                }

                ctx.wsStore().add(message(dir, op, payload, edited));
                OutputStream target = dir == Direction.C2S ? serverOut : clientOut;
                byte[] out = WebSocketFrame.encode(f.fin, f.opcode, payload, dir == Direction.C2S);
                synchronized (target) { target.write(out); target.flush(); }
                if (op == Op.CLOSE) break;
            }
        } catch (IOException ignored) {
        } finally {
            open = false;
        }
    }

    /** Inject a new text frame towards the server, as if the client sent it. */
    public void sendTextToServer(String text) throws IOException {
        sendToServer(1, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Whether the relay is still open. */
    public boolean isOpen() { return open; }

    /** The upgrade request that created this connection, for Send to Repeater; empty if unknown. */
    public HttpMessage handshakeRequest() { return handshake; }

    /** The ws:// or wss:// URL of this connection. */
    public String webSocketUrl() {
        String scheme = service != null && service.secure() ? "wss" : "ws";
        String host = service == null ? "" : service.host();
        int port = service == null ? 80 : service.port();
        int defaultPort = service != null && service.secure() ? 443 : 80;
        String target = handshake == null || handshake.requestTarget() == null || handshake.requestTarget().isBlank()
                ? "/" : handshake.requestTarget();
        return scheme + "://" + host + (port == defaultPort ? "" : ":" + port) + target;
    }

    /** Record the handshake request this connection was created with. */
    public void setHandshakeRequest(HttpMessage request) { this.handshake = request; }

    private volatile HttpMessage handshake;

    /** Inject a frame towards the upstream server (masked, as a client sends it). */
    public void sendToServer(int opcode, byte[] payload) throws IOException {
        sendToServer(opcode, payload, true);
    }

    /** Inject a frame towards the upstream server. */
    public void sendToServer(int opcode, byte[] payload, boolean fin) throws IOException {
        OutputStream target = serverOut;
        if (target == null || !open) throw new IOException("the connection is not open");
        byte[] p = payload == null ? new byte[0] : payload;
        synchronized (target) { target.write(WebSocketFrame.encode(fin, opcode, p, true)); target.flush(); }
        Op op = WebSocketMessage.opFrom(opcode);
        if (op == Op.TEXT || op == Op.BINARY) ctx.wsStore().add(message(Direction.C2S, op, p, true));
    }

    /** Inject a frame towards the client (unmasked, as a server sends it). */
    public void sendToClient(int opcode, byte[] payload) throws IOException {
        sendToClient(opcode, payload, true);
    }

    /** Inject a frame towards the client. */
    public void sendToClient(int opcode, byte[] payload, boolean fin) throws IOException {
        OutputStream target = clientOut;
        if (target == null || !open) throw new IOException("the connection is not open");
        byte[] p = payload == null ? new byte[0] : payload;
        synchronized (target) { target.write(WebSocketFrame.encode(fin, opcode, p, false)); target.flush(); }
        Op op = WebSocketMessage.opFrom(opcode);
        if (op == Op.TEXT || op == Op.BINARY) ctx.wsStore().add(message(Direction.S2C, op, p, true));
    }

    private String host() { return service == null ? "" : service.host(); }
}
