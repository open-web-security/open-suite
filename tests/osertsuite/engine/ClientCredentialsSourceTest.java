package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Tests the OAuth2 client credentials token request against a token endpoint run inside the test. */
public final class ClientCredentialsSourceTest {

    private static final class Endpoint {
        final HttpServer server;
        final AtomicReference<String> body = new AtomicReference<>(), auth = new AtomicReference<>();
        Endpoint(int status, String answer) {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (Exception e) { throw new RuntimeException(e); }
            server.createContext("/token", x -> {
                body.set(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                auth.set(x.getRequestHeaders().getFirst("Authorization"));
                byte[] out = answer.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(status, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
        }
        String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/token"; }
        void stop() { server.stop(0); }
    }

    private static String failure(TokenSource s) {
        try { s.fetch(); return null; } catch (Exception e) { return String.valueOf(e.getMessage()); }
    }

    private static TokenSource.Token get(TokenSource s) {
        try { return s.fetch(); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("OAuth2 client credentials");

        Harness.test("fetch returns the token and an expiry from expires_in", () -> {
            Endpoint e = new Endpoint(200, "{\"access_token\":\"abc\",\"expires_in\":120}");
            try {
                long before = System.currentTimeMillis();
                TokenSource.Token t = get(new ClientCredentialsSource(e.url(), "id", "secret", List.of()));
                Expect.equal(t.value(), "abc", "token value");
                Expect.isTrue(Math.abs(t.expiresAtMillis() - (before + 120_000)) < 2_000, "expiry is about 120 s ahead");
            } finally { e.stop(); }
        });

        Harness.test("fetch sends grant_type and scope, and leaves scope out when there are none", () -> {
            Endpoint e = new Endpoint(200, "{\"access_token\":\"abc\",\"expires_in\":120}");
            try {
                get(new ClientCredentialsSource(e.url(), "id", "secret", List.of("a", "b")));
                Expect.isTrue(e.body.get().contains("grant_type=client_credentials"), "grant type sent");
                Expect.isTrue(e.body.get().contains("scope=a+b"), "scopes joined by a space");
                get(new ClientCredentialsSource(e.url(), "id", "secret", List.of()));
                Expect.isFalse(e.body.get().contains("scope"), "no scope parameter without scopes");
            } finally { e.stop(); }
        });

        Harness.test("fetch defaults the expiry to 300 s when expires_in is missing", () -> {
            Endpoint e = new Endpoint(200, "{\"access_token\":\"abc\"}");
            try {
                long before = System.currentTimeMillis();
                TokenSource.Token t = get(new ClientCredentialsSource(e.url(), "id", "secret", List.of()));
                Expect.isTrue(Math.abs(t.expiresAtMillis() - (before + 300_000)) < 2_000, "expiry is about 300 s ahead");
            } finally { e.stop(); }
        });

        Harness.test("fetch never gives a lifetime under 60 s", () -> {
            Endpoint e = new Endpoint(200, "{\"access_token\":\"abc\",\"expires_in\":0}");
            try {
                long before = System.currentTimeMillis();
                TokenSource.Token t = get(new ClientCredentialsSource(e.url(), "id", "secret", List.of()));
                Expect.isTrue(t.expiresAtMillis() - before >= 59_000, "at least 60 s");
            } finally { e.stop(); }
        });

        Harness.test("fetch fails on a 401 and the message leaves out the secret", () -> {
            Endpoint e = new Endpoint(401, "{\"error\":\"invalid_client\"}");
            try {
                String msg = failure(new ClientCredentialsSource(e.url(), "id", "s3cr3t", List.of()));
                Expect.notNull(msg, "fails");
                Expect.isTrue(msg.contains("401"), "names the status");
                Expect.isFalse(msg.contains("s3cr3t"), "secret not shown");
            } finally { e.stop(); }
        });

        Harness.test("the token request goes through the upstream proxy of the suite's settings", () -> {
            Endpoint e = new Endpoint(200, "{\"access_token\":\"abc\",\"expires_in\":120}");
            AtomicReference<String> seen = new AtomicReference<>("");
            try (java.net.ServerSocket proxy = new java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))) {
                Thread t = new Thread(() -> {
                    try (java.net.Socket c = proxy.accept()) {
                        seen.set(new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.ISO_8859_1)).readLine());
                        c.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    } catch (Exception ignored) { }
                });
                t.start();
                osertsuite.core.UpstreamProxy up = new osertsuite.core.UpstreamProxy();
                up.host = "127.0.0.1"; up.port = proxy.getLocalPort();
                osertsuite.core.HttpClient.setProxyProvider(svc -> up);
                try {
                    String msg = failure(new ClientCredentialsSource(e.url(), "id", "s3cr3t", List.of()));
                    t.join(5000);
                    Expect.isTrue(seen.get().startsWith("CONNECT 127.0.0.1:" + e.server.getAddress().getPort()), "the proxy was asked for the token server: " + seen.get());
                    Expect.isTrue(msg != null && msg.contains("proxy"), "the failure names the proxy: " + msg);
                    Expect.isFalse(msg.contains("s3cr3t"), "secret not shown");
                } finally { osertsuite.core.HttpClient.setProxyProvider(null); }
            } catch (Exception x) { throw new RuntimeException(x); }
            finally { e.stop(); }
        });

        Harness.test("fetch fails when the answer has no access_token", () -> {
            Endpoint e = new Endpoint(200, "{\"token_type\":\"bearer\"}");
            try {
                String msg = failure(new ClientCredentialsSource(e.url(), "id", "secret", List.of()));
                Expect.notNull(msg, "fails");
                Expect.isTrue(msg.contains("access_token"), "says what is missing");
            } finally { e.stop(); }
        });

        Harness.test("the id and secret are form-encoded before the Basic header", () -> {
            Endpoint e = new Endpoint(200, "{\"access_token\":\"abc\",\"expires_in\":120}");
            try {
                get(new ClientCredentialsSource(e.url(), "my id", "p+w&d", List.of()));
                Expect.equal(e.auth.get(), "Basic " + java.util.Base64.getEncoder().encodeToString("my+id:p%2Bw%26d".getBytes()), "encoded");
            } finally { e.stop(); }
        });

        Harness.test("a token URL that is not http or https is refused, with no secret in the message", () -> {
            for (String bad : new String[] {"file:///etc/passwd", "/token", "http://user:s3cr3t@ba d/", "ftp://x/t"}) {
                String msg = failure(new ClientCredentialsSource(bad, "id", "s3cr3t", List.of()));
                Expect.notNull(msg, "refused: " + bad);
                Expect.isFalse(msg.contains("s3cr3t"), "secret not shown for " + bad);
            }
        });

        Harness.test("an answer that is not JSON fails with a plain message", () -> {
            Endpoint e = new Endpoint(200, "<html>nope</html>");
            try { Expect.isTrue(failure(new ClientCredentialsSource(e.url(), "id", "s", List.of())).contains("not JSON"), "not JSON"); }
            finally { e.stop(); }
        });

    }
}
