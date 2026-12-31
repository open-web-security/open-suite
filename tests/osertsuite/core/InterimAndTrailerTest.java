package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Interim 1xx responses other than 100 (103 Early Hints above all) precede
 * the final response on a kept connection; treating one as final misaligns
 * every later response on that connection. A chunked trailer section is
 * likewise bounded: an endless one must not hold the reading thread.
 */
public final class InterimAndTrailerTest {

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    public void run() {
        Harness.suite("interim responses and trailers");

        Harness.test("a 103 Early Hints is passed over and the final response is the answer", () -> {
            try { earlyHints(); } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("an endless trailer section ends the read instead of holding it forever", () -> {
            String head = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n";
            InputStream endless = new InputStream() {
                private final ByteArrayInputStream prefix = new ByteArrayInputStream(bytes(head));
                private final byte[] line = bytes("X-T: y\r\n");
                private int at;
                @Override public int read() {
                    int b = prefix.read();
                    if (b >= 0) return b;
                    int out = line[at++ % line.length];
                    return out & 0xFF;
                }
            };
            boolean[] framed = new boolean[1];
            boolean[] finished = new boolean[1];
            Thread t = new Thread(() -> {
                try {
                    HttpClient.readResponse(endless, "GET", null, -1, framed);
                } catch (Exception ignored) {
                    // refused or cut short: either way the read ended
                }
                finished[0] = true;
            });
            t.setDaemon(true);
            t.start();
            try { t.join(5000); } catch (InterruptedException e) { throw new RuntimeException(e); }
            Expect.isTrue(finished[0], "the read finishes instead of consuming trailer lines forever");
            Expect.isFalse(framed[0], "a connection whose framing ran away is not kept");
        });
    }

    /** The first response is a 103 followed by its 200; each request must get its own 200. */
    private static void earlyHints() throws Exception {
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
                Expect.equal(r.response.statusCode(), 200, "request " + (i + 1) + " is a 200, not the 103");
                Expect.equal(r.response.bodyText(), i == 0 ? "hello" : "second",
                        "request " + (i + 1) + " has its own body");
            }
            Expect.equal(seen.size(), 2, "both requests reach the server");
        }
    }

    private static void serve(Socket c, List<String> seen, AtomicInteger responses) throws Exception {
        InputStream in = c.getInputStream();
        OutputStream out = c.getOutputStream();
        while (true) {
            String head = readHead(in);
            if (head.isEmpty()) return;
            seen.add(head);
            if (responses.getAndIncrement() == 0) {
                out.write(bytes("HTTP/1.1 103 Early Hints\r\nLink: </style.css>; rel=preload\r\n\r\n"
                        + "HTTP/1.1 200 OK\r\nContent-Length: 5\r\nConnection: keep-alive\r\n\r\nhello"));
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
