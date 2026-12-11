package opensuite.testkit;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;

/**
 * An HTTP/1.1 server that behaves the ways real ones do, for tests of what sits between a client and a server: it keeps
 * connections or closes them (announced or silently, after a count or after being idle), answers with a length, in chunks, or
 * up to the close, with no body at all (HEAD, 204, 304), or half a body and then nothing. It counts connections and requests
 * and lists each request it saw, so that a test can say exactly what reached it and how often.
 *
 * <p>Paths choose a behaviour: {@code /echo/...} answers with the request line, a blank line and the request's body;
 * {@code /chunked/...} the same in chunks; {@code /bytes/N} N bytes of "a"; {@code /gated/N}, {@code /gatedchunked/N}, {@code /gatedclose/N}
 * and {@code /gateddie/N} an N-byte body in two halves with the {@link #gate} between them (the last ends the connection with a reset instead of sending the second half); {@code /close/...} up to the close, with no length; {@code /204}, {@code /304};
 * {@code /stall} sends half of a body it promised and holds the connection; {@code /reset} closes without a word; anything else
 * answers {@code ok}.
 */
public final class FakeOrigin implements AutoCloseable {
    private final ServerSocket server;
    public final AtomicInteger connections = new AtomicInteger(), requests = new AtomicInteger();
    /** Each request's line (method and target), in the order they arrived. */
    public final List<String> seen = new CopyOnWriteArrayList<>();

    /** Close a connection after this many responses; 0 never. */
    public volatile int maxPerConnection;
    /** Whether the close is announced ("Connection: close") or silent. */
    public volatile boolean announceClose = true;
    /** Close a connection silently when it has been idle this long; 0 never. */
    public volatile int idleCloseMs;
    /** Think time before every answer. */
    public volatile int delayMs;
    /** Held by the {@code /gated...} paths between the two halves of a body, until the test counts it down; null does not wait. */
    public volatile java.util.concurrent.CountDownLatch gate;
    /** Whether responses carry "Keep-Alive: timeout=N, max=M" with these values; 0 says nothing. */
    public volatile int keepAliveTimeoutSeconds, keepAliveMax;

