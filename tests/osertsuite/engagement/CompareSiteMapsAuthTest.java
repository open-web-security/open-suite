package osertsuite.engagement;

import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.NetworkConfig;
import osertsuite.core.PlatformAuth;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Session 2 of Compare site maps is sent as a user with no credentials at all. */
public final class CompareSiteMapsAuthTest {

    public void run() {
        Harness.suite("compare site maps session 2");

        Harness.test("session 2 drops the cookies and the Authorization header, and keeps everything else", () -> {
            HttpMessage original = new HttpMessage(("GET /admin HTTP/1.1\r\nHost: h\r\nAuthorization: Bearer abc\r\nCookie: sid=1\r\n"
                    + "X-Other: kept\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            HttpMessage two = CompareSiteMapsWindow.unauthenticated(original);
            Expect.isNull(two.header("Authorization"), "no Authorization");
            Expect.isNull(two.header("Cookie"), "no Cookie");
            Expect.equal(two.header("X-Other"), "kept", "other headers stay");
            Expect.equal(original.header("Authorization"), "Bearer abc", "the recorded request is not changed");
            Expect.isFalse(CompareSiteMapsWindow.options(true).platformAuth, "session 2 sends no platform login");
            Expect.isTrue(CompareSiteMapsWindow.options(false).platformAuth, "session 1 is sent as before");
        });

        Harness.test("a Bearer-protected page stays 401 in session 2 even with platform credentials set", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            List<String> seen = Collections.synchronizedList(new ArrayList<>());
            try (java.net.ServerSocket server = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
                Thread t = new Thread(() -> {
                    for (int i = 0; i < 2; i++) {
                        try (java.net.Socket c = server.accept()) {
                            byte[] buf = new byte[4096];
                            int n = c.getInputStream().read(buf);
                            String req = new String(buf, 0, Math.max(0, n), StandardCharsets.ISO_8859_1);
                            seen.add(req);
                            boolean ok = req.contains("Authorization:");
                            String body = ok ? "secret" : "denied";
                            c.getOutputStream().write(((ok ? "HTTP/1.1 200 OK\r\n" : "HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"x\"\r\n")
                                    + "Connection: close\r\nContent-Length: " + body.length() + "\r\n\r\n" + body).getBytes(StandardCharsets.ISO_8859_1));
                            c.getOutputStream().flush();
                        } catch (Exception ignored) { }
                    }
                });
                t.setDaemon(true);
                t.start();
                s.set(PlatformAuth.ROWS, "true\t127.0.0.1\tBasic\tbob\ts3cret\t\t\n");
                HttpMessage recorded = new HttpMessage("GET /admin HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer abc\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                HttpClient.Result r = new HttpClient().send(new HttpService("127.0.0.1", server.getLocalPort(), false),
                        CompareSiteMapsWindow.unauthenticated(recorded), CompareSiteMapsWindow.options(true));
                Expect.isTrue(r.ok() && r.response.statusCode() == 401, "still 401: " + (r.ok() ? r.response.statusCode() : r.error));
                Expect.equal(seen.size(), 1, "one send, no retry with credentials");
                Expect.isFalse(seen.get(0).contains("Authorization:"), "no credentials of any kind went out");
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            } finally { s.remove(PlatformAuth.ROWS); PlatformAuth.bind(null); NetworkConfig.bind(null); }
        });
    }
}
