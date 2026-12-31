package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * How a response's end is decided on the client side, and what that means for
 * the connection it came on.
 *
 * <p>The proxy has its own framing rules; this is the other leg. {@code framed[0]}
 * is the only thing {@code exchange} consults before it puts a socket back in the
 * idle pool, so every case here is really a statement about reuse: a response
 * whose end is the end of the connection must never leave that socket fit for
 * another request, or the next response is read out of the bytes of this one.
 */
public final class ClientFramingTest {

    public void run() {
        Harness.suite("client response framing");

        Harness.test("a response with no framing is read to the end of the connection, and the connection is spent", () -> {
            boolean[] framed = new boolean[2];
            String rest = read("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nhello world", "GET", framed);
            Expect.equal("hello world", rest, "the whole body, to the last byte the server sent");
            Expect.isFalse(framed[0], "unframed: the end was the close, so the socket cannot be reused");
        });

        Harness.test("a Content-Length response is framed and stops at its length", () -> {
            boolean[] framed = new boolean[2];
            Stream in = stream("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhelloNEXT");
            String raw = raw(response(in, "GET", framed), in);
            Expect.isTrue(framed[0], "its own framing: the socket may be reused");
            Expect.equal("hello", body(raw), "the five bytes it declared");
            Expect.equal("NEXT", in.left(), "the bytes after the body are left for the next message");
        });

        Harness.test("a chunked response is merged into a Content-Length", () -> {
            boolean[] framed = new boolean[2];
            Stream in = stream("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\nNEXT");
            HttpMessage m = new HttpMessage(response(in, "GET", framed));
            Expect.isTrue(framed[0], "its own framing: the socket may be reused");
            Expect.equal("hello", new String(m.body(), StandardCharsets.ISO_8859_1), "the chunks joined");
            Expect.isFalse(m.hasHeader("Transfer-Encoding"), "the chunk framing is gone");
            Expect.equal("5", m.header("Content-Length"), "replaced by the length of what was joined");
            Expect.equal("NEXT", in.left(), "and nothing past the last chunk is read");
        });

        Harness.test("a chunked response with a trailer keeps the trailer out of the body", () -> {
            boolean[] framed = new boolean[2];
            Stream in = stream("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n0\r\nX-Sum: 42\r\n\r\nNEXT");
            HttpMessage m = new HttpMessage(response(in, "GET", framed));
            Expect.equal("abc", new String(m.body(), StandardCharsets.ISO_8859_1), "only the chunk data");
            Expect.equal("NEXT", in.left(), "the trailer section is consumed whole");
        });

        Harness.test("a 204, a 304 and a HEAD response have no body and read none", () -> {
            for (String[] one : new String[][] {
                    {"204 No Content", "GET"},
                    {"304 Not Modified", "GET"},
                    {"200 OK", "HEAD"}}) {
                boolean[] framed = new boolean[2];
                Stream in = stream("HTTP/1.1 " + one[0] + "\r\nContent-Length: 5\r\n\r\nNEXT");
                response(in, one[1], framed);
                Expect.isTrue(framed[0], one[0] + " " + one[1] + " is framed by its status");
                Expect.equal("NEXT", in.left(), one[0] + " " + one[1] + " reads no body");
            }
        });

        Harness.test("a Transfer-Encoding that does not end in chunked is read to the close, whatever Content-Length says", () -> {
            boolean[] framed = new boolean[2];
            Stream in = stream("HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip\r\nContent-Length: 5\r\n\r\nhello world");
            String raw = raw(response(in, "GET", framed), in);
            Expect.isFalse(framed[0], "the length is the close, so the socket cannot be reused");
            Expect.equal("hello world", body(raw), "everything the server sent, not the five bytes it claimed");
        });

        Harness.test("two Content-Length values that differ are not trusted", () -> {
            boolean[] framed = new boolean[2];
            Stream in = stream("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nContent-Length: 6\r\n\r\nhello world");
            String raw = raw(response(in, "GET", framed), in);
            Expect.isFalse(framed[0], "the two ends could disagree, so the socket is not reused");
            Expect.equal("hello world", body(raw), "read to the close instead of trusting the first");
        });

        Harness.test("the same Content-Length twice is not a disagreement", () -> {
            boolean[] framed = new boolean[2];
            Stream in = stream("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nContent-Length: 5\r\n\r\nhelloNEXT");
            String raw = raw(response(in, "GET", framed), in);
            Expect.isTrue(framed[0], "both values agree, so the length is known");
            Expect.equal("hello", body(raw), "the five bytes");
            Expect.equal("NEXT", in.left(), "and the rest is left alone");
        });

        Harness.test("an unframed response does not put its connection back in the pool", () -> {
            AtomicInteger connections = new AtomicInteger();
            try { pooledOrigin(connections); }
            catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(2, connections.get(), "a second request needs a second connection");
        });
    }

