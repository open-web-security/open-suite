package opensuite.proxy;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import opensuite.core.SuiteContext;

import java.io.ByteArrayInputStream;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * How a request's body length is decided, and what happens when it cannot be.
 *
 * <p>A request with no framing headers has no body, which is what the proxy did
 * and still does. The danger is the cases where a length is claimed and cannot
 * be trusted: two Content-Length values that differ, a comma-joined pair, a
 * number too large to be one, a Transfer-Encoding that is not chunked, a chunk
 * size that is not hexadecimal. Each leaves the end of the body unknown, so the
 * bytes after it would be read as the next request — on a connection that is
 * kept, the classic way one request is smuggled inside another. These are
 * refused now instead of being treated as an empty body.
 *
 * <p>A request carrying both Transfer-Encoding and Content-Length is the same
 * pair seen from the other end, so the Content-Length is dropped before the
 * request goes upstream.
 */
public final class RequestFramingTest {

    public void run() {
        Harness.suite("request framing");

        Harness.test("a request with no framing has no body, and the next request is untouched", () -> {
            String after = "GET /next HTTP/1.1\r\nHost: example.test\r\n\r\n";
            java.io.InputStream in = stream(after);
            Expect.equal(read(head("GET / HTTP/1.1\r\nHost: example.test\r\n"), in), "",
                    "no Content-Length and no Transfer-Encoding: no body");
            Expect.equal(rest(in), after, "nothing after the head is consumed");
        });

        Harness.test("a Content-Length body is read exactly, and the next request is untouched", () -> {
            String after = "GET /next HTTP/1.1\r\nHost: example.test\r\n\r\n";
            java.io.InputStream in = stream("hello" + after);
            Expect.equal(read(head("POST / HTTP/1.1\r\nHost: example.test\r\nContent-Length: 5\r\n"), in), "hello",
                    "five bytes");
            Expect.equal(rest(in), after, "the next request is left whole");
        });

        Harness.test("a Content-Length that cannot be trusted is refused", () -> {
            refused("POST / HTTP/1.1\r\nHost: e\r\nContent-Length: 5\r\nContent-Length: 6\r\n", "two differing values");
            refused("POST / HTTP/1.1\r\nHost: e\r\nContent-Length: 5, 6\r\n", "a comma-joined pair");
            refused("POST / HTTP/1.1\r\nHost: e\r\nContent-Length: 99999999999999\r\n", "a number too large for an int");
            refused("POST / HTTP/1.1\r\nHost: e\r\nContent-Length: -1\r\n", "a negative number");
            refused("POST / HTTP/1.1\r\nHost: e\r\nContent-Length: 5x\r\n", "a number with rubbish after it");
            // The same value twice is not a disagreement.
            java.io.InputStream in = stream("hello");
            Expect.equal(read(head("POST / HTTP/1.1\r\nHost: e\r\nContent-Length: 5\r\nContent-Length: 5\r\n"), in),
                    "hello", "the same value twice is one length");
        });

        Harness.test("a Transfer-Encoding that is not chunked is refused", () -> {
            refused("POST / HTTP/1.1\r\nHost: e\r\nTransfer-Encoding: identity\r\n", "a coding that is not chunked");
            refused("POST / HTTP/1.1\r\nHost: e\r\nTransfer-Encoding: gzip\r\n", "gzip");
        });

        Harness.test("chunked wins over Content-Length, and the Content-Length is dropped", () -> {
            HttpMessage h = head("POST / HTTP/1.1\r\nHost: e\r\nTransfer-Encoding: chunked\r\nContent-Length: 99\r\n");
            java.io.InputStream in = stream("5\r\nhello\r\n0\r\n\r\n");
            String body = read(h, in);
            Expect.isTrue(body.contains("hello"), "the chunked body is read: " + body);
            Expect.isFalse(h.hasHeader("Content-Length"),
                    "the Content-Length is gone before the request goes upstream, or the two ends disagree");
            Expect.isTrue(h.hasHeader("Transfer-Encoding"), "the chunked framing is kept");
        });

        Harness.test("a chunked body with a trailer is read whole, so the next request starts clean", () -> {
            String after = "GET /next HTTP/1.1\r\nHost: example.test\r\n\r\n";
            java.io.InputStream in = stream("5\r\nhello\r\n0\r\nX-Checksum: abc\r\n\r\n" + after);
            String body = read(head("POST / HTTP/1.1\r\nHost: e\r\nTransfer-Encoding: chunked\r\n"), in);
            Expect.isTrue(body.contains("X-Checksum"), "the trailer is kept with the body: " + body);
            Expect.equal(rest(in), after, "the next request is left whole");
        });

        Harness.test("a chunk size that is not hexadecimal is refused", () -> {
            refused("POST / HTTP/1.1\r\nHost: e\r\nTransfer-Encoding: chunked\r\n", "zz\r\nhello\r\n0\r\n\r\n");
        });

        Harness.test("the client is answered 400 and the connection closes, before any upstream is contacted", () -> {
            try { answered400(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void refused(String head, String body) {
        refused(head, body, head);
    }

    private static void refused(String headText, String body, String what) {
        try {
            read(head(headText), stream(body));
            Expect.isTrue(false, "should have been refused: " + what);
        } catch (RuntimeException wrapped) {
            // read() wraps the IOException; the refusal is the point, and the caller
            // answers 400 and closes on it.
            if (!(wrapped.getCause() instanceof ProxyServer.BodyFraming)) {
                throw new AssertionError("refused for the wrong reason (" + what + "): " + wrapped.getCause(), wrapped);
            }
        }
    }

    private static void answered400() throws Exception {
        Path caDir = Files.createTempDirectory("ot-request-framing-ca");
        caDir.toFile().deleteOnExit();
        caDir.resolve("ca.p12").toFile().deleteOnExit();
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
        // A port nothing listens on: if the proxy tried to reach it, the answer would be a 502.
        int dead;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { dead = probe.getLocalPort(); }
        SuiteContext ctx = new SuiteContext();
        ProxyServer server = new ProxyServer(ctx, caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        try (Socket c = new Socket()) {
            c.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
            c.setSoTimeout(5000);
            String host = "127.0.0.1:" + dead;
            c.getOutputStream().write(("POST http://" + host + "/ HTTP/1.1\r\nHost: " + host
                    + "\r\nContent-Length: 5\r\nContent-Length: 6\r\n\r\nhello").getBytes(StandardCharsets.ISO_8859_1));
            c.getOutputStream().flush();
            String reply = rest(c.getInputStream());
            Expect.isTrue(reply.startsWith("HTTP/1.1 400"), "answered 400, not forwarded: " + reply);
            Expect.isTrue(reply.toLowerCase().contains("connection: close"), "and told the connection ends: " + reply);
        } finally {
            server.stopAll();
        }
    }

    private static HttpMessage head(String raw) {
        return new HttpMessage(Bytes.bytes(raw));
    }

    private static java.io.InputStream stream(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String read(HttpMessage h, java.io.InputStream in) {
        try { return new String(ProxyServer.readBody(in, h), StandardCharsets.ISO_8859_1); }
        catch (IOException e) { throw new RuntimeException(e); }
    }

    private static String rest(java.io.InputStream in) {
        try { return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1); }
        catch (IOException e) { throw new RuntimeException(e); }
    }
}
