package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.core.LogEntry;
import osertsuite.proxy.h2.H2Peer;
import osertsuite.testkit.Cases;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A browser speaking HTTP/2 through the proxy, end to end: the proxy offers h2 in the handshake, takes the
 * request through the same handling as HTTP/1.1 (history, interception), sends it to a server over TLS,
 * and hands the answer back on the stream.
 */
public final class ProxyHttp2Test {

    /** One browser connection through the proxy: a CONNECT, then TLS. */
    private static final class Browser implements AutoCloseable {
        final Socket socket;
        final SSLSocket tls;

        Browser(ProxyRig rig, int originPort, String... protocols) throws Exception {
            socket = new Socket();
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), rig.port), 5000);
            socket.setSoTimeout(15_000);
            String connect = "CONNECT localhost:" + originPort + " HTTP/1.1\r\nHost: localhost:" + originPort + "\r\n\r\n";
            socket.getOutputStream().write(connect.getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();
            String answer = head(socket.getInputStream());
            Expect.isTrue(answer != null && answer.startsWith("HTTP/1.1 200"), "the tunnel opens: " + answer);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) { }
                public void checkServerTrusted(X509Certificate[] c, String a) { }
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            tls = (SSLSocket) ctx.getSocketFactory().createSocket(socket, "localhost", originPort, true);
            SSLParameters p = tls.getSSLParameters();
            p.setApplicationProtocols(protocols);
            tls.setSSLParameters(p);
            tls.startHandshake();
        }

        H2Peer peer() throws Exception {
            H2Peer peer = new H2Peer(tls.getInputStream(), tls.getOutputStream());
            peer.handshake();
            return peer;
        }

        String protocol() { return tls.getApplicationProtocol(); }

        @Override public void close() throws Exception { socket.close(); }
    }

    private static String head(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) return sb.toString();
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static TlsOrigin origin() throws Exception {
        Path dir = Files.createTempDirectory("osertsuite-h2-origin-ca");
        dir.toFile().deleteOnExit();
        return new TlsOrigin(new CertificateAuthority(dir).contextFor("localhost"));
    }

    /** Hands the connection's window back as DATA arrives, as a browser does. */
    private static java.util.function.BiConsumer<Integer, Integer> refill(H2Peer peer) {
        return (stream, n) -> {
            try {
                peer.windowUpdate(0, n);
                peer.windowUpdate(stream, n);
            } catch (IOException e) { throw new RuntimeException(e); }
        };
    }

    private static String authority(TlsOrigin o) { return "localhost:" + o.port(); }

    public void run() {
        Harness.suite("proxy http/2");

        Cases.test("the listener offers h2 and a browser that asks for it gets it; one that does not ask, or a listener with it off, stays on HTTP/1.1", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin()) {
                try (Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                    Expect.equal(b.protocol(), "h2", "offered both, h2 chosen");
                }
                try (Browser b = new Browser(rig, o.port(), "http/1.1")) {
                    Expect.equal(b.protocol(), "http/1.1", "asked only for HTTP/1.1");
                }
                rig.server.listeners().get(0).http2 = false;
                try (Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                    Expect.isTrue(b.protocol() == null || b.protocol().isEmpty(), "with HTTP/2 off, no protocol is negotiated: " + b.protocol());
                }
            }
        });

        Cases.test("HTTP/1.1 inside the tunnel still works after the change, with or without h2 on the listener", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin()) {
                for (boolean h2 : new boolean[]{true, false}) {
                    rig.server.listeners().get(0).http2 = h2;
                    try (Browser b = new Browser(rig, o.port(), "http/1.1")) {
                        OutputStream out = b.tls.getOutputStream();
                        out.write(("GET /h1 HTTP/1.1\r\nHost: " + authority(o) + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                        out.flush();
                        String h = head(b.tls.getInputStream());
                        Expect.isTrue(h != null && h.startsWith("HTTP/1.1 200"), "answered with h2 " + (h2 ? "on" : "off") + ": " + h);
                    }
                }
            }
        });

        Cases.test("a GET over h2 reaches the server as HTTP/1.1, is answered on its stream, and is in the history", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/page?x=1&y=%C3%A9", authority(o), "accept", "text/html", "cookie", "a=1", "cookie", "b=2"));
                H2Peer.Answer a = peer.await(1, refill(peer));
                Expect.equal(a.status, 200, "status");
                Expect.equal(a.header("content-type"), "text/plain", "a field of the server's answer");
                List<String> cookies = new ArrayList<>();
                for (String[] f : a.fields) if (f[0].equals("set-cookie")) cookies.add(f[1]);
                Expect.equal(cookies, List.of("a=1", "b=2"), "both Set-Cookie fields, separately");
                Expect.isTrue(a.text().startsWith("GET /page?x=1&y=%C3%A9 HTTP/1.1\r\nHost: " + authority(o) + "\r\n"), "the server saw HTTP/1.1: " + a.text());
                Expect.isTrue(a.text().contains("Cookie: a=1; b=2\r\n"), "the cookies joined, as HTTP/1.1 wants them");
                Expect.isTrue(rig.awaitLogged(1), "in the history");
                LogEntry e = rig.ctx.store().get(0);
                Expect.equal(e.service().host(), "localhost", "host");
                Expect.isTrue(e.service().secure(), "over TLS");
                Expect.equal(e.response().statusCode(), 200, "the response is recorded");
            }
        });

        Cases.test("a POST body goes through whole, in several frames, and comes back", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                byte[] body = "name=café&x=".getBytes(StandardCharsets.UTF_8);
                byte[] big = new byte[body.length + 50_000];
                System.arraycopy(body, 0, big, 0, body.length);
                java.util.Arrays.fill(big, body.length, big.length, (byte) 'p');
                peer.open(1, H2Peer.request("POST", "/post", authority(o), "content-type", "application/x-www-form-urlencoded"), big, 16384, 0);
                H2Peer.Answer a = peer.await(1, refill(peer));
                Expect.equal(a.status, 200, "status");
                Expect.isTrue(a.text().contains("Content-Length: " + big.length + "\r\n"), "the length announced");
                Expect.isTrue(a.text().endsWith(new String(big, StandardCharsets.ISO_8859_1)), "the body, byte for byte");
            }
        });

        Cases.test("a large answer crosses the flow-control windows and arrives whole", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/big", authority(o)));
                H2Peer.Answer a = peer.await(1, refill(peer));
                Expect.equal(a.body.size(), 200_000, "every byte");
                Expect.equal(a.text(), "b".repeat(200_000), "and the right ones");
            }
        });

        Cases.test("an answer cut at the body limit is not handed on as a whole one: the browser's stream is reset, not ended", () -> {
            HttpClient.closeIdle();
            long before = HttpClient.bodyLimitBytes;
            HttpClient.bodyLimitBytes = 1 << 20;
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                int stream = 1;
                for (String path : new String[] { "/huge", "/huge-chunked" }) {
                    peer.open(stream, H2Peer.request("GET", path, authority(o)));
                    H2Peer.Answer a = peer.await(stream, refill(peer));
                    Expect.isTrue(a.resetCode >= 0, path + ": the stream was reset, not ended as if complete (ended=" + a.ended + ", body " + a.body.size() + ")");
                    Expect.isTrue(a.body.size() < 3_000_000, path + ": and no pretence of the whole body");
                    stream += 2;
                }
                // The connection is still good for the next request.
                peer.open(stream, H2Peer.request("GET", "/big", authority(o)));
                H2Peer.Answer next = peer.await(stream, refill(peer));
                Expect.equal(next.body.size(), 200_000, "the next request on the connection is answered whole");
            } finally {
                HttpClient.bodyLimitBytes = before;
            }
        });

        Cases.test("a chunked answer, an empty one and a HEAD are each carried in HTTP/2's own framing", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/chunked", authority(o)));
                H2Peer.Answer chunked = peer.await(1, refill(peer));
                Expect.equal(chunked.text(), "hello world", "the chunks joined");
                Expect.isNull(chunked.header("transfer-encoding"), "no HTTP/1.1 framing left");
                Expect.equal(chunked.header("content-length"), "11", "a length in its place");
                peer.open(3, H2Peer.request("GET", "/empty", authority(o)));
                H2Peer.Answer empty = peer.await(3);
                Expect.equal(empty.status, 204, "204");
                Expect.equal(empty.body.size(), 0, "no body");
                peer.open(5, H2Peer.request("HEAD", "/head", authority(o)));
                H2Peer.Answer head = peer.await(5);
                Expect.equal(head.status, 200, "HEAD");
                Expect.equal(head.body.size(), 0, "no body");
            }
        });

        Cases.test("many streams at once on one connection are each answered with their own request", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                int n = 24;
                for (int i = 0; i < n; i++) peer.open(1 + 2 * i, H2Peer.request("GET", "/many/" + i, authority(o)));
                List<String> seen = new ArrayList<>();
                // The answers come in whatever order they finish; each stream is read in turn and holds its own.
                for (int i = 0; i < n; i++) {
                    H2Peer.Answer a = peer.await(1 + 2 * i, refill(peer));
                    Expect.equal(a.status, 200, "stream " + (1 + 2 * i));
                    Expect.isTrue(a.text().startsWith("GET /many/" + i + " HTTP/1.1"), "the answer to request " + i + ": " + a.text());
                    seen.add(a.text());
                }
                Expect.equal(seen.size(), n, "all answered");
                Expect.isTrue(rig.awaitLogged(n), "all in the history");
            }
        });

        Cases.test("a request held for interception does not hold the connection's other streams, and its edit reaches the server", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                CountDownLatch held = new CountDownLatch(1);
                rig.server.requestRules.clear();
                rig.server.requestRules.add(new ProxyRule(true, "or", "URL", "matches", ".*/hold.*"));
                rig.server.interceptQueue().setPresenter(h -> { if (!h.isEmpty()) held.countDown(); });
                rig.server.interceptingEnabled = true;
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/hold", authority(o)));
                Expect.isTrue(held.await(10, TimeUnit.SECONDS), "held by the intercept");
                peer.open(3, H2Peer.request("GET", "/free", authority(o)));
                Expect.equal(peer.await(3, refill(peer)).status, 200, "the other stream passes while the first is held");
                InterceptQueue.Pending p = rig.server.interceptQueue().current();
                Expect.notNull(p, "one request is held");
                Expect.isTrue(p.message.startLine().startsWith("GET /hold HTTP/1.1"), "shown to the user as HTTP/1.1: " + p.message.startLine());
                String edited = new String(p.message.raw(), StandardCharsets.ISO_8859_1).replace("GET /hold ", "GET /held-and-edited ");
                p.resolve(InterceptQueue.Action.FORWARD, edited.getBytes(StandardCharsets.ISO_8859_1));
                H2Peer.Answer a = peer.await(1, refill(peer));
                Expect.equal(a.status, 200, "forwarded");
                Expect.isTrue(a.text().startsWith("GET /held-and-edited HTTP/1.1"), "the server saw the edit: " + a.text());
            }
        });

        Cases.test("a request dropped at the intercept ends its stream with CANCEL and the connection goes on", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                CountDownLatch held = new CountDownLatch(1);
                rig.server.requestRules.clear();
                rig.server.requestRules.add(new ProxyRule(true, "or", "URL", "matches", ".*/hold.*"));
                rig.server.interceptQueue().setPresenter(h -> { if (!h.isEmpty()) held.countDown(); });
                rig.server.interceptingEnabled = true;
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/hold", authority(o)));
                Expect.isTrue(held.await(10, TimeUnit.SECONDS), "held");
                rig.server.interceptQueue().resolveAll(InterceptQueue.Action.DROP);
                Expect.equal(peer.await(1).resetCode, 8, "CANCEL");
                peer.open(3, H2Peer.request("GET", "/free", authority(o)));
                Expect.equal(peer.await(3, refill(peer)).status, 200, "the next request is answered");
                Expect.equal(o.heads.size(), 1, "the dropped one never reached the server");
            }
        });

        Cases.test("a server that cannot be reached is a 502 on the stream, not a broken connection", () -> {
            HttpClient.closeIdle();
            int closedPort;
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { closedPort = probe.getLocalPort(); }
            try (ProxyRig rig = new ProxyRig(); Browser b = new Browser(rig, closedPort, "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/", "localhost:" + closedPort));
                H2Peer.Answer a = peer.await(1, refill(peer));
                Expect.equal(a.status, 502, "bad gateway");
                Expect.isTrue(a.text().contains("OSERT Suite proxy error"), "the proxy's own page");
                peer.open(3, H2Peer.request("GET", "/", "localhost:" + closedPort));
                Expect.equal(peer.await(3, refill(peer)).status, 502, "and again on the same connection");
            }
        });

        Cases.test("a request goes to the server the tunnel was opened to, whatever its authority or path says", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/who", "elsewhere.test:9"));
                H2Peer.Answer a = peer.await(1, refill(peer));
                Expect.equal(a.status, 200, "answered by the tunnel's server");
                Expect.isTrue(a.text().contains("Host: elsewhere.test:9\r\n"), "with the authority as the Host the server is shown: " + a.text());
                peer.open(3, H2Peer.request("GET", "http://169.254.169.254/latest", authority(o)));
                Expect.equal(peer.await(3).resetCode, 1, "a path that names another server is refused");
                Expect.equal(o.heads.size(), 1, "only the first request was sent anywhere");
            }
        });

        Cases.test("a response edited at the intercept is sent with the length it now has", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                CountDownLatch held = new CountDownLatch(1);
                rig.server.interceptRequests = false;
                rig.server.interceptResponses = true;
                rig.server.responseRules.clear();
                rig.server.responseRules.add(new ProxyRule(true, "or", "URL", "matches", ".*/edit.*"));
                rig.server.interceptQueue().setPresenter(h -> { if (!h.isEmpty()) held.countDown(); });
                rig.server.interceptingEnabled = true;
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/edit", authority(o)));
                Expect.isTrue(held.await(10, TimeUnit.SECONDS), "the response is held");
                InterceptQueue.Pending p = rig.server.interceptQueue().current();
                String text = new String(p.message.raw(), StandardCharsets.ISO_8859_1);
                int at = text.indexOf("\r\n\r\n") + 4;
                // The body is made longer and the Content-Length left as the server wrote it.
                p.resolve(InterceptQueue.Action.FORWARD, (text.substring(0, at) + text.substring(at) + "-and-more").getBytes(StandardCharsets.ISO_8859_1));
                H2Peer.Answer a = peer.await(1, refill(peer));
                Expect.equal(a.status, 200, "answered");
                Expect.equal(a.header("content-length"), String.valueOf(a.body.size()), "the announced length is the length sent");
                Expect.isTrue(a.text().endsWith("-and-more"), "the edit is there");
            }
        });

        Cases.test("a request that breaks HTTP/2's rules is reset, not forwarded", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin(); Browser b = new Browser(rig, o.port(), "h2", "http/1.1")) {
                H2Peer peer = b.peer();
                peer.open(1, H2Peer.request("GET", "/ok HTTP/1.1 X-Injected: 1", authority(o)));
                Expect.equal(peer.await(1).resetCode, 1, "PROTOCOL_ERROR");
                peer.open(3, H2Peer.request("GET", "/ok", authority(o)));
                Expect.equal(peer.await(3, refill(peer)).status, 200, "the connection goes on");
                Expect.equal(o.heads.size(), 1, "only the good one reached the server");
            }
        });
    }
}
