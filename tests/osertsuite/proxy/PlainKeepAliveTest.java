package osertsuite.proxy;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A plain HTTP connection carries more than one exchange.
 *
 * <p>The proxy closed the client connection after the first plain request, so
 * every non-TLS page opened a new one for each resource, and a browser's
 * keep-alive to an http:// site was never honoured. The CONNECT tunnel already
 * looped; this is the same loop on the plain path, and the same rule decides
 * when it ends.
 */
public final class PlainKeepAliveTest {

    public void run() {
        Harness.suite("plain keep-alive");

        Harness.test("two requests on one plain connection are both answered", () -> {
            try { twoOnOne(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a response with no framing tells the browser and ends the connection with it", () -> {
            try { unframed(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    /**
     * A server answers with neither Content-Length nor chunked encoding, and
     * closes to end the body. The browser can only know where that body ends if
     * the proxy either frames it or ends the connection after it, and says so.
     */
    private static void unframed() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-unframed-ca");
        caDir.toFile().deleteOnExit();
        caDir.resolve("ca.p12").toFile().deleteOnExit();
        try (ServerSocket origin = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        try (Socket c = origin.accept()) {
                            readHead(c.getInputStream());
                            OutputStream out = c.getOutputStream();
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nthe whole body".getBytes(StandardCharsets.ISO_8859_1));
                            out.flush();
                        } catch (Exception ignored) { }
                    }
                } catch (Exception ignored) { /* the test is over */ }
            });
            t.setDaemon(true);
            t.start();

            int port;
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                port = probe.getLocalPort();
            }
            SuiteContext ctx = new SuiteContext();
            ProxyServer server = new ProxyServer(ctx, caDir);
            server.listeners().get(0).port = port;
            server.startAll();
            try (Socket c = new Socket()) {
                c.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
                c.setSoTimeout(5000);
                OutputStream out = c.getOutputStream();
                out.write(("GET http://127.0.0.1:" + origin.getLocalPort() + "/ HTTP/1.1\r\nHost: 127.0.0.1:"
                        + origin.getLocalPort() + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                String all = new String(c.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
                String head = all.substring(0, Math.max(0, all.indexOf("\r\n\r\n"))).toLowerCase();
                Expect.isTrue(all.endsWith("the whole body"), "the body arrives whole and the connection then ends: " + all);
                boolean framed = head.contains("content-length:") || head.contains("transfer-encoding:");
                Expect.isTrue(framed || head.contains("connection: close"),
                        "an unframed response says the connection closes with it: " + head);
            } finally {
                server.stopAll();
            }
        }
    }

    private static void twoOnOne() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-keepalive-ca");
        caDir.toFile().deleteOnExit();
        caDir.resolve("ca.p12").toFile().deleteOnExit();

        // A server that answers each request with a framed body and keeps the socket,
        // so the proxy has a reason to keep the browser's connection too.
        AtomicInteger served = new AtomicInteger();
        try (ServerSocket origin = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        Socket c = origin.accept();
                        InputStream in = c.getInputStream();
                        OutputStream out = c.getOutputStream();
                        try {
                            while (true) {
                                String head = readHead(in);
                                if (head.isEmpty()) break;
                                byte[] body = ("body " + served.incrementAndGet()).getBytes(StandardCharsets.ISO_8859_1);
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: "
                                        + body.length + "\r\nConnection: keep-alive\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                                out.write(body);
                                out.flush();
                            }
                        } catch (Exception ignored) { /* the proxy closed its side */ }
                        try { c.close(); } catch (Exception ignored) {}
                    }
                } catch (Exception ignored) { /* the test is over */ }
            });
            t.setDaemon(true);
            t.start();

            int port;
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                port = probe.getLocalPort();
            }
            SuiteContext ctx = new SuiteContext();
            ProxyServer server = new ProxyServer(ctx, caDir);
            server.listeners().get(0).port = port;
            server.startAll();
            try (Socket c = new Socket()) {
                c.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
                c.setSoTimeout(5000);
                OutputStream out = c.getOutputStream();
                InputStream in = c.getInputStream();
                String target = "http://127.0.0.1:" + origin.getLocalPort();

                // Both requests go out on the one connection the proxy accepted.
                out.write(("GET " + target + "/one HTTP/1.1\r\nHost: 127.0.0.1:" + origin.getLocalPort() + "\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                String first = readResponse(in);
                Expect.isTrue(first.contains("body 1"), "the first exchange is answered: " + first);

                out.write(("GET " + target + "/two HTTP/1.1\r\nHost: 127.0.0.1:" + origin.getLocalPort() + "\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                String second = readResponse(in);
                Expect.isTrue(second.contains("body 2"),
                        "the second request on the same connection is answered too: " + second);
            } finally {
                server.stopAll();
            }
        }
    }

    /** Read a head, up to and including the blank line. */
    private static String readHead(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) break;
        }
        return sb.toString();
    }

    /** Read one whole response: its head, then the body its Content-Length promises. */
    private static String readResponse(InputStream in) throws Exception {
        String head = readHead(in);
        if (head.isEmpty()) return "";
        int at = head.toLowerCase().indexOf("content-length:");
        int length = 0;
        if (at >= 0) {
            int end = head.indexOf("\r\n", at);
            length = Integer.parseInt(head.substring(at + 15, end).trim());
        }
        byte[] body = new byte[length];
        int got = 0;
        while (got < length) {
            int n = in.read(body, got, length - got);
            if (n < 0) break;
            got += n;
        }
        return head + new String(body, 0, got, StandardCharsets.ISO_8859_1);
    }
}