    /**
     * An origin that answers with no framing and no Connection header, so the only
     * thing that can stop the socket being reused is the framing rule itself.
     */
    private static void pooledOrigin(AtomicInteger connections) throws Exception {
        ServerSocket origin = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
        origin.setSoTimeout(10000);
        Thread server = new Thread(() -> {
            while (connections.get() < 2) {
                try (Socket s = origin.accept()) {
                    connections.incrementAndGet();
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    readHead(in);
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nhello".getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                } catch (Exception e) {
                    return;
                }
            }
        }, "unframed-origin");
        server.setDaemon(true);
        server.start();
        try {
            HttpService svc = new HttpService("127.0.0.1", origin.getLocalPort(), false);
            HttpClient client = new HttpClient();
            for (int i = 0; i < 2; i++) {
                HttpClient.Options opt = new HttpClient.Options();
                opt.keepAlive = true;
                HttpMessage request = new HttpMessage(("GET /" + i + " HTTP/1.1\r\nHost: " + svc.host()
                        + ":" + svc.port() + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                HttpClient.Result r = client.send(svc, request, opt);
                Expect.isTrue(r.ok(), "request " + i + " answered: " + r.error);
                Expect.equal("hello", new String(r.response.body(), StandardCharsets.ISO_8859_1), "its body");
            }
            server.join(5000);
        } finally {
            try { origin.close(); } catch (Exception ignored) {}
        }
    }

    private static String readHead(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) break;
            sb.append((char) b);
            if ((state == 0 || state == 2) && b == 13) state++;
            else if ((state == 1 || state == 3) && b == 10) state++;
            else if (b == 10) state = (state == 2) ? 4 : 2;
            else state = 0;
        }
        return sb.toString();
    }

    /** A stream that remembers how much of itself has not been read. */
    private static final class Stream {
        final ByteArrayInputStream in;
        Stream(String raw) { in = new ByteArrayInputStream(raw.getBytes(StandardCharsets.ISO_8859_1)); }
        String left() {
            byte[] rest = new byte[in.available()];
            in.read(rest, 0, rest.length);
            return new String(rest, StandardCharsets.ISO_8859_1);
        }
    }

    private static Stream stream(String raw) { return new Stream(raw); }

    /** Read a response from a stream, with no socket and so no stream deadline. */
    private static byte[] response(Stream in, String method, boolean[] framed) {
        try { return HttpClient.readResponse(in.in, method, null, -1, framed); }
        catch (java.io.IOException e) { throw new RuntimeException(e); }
    }

    /** The bytes after the head, which for an unframed response is the whole body. */
    private static String body(String raw) {
        int i = raw.indexOf("\r\n\r\n");
        return i < 0 ? "" : raw.substring(i + 4);
    }

    private static String raw(byte[] bytes, Stream in) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    /** Read a response with no socket and no stream deadline; the body runs to the end of the stream. */
    private static String read(String rawText, String method, boolean[] framed) {
        Stream in = stream(rawText);
        String s = new String(response(in, method, framed), StandardCharsets.ISO_8859_1);
        return body(s) + in.left();
    }
}
