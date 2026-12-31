package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;

/**
 * A request target the HTTP/2 client cannot take as written (a '|', a bad escape, a '#') is sent over
 * HTTP/1.1 exactly as the user wrote it, with a note, instead of failing or losing what follows the '#'.
 */
public final class RawTargetTest {

    /** Send with HTTP/2 chosen, and return the request line a loopback server received. */
    private static String[] sendAndSee(String target) throws Exception {
        try (java.net.ServerSocket server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            String[] seen = new String[1];
            Thread t = new Thread(() -> {
                try (java.net.Socket c = server.accept()) {
                    c.setSoTimeout(5000);
                    java.io.InputStream in = c.getInputStream();
                    StringBuilder line = new StringBuilder();
                    int b;
                    while ((b = in.read()) >= 0 && b != '\n') line.append((char) b);
                    seen[0] = line.toString().strip();
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".getBytes(StandardCharsets.ISO_8859_1));
                } catch (java.io.IOException ignore) { }
            });
            t.start();
            HttpService svc = new HttpService("127.0.0.1", server.getLocalPort(), false);
            HttpClient.Options opt = new HttpClient.Options();
            opt.mode = HttpMode.HTTP_2;
            HttpMessage req = new HttpMessage(("GET " + target + " HTTP/1.1\r\nHost: x\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            HttpClient.Result r = new HttpClient().send(svc, req, opt);
            t.join(5000);
            return new String[]{ seen[0], r.ok() ? "ok" : r.error, r.note };
        }
    }

    public void run() {
        Harness.suite("raw request targets");

        for (String target : new String[]{ "/a|b", "/x?q=<script>", "/%zz", "/page#frag?x=1" }) {
            Harness.test("with HTTP/2 chosen, " + target + " goes out as written", () -> {
                try {
                    String[] got = sendAndSee(target);
                    Expect.equal(got[1], "ok", "answered");
                    Expect.equal(got[0], "GET " + target + " HTTP/1.1", "the request line as written");
                    Expect.isTrue(got[2] != null && got[2].contains("HTTP/1"), "the note says it went as HTTP/1: " + got[2]);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
        }
    }
}
