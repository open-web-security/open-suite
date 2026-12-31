package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** The connections the HTTP client keeps for reuse: several to a server, closed when idle too long for the request, and never a repeat of a request that may have been received. */
public final class IdleConnectionPoolTest {

    /** A server that keeps its connections, counts them and the requests, and can hold its answers until a number of requests are in. */
    private static final class Origin implements AutoCloseable {
        final ServerSocket server;
        final AtomicInteger connections = new AtomicInteger(), requests = new AtomicInteger(), posts = new AtomicInteger();
        volatile CountDownLatch hold = new CountDownLatch(0);
        volatile boolean closeAfterEach, dropPosts;

        Origin() throws Exception {
            server = new ServerSocket(0, 64, InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        Socket s = server.accept();
                        connections.incrementAndGet();
                        Thread h = new Thread(() -> serve(s));
                        h.setDaemon(true);
                        h.start();
                    }
                } catch (Exception ignored) { /* closed */ }
            });
            t.setDaemon(true);
            t.start();
        }

        private void serve(Socket s) {
            try (s) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();
                while (true) {
                    StringBuilder head = new StringBuilder();
                    int c;
                    while ((c = in.read()) >= 0) {
                        head.append((char) c);
                        if (head.length() >= 4 && head.substring(head.length() - 4).equals("\r\n\r\n")) break;
                    }
                    if (c < 0) return;
                    requests.incrementAndGet();
                    boolean post = head.toString().startsWith("POST");
                    int at = head.toString().toLowerCase().indexOf("content-length:");
                    if (at >= 0) in.readNBytes(Integer.parseInt(head.substring(at + 15, head.indexOf("\r", at)).trim()));
                    if (post) posts.incrementAndGet();
                    if (post && dropPosts) return;   // received, and gone without an answer
                    hold.countDown();
                    hold.await(5, TimeUnit.SECONDS);
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: keep-alive\r\n\r\nok".getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    if (closeAfterEach) return;   // says keep-alive, then closes: a connection that goes stale at once
                }
            } catch (Exception ignored) { /* the client left */ }
        }

        HttpService service() { return new HttpService("127.0.0.1", server.getLocalPort(), false); }

        @Override public void close() throws Exception { server.close(); }
    }

    private static HttpMessage request(String method, String path) {
        String body = method.equals("POST") ? "x=1" : "";
        return new HttpMessage(Bytes.bytes(method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
    }

    private static HttpClient.Result send(Origin o, String method, String path) {
        HttpClient.Options opt = new HttpClient.Options();
        opt.keepAlive = true;
        opt.platformAuth = false;
        return new HttpClient().send(o.service(), request(method, path), opt);
    }

    /** {@code n} requests at once, each held by the server until all have arrived, so each needs a connection of its own. */
    private static void burst(Origin o, int n) throws Exception {
        o.hold = new CountDownLatch(n);
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Thread t = new Thread(() -> Expect.isTrue(send(o, "GET", "/").ok(), "answered"));
            ts.add(t);
            t.start();
        }
        for (Thread t : ts) t.join(10_000);
        o.hold = new CountDownLatch(0);
    }

    public void run() {
        Harness.suite("idle connection pool");

        Harness.test("requests one after another share a connection", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin()) {
                for (int i = 0; i < 5; i++) Expect.isTrue(send(o, "GET", "/").ok(), "answered");
                Expect.equal(o.connections.get(), 1, "one connection");
                Expect.equal(o.requests.get(), 5, "five requests");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("requests at once each keep a connection, and the next burst reuses them", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin()) {
                burst(o, 4);
                Expect.equal(o.connections.get(), 4, "four connections for four at once");
                burst(o, 4);
                Expect.equal(o.connections.get(), 4, "the second four used the same four");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a server keeps no more idle connections than the limit", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin()) {
                burst(o, 12);
                Expect.equal(o.connections.get(), 12, "twelve at once");
                burst(o, 12);
                Expect.equal(o.connections.get() - 12, 4, "eight were kept and reused, four had to be opened again");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a request that must not be repeated is not given a connection that has been idle more than a second", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin()) {
                Expect.isTrue(send(o, "GET", "/").ok(), "first");
                Thread.sleep(1200);
                Expect.isTrue(send(o, "POST", "/p").ok(), "a POST");
                Expect.equal(o.connections.get(), 2, "the POST opened a connection of its own");
                Thread.sleep(1200);
                Expect.isTrue(send(o, "GET", "/").ok(), "a GET afterwards");
                Expect.equal(o.connections.get(), 2, "a GET may use a connection that has been idle longer");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a kept connection the server has closed is replaced for a GET, and a POST is not sent again", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin()) {
                o.closeAfterEach = true;
                Expect.isTrue(send(o, "GET", "/").ok(), "first");
                Expect.isTrue(send(o, "GET", "/").ok(), "the second GET is answered on a new connection after the stale one fails");
                Expect.equal(o.connections.get(), 2, "two connections");
                o.closeAfterEach = false;
                HttpClient.closeIdle();
                Expect.isTrue(send(o, "GET", "/").ok(), "a healthy connection is kept");
                o.dropPosts = true;
                HttpClient.Result r = send(o, "POST", "/p");
                Expect.isFalse(r.ok(), "the POST, received and not answered, fails");
                Expect.equal(o.posts.get(), 1, "and is not sent a second time");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("closeIdle makes the next request connect afresh", () -> {
            HttpClient.closeIdle();
            try (Origin o = new Origin()) {
                Expect.isTrue(send(o, "GET", "/").ok(), "first");
                HttpClient.closeIdle();
                Expect.isTrue(send(o, "GET", "/").ok(), "second");
                Expect.equal(o.connections.get(), 2, "two connections");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