    public FakeOrigin() throws Exception {
        server = new ServerSocket(0, 128, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Socket s = server.accept();
                    connections.incrementAndGet();
                    Thread h = new Thread(() -> serve(s), "fake-origin-connection");
                    h.setDaemon(true);
                    h.start();
                }
            } catch (Exception ignored) { /* closed */ }
        }, "fake-origin");
        t.setDaemon(true);
        t.start();
    }

    public int port() { return server.getLocalPort(); }

    public void resetCounters() { connections.set(0); requests.set(0); seen.clear(); }

    private void serve(Socket s) {
        try (s) {
            s.setTcpNoDelay(true);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            int served = 0;
            while (true) {
                s.setSoTimeout(idleCloseMs > 0 ? idleCloseMs : 30_000);
                String head;
                try { head = readHead(in); } catch (java.net.SocketTimeoutException idle) { return; }   // idle too long: gone, silently
                if (head == null) return;
                String line = head.substring(0, head.indexOf('\r'));
                String[] part = line.split(" ");
                String method = part[0], path = part[1];
                int len = 0;
                int at = head.toLowerCase().indexOf("content-length:");
                if (at >= 0) len = Integer.parseInt(head.substring(at + 15, head.indexOf('\r', at)).trim());
                String body = new String(in.readNBytes(len), StandardCharsets.ISO_8859_1);
                requests.incrementAndGet();
                seen.add(method + " " + path);
                if (delayMs > 0) Thread.sleep(delayMs);
                if (path.startsWith("/reset")) { s.setSoLinger(true, 0); return; }
                if (path.startsWith("/status/")) {   // an answer with that status and a body of its own
                    int code = Integer.parseInt(path.substring(8));
                    byte[] bodyBytes = ("status " + code).getBytes(StandardCharsets.ISO_8859_1);
                    out.write(("HTTP/1.1 " + code + " X\r\nContent-Length: " + bodyBytes.length + "\r\nConnection: keep-alive\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.write(bodyBytes);
                    out.flush();
                    served++;
                    continue;
                }
                if (path.startsWith("/gated")) {   // a body in two halves with a wait between them, for tests of what passes through while it is still coming
                    String kind = path.substring(1, path.indexOf('/', 1));
                    int n = Integer.parseInt(path.substring(path.indexOf('/', 1) + 1));
                    byte[] all = pattern(n);
                    int half = n / 2;
                    String base = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n";
                    if (kind.equals("gatedchunked")) {
                        out.write((base + "Transfer-Encoding: chunked\r\n\r\n" + Integer.toHexString(half) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                        out.write(all, 0, half);
                        out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
                        out.flush();
                        waitForGate();
                        out.write((Integer.toHexString(n - half) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                        out.write(all, half, n - half);
                        out.write("\r\n0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                        out.flush();
                        served++;
                        continue;
                    }
                    boolean closes = kind.equals("gatedclose");
                    out.write((base + (closes ? "" : "Content-Length: " + n + "\r\nConnection: keep-alive\r\n") + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.write(all, 0, half);
                    out.flush();
                    waitForGate();
                    if (kind.equals("gateddie")) { s.setSoLinger(true, 0); return; }
                    out.write(all, half, n - half);
                    out.flush();
                    if (closes) return;
                    served++;
                    continue;
                }
                served++;
                boolean closeNow = maxPerConnection > 0 && served >= maxPerConnection;
                String conn = closeNow && announceClose ? "Connection: close\r\n" : "Connection: keep-alive\r\n";
                if (keepAliveTimeoutSeconds > 0) conn += "Keep-Alive: timeout=" + keepAliveTimeoutSeconds + (keepAliveMax > 0 ? ", max=" + keepAliveMax : "") + "\r\n";
                boolean head1 = method.equals("HEAD");
                String payload = path.startsWith("/echo") || path.startsWith("/chunked") || path.startsWith("/close") ? line + "\r\n\r\n" + body
                        : path.startsWith("/bytes/") ? "a".repeat(Integer.parseInt(path.substring(7))) : "ok";
                byte[] bytes = payload.getBytes(StandardCharsets.ISO_8859_1);
                if (path.equals("/204")) out.write(("HTTP/1.1 204 No Content\r\n" + conn + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                else if (path.equals("/304")) out.write(("HTTP/1.1 304 Not Modified\r\n" + conn + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                else if (path.startsWith("/chunked") && !head1) {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n" + conn + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    for (int i = 0; i < bytes.length; i += 7) {
                        int n = Math.min(7, bytes.length - i);
                        out.write((Integer.toHexString(n) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                        out.write(bytes, i, n);
                        out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
                        out.flush();
                    }
                    out.write("0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                } else if (path.startsWith("/close") && !head1) {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));   // no length, no word of closing: only the close ends it
                    out.write(bytes);
                    out.flush();
                    return;
                } else if (path.startsWith("/extra")) {
                    // An answer followed by a second one nobody asked for, as a server out of step with its client sends.
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " + bytes.length + "\r\n" + conn + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.write(bytes);
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\nunasked!".getBytes(StandardCharsets.ISO_8859_1));
                } else if (path.equals("/stall")) {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 100\r\n" + conn + "\r\n" + "x".repeat(40)).getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    Thread.sleep(20_000);
                    return;
                } else {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " + bytes.length + "\r\n" + conn + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    if (!head1) out.write(bytes);
                }
                out.flush();
                if (closeNow) return;
            }
        } catch (Exception ignored) { /* the client left */ }
    }

    /** The bytes the {@code /gated} paths send: byte i is a letter by its place, so a reader can tell any byte out of place. */
    public static byte[] pattern(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) ('a' + (i % 26));
        return b;
    }

    private void waitForGate() throws InterruptedException {
        java.util.concurrent.CountDownLatch g = gate;
        if (g != null) g.await(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c, state = 0;
        while ((c = in.read()) >= 0) {
            b.write(c);
            state = (c == '\r' && (state == 0 || state == 2)) ? state + 1 : (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) return b.toString(StandardCharsets.ISO_8859_1);
            if (b.size() > 65536) return null;
        }
        return null;
    }

    @Override public void close() throws Exception { server.close(); }
}
