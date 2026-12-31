package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** The two optional hooks a caller can give a send: how the request bytes are written, and when the send may start. */
public final class HttpClientHooksTest {

    /** Answers each request with a 200, or a 302 to /next for a path of /redirect; records what it read. */
    private static final class Server implements AutoCloseable {
        final ServerSocket socket;
        final AtomicInteger connections = new AtomicInteger();
        final List<String> requests = new CopyOnWriteArrayList<>();
        volatile boolean noDelay;

        Server() throws Exception {
            socket = new ServerSocket(0, 20, java.net.InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> {
                while (!socket.isClosed()) {
                    try {
                        Socket c = socket.accept();
                        connections.incrementAndGet();
                        Thread h = new Thread(() -> serve(c));
                        h.setDaemon(true);
                        h.start();
                    } catch (Exception e) { return; }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        private void serve(Socket c) {
            try (c) {
                InputStream in = c.getInputStream();
                ByteArrayOutputStream got = new ByteArrayOutputStream();
                int b;
                while ((b = in.read()) >= 0) {
                    got.write(b);
                    String s = got.toString(StandardCharsets.ISO_8859_1);
                    if (s.endsWith("\r\n\r\n")) {
                        requests.add(s);
                        String reply = s.startsWith("GET /redirect")
                                ? "HTTP/1.1 302 Found\r\nLocation: /next\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                : "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok";
                        c.getOutputStream().write(reply.getBytes(StandardCharsets.ISO_8859_1));
                        c.getOutputStream().flush();
                        return;
                    }
                }
            } catch (Exception ignored) { }
        }

        HttpService service() { return new HttpService("127.0.0.1", socket.getLocalPort(), false); }
        @Override public void close() throws Exception { socket.close(); }
    }

    private static HttpMessage get(String path) {
        return new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"));
    }

    public void run() {
        Harness.suite("http client hooks");

        Harness.test("without hooks a send behaves as before", () -> {
            try (Server s = new Server()) {
                HttpClient.Result r = new HttpClient().send(s.service(), get("/"), new HttpClient.Options());
                Expect.isTrue(r.ok() && r.response.statusCode() == 200, "answered: " + r.error);
                Expect.equal(s.requests.size(), 1, "the server read one request");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a writer is given the whole request and decides how the bytes go", () -> {
            try (Server s = new Server()) {
                List<byte[]> seen = new CopyOnWriteArrayList<>();
                AtomicInteger writes = new AtomicInteger();
                HttpClient.Options opt = new HttpClient.Options();
                opt.writer = (out, request) -> {
                    seen.add(request);
                    out.write(request, 0, request.length - 1);
                    out.flush();
                    out.write(request, request.length - 1, 1);
                    writes.incrementAndGet();
                };
                HttpClient.Result r = new HttpClient().send(s.service(), get("/split"), opt);
                Expect.isTrue(r.ok() && r.response.statusCode() == 200, "answered: " + r.error);
                Expect.equal(seen.size(), 1, "the writer was called once");
                Expect.isTrue(java.util.Arrays.equals(seen.get(0), get("/split").raw()), "it got the whole request");
                Expect.equal(s.requests.get(0), new String(get("/split").raw(), StandardCharsets.ISO_8859_1), "the server read every byte");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the hooks are carried into a redirect's send", () -> {
            try (Server s = new Server()) {
                AtomicInteger calls = new AtomicInteger();
                HttpClient.Options opt = new HttpClient.Options();
                opt.followRedirects = true;
                opt.writer = (out, request) -> { calls.incrementAndGet(); out.write(request); };
                HttpClient.Result r = new HttpClient().send(s.service(), get("/redirect"), opt);
                Expect.isTrue(r.ok() && r.redirectsFollowed == 1, "the redirect was followed: " + r.error);
                Expect.equal(calls.get(), 2, "the writer saw both exchanges");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a gate is awaited once, before anything is connected", () -> {
            try (Server s = new Server()) {
                AtomicInteger waits = new AtomicInteger();
                AtomicInteger connectionsAtGate = new AtomicInteger(-1);
                HttpClient.Options opt = new HttpClient.Options();
                opt.gate = () -> { waits.incrementAndGet(); connectionsAtGate.set(s.connections.get()); };
                HttpClient.Result r = new HttpClient().send(s.service(), get("/"), opt);
                Expect.isTrue(r.ok(), "answered: " + r.error);
                Expect.equal(waits.get(), 1, "awaited once");
                Expect.equal(connectionsAtGate.get(), 0, "nothing was connected yet");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a gate that is interrupted ends the send without connecting", () -> {
            try (Server s = new Server()) {
                HttpClient.Options opt = new HttpClient.Options();
                opt.gate = () -> { throw new InterruptedException("cancelled"); };
                HttpClient.Result r = new HttpClient().send(s.service(), get("/"), opt);
                Expect.isFalse(r.ok(), "no response");
                Expect.isTrue(r.error.contains("cancel"), "the error says so: " + r.error);
                try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                Expect.equal(s.connections.get(), 0, "the server saw no connection");
                Expect.isFalse(Thread.currentThread().isInterrupted(), "the caller's thread is not left interrupted");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
