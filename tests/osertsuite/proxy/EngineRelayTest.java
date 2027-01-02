package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.core.NetworkConfig;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.core.UpstreamProxy;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayOutputStream;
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
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The scan engine's way out: it answers only with its password, and every request it sends on goes with OSERT Suite's own
 * connection code, so a DNS override, an upstream proxy server and the rest of the network settings hold for the engine's traffic.
 */
public final class EngineRelayTest {

    /** A server that answers each request with the head it was sent, and notes it; over TLS when given a context. */
    private static final class Origin implements AutoCloseable {
        final ServerSocket server;
        final List<String> heads = new CopyOnWriteArrayList<>();

        Origin(SSLContext tls) throws Exception {
            server = tls == null ? new ServerSocket(0, 50, InetAddress.getLoopbackAddress())
                    : tls.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket s = server.accept();
                        Thread.startVirtualThread(() -> serve(s));
                    } catch (Exception e) { return; }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        private void serve(Socket s) {
            try (s) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();
                String head;
                while ((head = head(in)) != null) {
                    heads.add(head);
                    for (String line : head.split("\r\n")) {
                        if (line.toLowerCase().startsWith("content-length:")) in.readNBytes(Integer.parseInt(line.substring(15).trim()));
                    }
                    if (head.toLowerCase().contains("upgrade: websocket")) {
                        out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                        out.flush();
                        byte[] buf = new byte[1024];
                        int n;
                        while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); out.flush(); }
                        return;
                    }
                    byte[] body = head.getBytes(StandardCharsets.ISO_8859_1);
                    out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.write(body);
                    out.flush();
                }
            } catch (Exception ignored) { }
        }

        int port() { return server.getLocalPort(); }

        @Override public void close() throws Exception { server.close(); }
    }

    /** An upstream proxy that notes each request it is sent and answers it itself. */
    private static final class Upstream implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        final List<String> lines = new CopyOnWriteArrayList<>();

        Upstream() throws Exception {
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket s = server.accept();
                        Thread.startVirtualThread(() -> {
                            try (s) {
                                InputStream in = s.getInputStream();
                                OutputStream out = s.getOutputStream();
                                String head;
                                while ((head = head(in)) != null) {
                                    lines.add(head.substring(0, head.indexOf("\r\n")));
                                    if (head.startsWith("CONNECT ")) out.write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                                    else out.write("HTTP/1.1 200 OK\r\nContent-Length: 12\r\n\r\nvia-upstream".getBytes(StandardCharsets.ISO_8859_1));
                                    out.flush();
                                }
                            } catch (Exception ignored) { }
                        });
                    } catch (Exception e) { return; }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        int port() { return server.getLocalPort(); }

        @Override public void close() throws Exception { server.close(); }
    }

    private static String head(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) return sb.toString();
        }
        return null;
    }

    /** One line, without its CRLF. */
    private static String line(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
        }
        return sb.toString();
    }

    /** A response read off a connection: its head and its body by Content-Length. */
    private record Answer(String head, String body) {
        int status() { return Integer.parseInt(head.split(" ")[1]); }
    }

    private static Answer read(InputStream in) throws Exception {
        String h = head(in);
        if (h == null) return null;
        int length = 0;
        for (String line : h.split("\r\n")) if (line.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
        return new Answer(h, new String(in.readNBytes(length), StandardCharsets.ISO_8859_1));
    }

    private static String password(EngineRelay r) {
        return "Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString((r.user() + ":" + r.password()).getBytes(StandardCharsets.ISO_8859_1)) + "\r\n";
    }

    private static void write(Socket s, String text) throws Exception {
        s.getOutputStream().write(text.getBytes(StandardCharsets.ISO_8859_1));
        s.getOutputStream().flush();
    }

    private static Socket to(EngineRelay r) throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(r.host(), r.port()), 5000);
        s.setSoTimeout(15_000);
        return s;
    }

    private static EngineRelay relay() throws Exception {
        Path dir = Files.createTempDirectory("osertsuite-relay-ca");
        dir.toFile().deleteOnExit();
        return new EngineRelay(dir);
    }

    private static SSLSocket trustingClient(Socket over, String host, int port) throws Exception {
        TrustManager[] all = { new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) { }
            public void checkServerTrusted(X509Certificate[] c, String a) { }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        } };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, all, null);
        SSLSocket tls = (SSLSocket) ctx.getSocketFactory().createSocket(over, host, port, true);
        tls.startHandshake();
        return tls;
    }

    public void run() {
        Harness.suite("engine relay");

        Harness.test("a recorded request loses the relay's own password, and keeps a Proxy-Authorization the tester set", () -> {
            try {
                EngineRelay r = EngineRelay.shared();
                String own = "Basic " + java.util.Base64.getEncoder().encodeToString((r.user() + ":" + r.password()).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                String headers = "GET http://shop.test/ HTTP/1.1\r\nHost: shop.test\r\nProxy-Authorization: " + own + "\r\nAccept: */*\r\n\r\n";
                String cleaned = EngineRelay.withoutOwnCredential(headers);
                Expect.isFalse(cleaned.contains("Proxy-Authorization"), "the relay's own is gone: " + cleaned);
                Expect.isTrue(cleaned.contains("Host: shop.test\r\nAccept: */*\r\n\r\n"), "the rest as it was");
                String users = "GET / HTTP/1.1\r\nHost: shop.test\r\nProxy-Authorization: Basic dGVzdGVyOnNlY3JldA==\r\n\r\n";
                Expect.equal(EngineRelay.withoutOwnCredential(users), users, "the tester's own stays");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        Harness.test("without its password the relay sends nothing on, and asks for it on the same connection", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin(null)) {
                EngineRelay r = relay();
                try (Socket t = to(r)) {
                    write(t, "GET http://127.0.0.1:" + o.port() + "/x HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n\r\n");
                    Answer a = read(t.getInputStream());
                    Expect.equal(a.status(), 407, "asked for the password");
                    Expect.isTrue(a.head().contains("Proxy-Authenticate: Basic realm=\"" + EngineRelay.REALM + "\""), "by its realm: " + a.head());
                    Expect.equal(o.heads.size(), 0, "and nothing reached the server");
                    write(t, "GET http://127.0.0.1:" + o.port() + "/x HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\nProxy-Authorization: Basic d3Jvbmc6d3Jvbmc=\r\n\r\n");
                    Expect.equal(read(t.getInputStream()).status(), 407, "a wrong password is asked again");
                    write(t, "GET http://127.0.0.1:" + o.port() + "/x HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n" + password(r) + "\r\n");
                    Expect.equal(read(t.getInputStream()).status(), 200, "the right one goes through, on the same connection");
                    write(t, "GET http://127.0.0.1:" + o.port() + "/y HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n\r\n");
                    Expect.equal(read(t.getInputStream()).status(), 200, "and that connection, once it has given it, is not asked again");
                }
                try (Socket other = to(r)) {
                    write(other, "GET http://127.0.0.1:" + o.port() + "/z HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n\r\n");
                    Expect.equal(read(other.getInputStream()).status(), 407, "while a new connection is asked again");
                }
                Expect.equal(o.heads.size(), 2, "only the two requests the password covered reached the server");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a request goes on as the engine wrote it, without the proxy's headers, and its answer comes back as the server sent it", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin(null)) {
                EngineRelay r = relay();
                try (Socket t = to(r)) {
                    String host = "127.0.0.1:" + o.port();
                    write(t, "POST http://" + host + "/form?q=%27x%3C HTTP/1.1\r\nHost: " + host + "\r\nX-Scan: 1\r\nProxy-Connection: keep-alive\r\n" + password(r)
                            + "Content-Length: 5\r\n\r\na=b c");
                    Answer a = read(t.getInputStream());
                    Expect.equal(a.status(), 200, "answered");
                    Expect.isTrue(a.body().startsWith("POST /form?q=%27x%3C HTTP/1.1\r\n"), "the path alone on the request line: " + a.body());
                    Expect.isTrue(a.body().contains("X-Scan: 1\r\n"), "its own headers kept");
                    Expect.isFalse(a.body().toLowerCase().contains("proxy-authorization") || a.body().toLowerCase().contains("proxy-connection"), "the proxy's taken off");
                    write(t, "GET http://" + host + "/again HTTP/1.1\r\nHost: " + host + "\r\n" + password(r) + "\r\n");
                    Expect.isTrue(read(t.getInputStream()).body().startsWith("GET /again HTTP/1.1"), "a second request on the same connection");
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("with out-of-scope requests dropped, the engine still reaches its out-of-band server's own addresses, and nothing else out of scope", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin(null)) {
                EngineRelay r = relay();
                String host = "127.0.0.1:" + o.port();
                HttpClient.setGate((svc, request) -> "dropped: out of scope");
                EngineRelay.outOfBandServer(osertsuite.core.HttpService.parse("http://" + host));
                long before = EngineRelay.outOfBandAnswers();
                try (Socket t = to(r)) {
                    write(t, "GET http://" + host + "/poll?id=abc&secret=def HTTP/1.1\r\nHost: " + host + "\r\n" + password(r) + "\r\n");
                    Answer a = read(t.getInputStream());
                    Expect.isTrue(a != null && a.status() == 200 && a.body().startsWith("GET /poll?id=abc&secret=def HTTP/1.1"), "the poll went out");
                    Expect.equal(EngineRelay.outOfBandAnswers(), before + 1, "and its answer is counted");
                    Expect.equal(EngineRelay.outOfBandFault(), "", "no fault");
                }
                try (Socket t = to(r)) {
                    write(t, "GET http://" + host + "/elsewhere HTTP/1.1\r\nHost: " + host + "\r\n" + password(r) + "\r\n");
                    Expect.isNull(read(t.getInputStream()), "another address on that server is dropped as ever");
                    Expect.equal(o.heads.size(), 1, "the server saw the poll alone");
                }
                EngineRelay.outOfBandServer(null);
                try (Socket t = to(r)) {
                    write(t, "GET http://" + host + "/poll HTTP/1.1\r\nHost: " + host + "\r\n" + password(r) + "\r\n");
                    Expect.isNull(read(t.getInputStream()), "with no out-of-band server set, the same address is dropped");
                }
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { HttpClient.setGate(null); EngineRelay.outOfBandServer(null); }
        });

        Harness.test("a poll the out-of-band server does not answer well is remembered, with why", () -> {
            HttpClient.closeIdle();
            try {
                EngineRelay r = relay();
                int dead;
                try (ServerSocket none = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { dead = none.getLocalPort(); }
                String host = "127.0.0.1:" + dead;
                EngineRelay.outOfBandServer(osertsuite.core.HttpService.parse("http://" + host));
                long before = EngineRelay.outOfBandAnswers();
                try (Socket t = to(r)) {
                    write(t, "GET http://" + host + "/poll HTTP/1.1\r\nHost: " + host + "\r\n" + password(r) + "\r\n");
                    read(t.getInputStream());
                }
                Expect.equal(EngineRelay.outOfBandAnswers(), before, "not counted as an answer");
                Expect.isFalse(EngineRelay.outOfBandFault().isEmpty(), "the reason is kept");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { EngineRelay.outOfBandServer(null); }
        });

        Harness.test("an out-of-band server that no longer holds the registration has the engine register again, and not at every poll", () -> {
            HttpClient.closeIdle();
            com.sun.net.httpserver.HttpServer srv = null;
            long every = EngineRelay.forgottenEveryMs;
            try {
                srv = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                String[] says = { "{\"error\":\"could not get correlation-id from cache\"}" };
                srv.createContext("/poll", x -> { byte[] b = says[0].getBytes(); x.sendResponseHeaders(400, b.length); x.getResponseBody().write(b); x.close(); });
                srv.start();
                EngineRelay r = relay();
                String host = "127.0.0.1:" + srv.getAddress().getPort();
                EngineRelay.outOfBandServer(osertsuite.core.HttpService.parse("http://" + host));
                java.util.concurrent.atomic.AtomicInteger told = new java.util.concurrent.atomic.AtomicInteger();
                EngineRelay.whenOutOfBandForgotten(told::incrementAndGet);
                Runnable poll = () -> {
                    try (Socket t = to(r)) {
                        write(t, "GET http://" + host + "/poll?id=a&secret=b HTTP/1.1\r\nHost: " + host + "\r\n" + password(r) + "\r\n");
                        read(t.getInputStream());
                    } catch (Exception e) { throw new RuntimeException(e); }
                };
                EngineRelay.forgottenEveryMs = 0;
                says[0] = "{\"error\":\"no such client\"}";
                poll.run();
                Thread.sleep(200);
                Expect.equal(told.get(), 0, "a refusal of another kind is not that");
                says[0] = "{\"error\":\"could not get correlation-id from cache\"}";
                poll.run();
                for (long until = System.currentTimeMillis() + 5000; told.get() < 1 && System.currentTimeMillis() < until; ) Thread.sleep(20);
                Expect.equal(told.get(), 1, "the engine is told to register again");
                EngineRelay.forgottenEveryMs = 60_000;
                poll.run();
                poll.run();
                Thread.sleep(300);
                Expect.equal(told.get(), 1, "and not again at each poll that follows at once");
                EngineRelay.forgottenEveryMs = 0;
                poll.run();
                for (long until = System.currentTimeMillis() + 5000; told.get() < 2 && System.currentTimeMillis() < until; ) Thread.sleep(20);
                Expect.equal(told.get(), 2, "but again later, while the server still does not know it");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally {
                EngineRelay.whenOutOfBandForgotten(null);
                EngineRelay.forgottenEveryMs = every;
                EngineRelay.outOfBandServer(null);
                if (srv != null) srv.stop(0);
            }
        });

        Harness.test("a time the out-of-band server stopped answering and came back is remembered, from when to when", () -> {
            HttpClient.closeIdle();
            com.sun.net.httpserver.HttpServer back = null;
            try {
                EngineRelay r = relay();
                int port;
                try (ServerSocket none = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = none.getLocalPort(); }
                String host = "127.0.0.1:" + port;
                EngineRelay.outOfBandServer(osertsuite.core.HttpService.parse("http://" + host));
                long from = System.currentTimeMillis();
                try (Socket t = to(r)) {
                    write(t, "GET http://" + host + "/poll HTTP/1.1\r\nHost: " + host + "\r\n" + password(r) + "\r\n");
                    read(t.getInputStream());
                }
                Expect.isTrue(EngineRelay.outOfBandOutages(from).isEmpty(), "while it is still down, nothing is told yet");
                back = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", port), 0);
                back.createContext("/", x -> { byte[] b = "{}".getBytes(); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
                back.start();
                try (Socket t = to(r)) {
                    write(t, "GET http://" + host + "/poll HTTP/1.1\r\nHost: " + host + "\r\n" + password(r) + "\r\n");
                    read(t.getInputStream());
                }
                java.util.List<EngineRelay.Outage> gaps = EngineRelay.outOfBandOutages(from);
                Expect.equal(gaps.size(), 1, "back again: the silence is told");
                Expect.isTrue(gaps.get(0).from() >= from && gaps.get(0).to() >= gaps.get(0).from(), "from when to when");
                long later = System.currentTimeMillis() + 1;
                Thread.sleep(5);
                Expect.isTrue(EngineRelay.outOfBandOutages(later).isEmpty(), "and not to a scan that starts after its last unanswered request");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { if (back != null) back.stop(0); EngineRelay.outOfBandServer(null); }
        });

        Harness.test("a DNS override holds for the engine's traffic", () -> {
            HttpClient.closeIdle();
            Settings s = new SuiteContext().settings();
            try (Origin o = new Origin(null)) {
                s.set(NetworkConfig.DNS_OVERRIDES, "true\trelay-override.test\t127.0.0.1\n");
                EngineRelay r = relay();
                try (Socket t = to(r)) {
                    write(t, "GET http://relay-override.test:" + o.port() + "/o HTTP/1.1\r\nHost: relay-override.test:" + o.port() + "\r\n" + password(r) + "\r\n");
                    Answer a = read(t.getInputStream());
                    Expect.equal(a.status(), 200, "answered");
                    Expect.isTrue(a.body().startsWith("GET /o HTTP/1.1"), "by the server at the address the override gives");
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                s.remove(NetworkConfig.DNS_OVERRIDES);
            }
        });

        Harness.test("an upstream proxy server set for the host holds for the engine's traffic", () -> {
            HttpClient.closeIdle();
            SuiteContext ctx = new SuiteContext();
            try (Upstream up = new Upstream(); Origin o = new Origin(null)) {
                UpstreamProxy rule = new UpstreamProxy();
                rule.enabled = true; rule.type = UpstreamProxy.Type.HTTP; rule.host = "127.0.0.1"; rule.port = up.port(); rule.hostPattern = "relay-upstream.test";
                ctx.upstreamProxies().rules().add(rule);
                ctx.upstreamProxies().save();
                EngineRelay r = relay();
                try (Socket t = to(r)) {
                    write(t, "GET http://relay-upstream.test:" + o.port() + "/u HTTP/1.1\r\nHost: relay-upstream.test:" + o.port() + "\r\n" + password(r) + "\r\n");
                    Answer a = read(t.getInputStream());
                    Expect.equal(a.body(), "via-upstream", "answered through the upstream proxy");
                    Expect.equal(up.lines.get(0), "CONNECT relay-upstream.test:" + o.port() + " HTTP/1.1", "which was asked for that server");
                    Expect.equal(o.heads.size(), 0, "and nothing went straight to it");
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                ctx.upstreamProxies().rules().clear();
                ctx.upstreamProxies().save();
                ctx.settings().remove("upstream.proxies");
            }
        });

        Harness.test("CONNECT: the engine's TLS ends at the relay, and the request inside goes to the server over TLS OSERT Suite makes", () -> {
            HttpClient.closeIdle();
            try {
                Path dir = Files.createTempDirectory("osertsuite-origin-ca");
                dir.toFile().deleteOnExit();
                try (Origin o = new Origin(new CertificateAuthority(dir).contextFor("localhost"))) {
                    EngineRelay r = relay();
                    try (Socket t = to(r)) {
                        write(t, "CONNECT localhost:" + o.port() + " HTTP/1.1\r\nHost: localhost:" + o.port() + "\r\n" + password(r) + "\r\n");
                        Answer ok = read(t.getInputStream());
                        Expect.equal(ok.status(), 200, "the tunnel is opened");
                        SSLSocket tls = trustingClient(t, "localhost", o.port());
                        Expect.isTrue(tls.getSession().getPeerCertificates().length > 0, "the relay presents a certificate for the server's name");
                        write(tls, "GET /secure HTTP/1.1\r\nHost: localhost:" + o.port() + "\r\n\r\n");
                        Answer a = read(tls.getInputStream());
                        Expect.equal(a.status(), 200, "answered inside it");
                        Expect.isTrue(a.body().startsWith("GET /secure HTTP/1.1"), "by the server, over TLS: " + a.body());
                        Expect.equal(o.heads.size(), 1, "which was sent the request once");
                    }
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("an answer that ends when the server closes goes back with Connection: close, and the connection to the engine ends", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                EngineRelay r = relay();
                try (Socket t = to(r)) {
                    write(t, "GET http://127.0.0.1:" + o.port() + "/close/x HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n" + password(r) + "\r\n");
                    String h = head(t.getInputStream());
                    Expect.isTrue(h != null && h.startsWith("HTTP/1.1 200"), "answered: " + h);
                    Expect.isTrue(h.contains("Connection: close"), "saying the connection ends: " + h);
                    ByteArrayOutputStream rest = new ByteArrayOutputStream();
                    t.getInputStream().transferTo(rest);
                    Expect.isTrue(rest.toString(StandardCharsets.ISO_8859_1).contains("GET /close/x"), "the whole body, then the end");
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a chunked answer goes back chunked, as the server sent it", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                EngineRelay r = relay();
                try (Socket t = to(r)) {
                    write(t, "GET http://127.0.0.1:" + o.port() + "/chunked/x HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n" + password(r) + "\r\n");
                    String h = head(t.getInputStream());
                    Expect.isTrue(h != null && h.toLowerCase().contains("transfer-encoding: chunked"), "still chunked: " + h);
                    Expect.isFalse(h.toLowerCase().contains("content-length"), "with no length put in its place");
                    // The chunks as they came, each read by its own size line and joined, up to the last, empty one.
                    InputStream in = t.getInputStream();
                    StringBuilder joined = new StringBuilder();
                    int chunks = 0;
                    while (true) {
                        int n = Integer.parseInt(line(in).trim(), 16);
                        if (n == 0) { line(in); break; }
                        chunks++;
                        joined.append(new String(in.readNBytes(n), StandardCharsets.ISO_8859_1));
                        line(in);
                    }
                    Expect.isTrue(chunks > 0, "in chunks with their sizes");
                    Expect.isTrue(joined.toString().contains("GET /chunked/x"), "which joined make the server's answer: " + joined);
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a WebSocket is joined end to end", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin(null)) {
                EngineRelay r = relay();
                try (Socket t = to(r)) {
                    String host = "127.0.0.1:" + o.port();
                    write(t, "GET http://" + host + "/ws HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" + password(r) + "\r\n");
                    String h = head(t.getInputStream());
                    Expect.isTrue(h != null && h.startsWith("HTTP/1.1 101"), "switched: " + h);
                    write(t, "ping");
                    Expect.equal(new String(t.getInputStream().readNBytes(4), StandardCharsets.ISO_8859_1), "ping", "and what is sent comes back from the server");
                    Expect.isFalse(o.heads.get(0).toLowerCase().contains("proxy-authorization"), "the handshake went without the relay's password");
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
