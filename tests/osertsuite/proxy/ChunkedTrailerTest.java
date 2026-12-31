package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A chunked message does not end at the last-chunk: a trailer section, zero or
 * more field lines, follows, and only its blank line ends the message. Both
 * readers took a single line after the last chunk, so a message carrying a
 * trailer left the rest of the trailer on the connection and the next message
 * was read from that leftover. On a kept HTTP/1.1 connection the next response
 * came back starting with the leftover trailer; inside an intercepted CONNECT
 * tunnel the next request was read the same way.
 */
public final class ChunkedTrailerTest {

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    public void run() {
        Harness.suite("chunked trailers");

        Harness.test("a chunked response with a trailer does not corrupt the next response on a kept connection", () -> {
            try { keptConnection(); } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a chunked request body with a trailer leaves nothing on the connection", () -> {
            // The proxy reads bodies this way before forwarding them, and inside
            // an intercepted tunnel it goes on to read the next request from the
            // same stream, so anything left over is the next request line.
            String wire = "5\r\nhello\r\n0\r\nX-Checksum: abc\r\n\r\nGET /two HTTP/1.1\r\nHost: example\r\n\r\n";
            ByteArrayInputStream in = new ByteArrayInputStream(bytes(wire));
            HttpMessage head = new HttpMessage(bytes("POST /one HTTP/1.1\r\nHost: example\r\n"
                    + "Transfer-Encoding: chunked\r\nTrailer: X-Checksum\r\n\r\n"));
            try {
                Method readBody = ProxyServer.class.getDeclaredMethod(
                        "readBody", InputStream.class, HttpMessage.class);
                readBody.setAccessible(true);
                byte[] body = (byte[]) readBody.invoke(null, in, head);
                Expect.equal(Bytes.str(in.readAllBytes()), "GET /two HTTP/1.1\r\nHost: example\r\n\r\n",
                        "the next request, whole, is all that is left");
                Expect.equal(Bytes.str(body), "5\r\nhello\r\n0\r\nX-Checksum: abc\r\n\r\n",
                        "the forwarded body is the chunked message with its trailer and terminator");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /** The second request reuses the connection the first response was read from. */
    private static void keptConnection() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        AtomicInteger responses = new AtomicInteger();
        try (ServerSocket upstream = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                while (!upstream.isClosed()) {
                    try (Socket c = upstream.accept()) {
                        serve(c, seen, responses);
                    } catch (Exception ignored) {
                        // a closed listener or client ends the loop
                    }
                }
            });
            t.setDaemon(true);
            t.start();

            HttpClient client = new HttpClient();
            HttpService svc = new HttpService("127.0.0.1", upstream.getLocalPort(), false);
            for (int i = 0; i < 2; i++) {
                HttpClient.Options opt = new HttpClient.Options();
                opt.keepAlive = true;
                HttpMessage request = new HttpMessage(bytes("GET /" + (i + 1) + " HTTP/1.1\r\nHost: "
                        + svc.host() + ":" + svc.port() + "\r\n\r\n"));
                HttpClient.Result r = client.send(svc, request, opt);
                Expect.isTrue(r.ok(), "request " + (i + 1) + " is answered: " + r.error);
                Expect.equal(r.response.statusCode(), 200, "request " + (i + 1) + " is a 200");
                Expect.equal(r.response.bodyText(), i == 0 ? "hello" : "second",
                        "request " + (i + 1) + " has its own body");
            }
            Expect.equal(seen.size(), 2, "both requests reach the server");
        }
    }

    /** Answer the first request chunked with a trailer, every later one with a short Content-Length body. */
    private static void serve(Socket c, List<String> seen, AtomicInteger responses) throws Exception {
        InputStream in = c.getInputStream();
        OutputStream out = c.getOutputStream();
        while (true) {
            String head = readHead(in);
            if (head.isEmpty()) return;
            seen.add(head);
            if (responses.getAndIncrement() == 0) {
                out.write(bytes("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n"
                        + "Connection: keep-alive\r\n\r\n"
                        + "5\r\nhello\r\n0\r\nX-Checksum: abc\r\n\r\n"));
            } else {
                out.write(bytes("HTTP/1.1 200 OK\r\nContent-Length: 6\r\nConnection: keep-alive\r\n\r\nsecond"));
            }
            out.flush();
        }
    }

    private static String readHead(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) break;
        }
        return sb.toString();
    }
}
