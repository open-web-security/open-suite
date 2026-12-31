package osertsuite.race;

import osertsuite.core.Bytes;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** The runner over real connections to a local server. */
public final class RaceSocketsTest {

    /**
     * Reads each request in two steps, as a server racing the client would: everything but its last byte,
     * then, after a pause, whether more has arrived. It then reads the rest and answers with the path.
     */
    private static final class Server implements AutoCloseable {
        final ServerSocket socket;
        final int requestLength;
        final List<String> extraAfterHead = new CopyOnWriteArrayList<>();
        final AtomicInteger connections = new AtomicInteger();

        Server(int requestLength, boolean answer) throws Exception {
            this.requestLength = requestLength;
            socket = new ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> {
                while (!socket.isClosed()) {
                    try {
                        Socket c = socket.accept();
                        connections.incrementAndGet();
                        Thread h = new Thread(() -> serve(c, answer));
                        h.setDaemon(true);
                        h.start();
                    } catch (Exception e) { return; }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        private void serve(Socket c, boolean answer) {
            try (c) {
                InputStream in = c.getInputStream();
                byte[] buf = new byte[requestLength];
                int got = 0;
                while (got < requestLength - 1) { int n = in.read(buf, got, requestLength - 1 - got); if (n < 0) return; got += n; }
                Thread.sleep(250);
                extraAfterHead.add(in.available() > 0 ? "arrived" : "held");
                while (got < requestLength) { int n = in.read(buf, got, requestLength - got); if (n < 0) return; got += n; }
                if (!answer) { Thread.sleep(30_000); return; }
                String path = new String(buf, StandardCharsets.ISO_8859_1).split(" ")[1];
                String body = "id" + path;
                c.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body).getBytes(StandardCharsets.ISO_8859_1));
                c.getOutputStream().flush();
            } catch (Exception ignored) { }
        }

        HttpService service() { return new HttpService("127.0.0.1", socket.getLocalPort(), false); }
        @Override public void close() throws Exception { socket.close(); }
    }

    private static List<RaceRequest> requests(HttpService svc, int n) {
        List<RaceRequest> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            HttpMessage m = new HttpMessage(Bytes.bytes("GET /" + i + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"));
            list.add(new RaceRequest("tab " + (i + 1), svc, m, new HttpClient.Options()));
        }
        return list;
    }

    public void run() {
        Harness.suite("race over sockets");

        Harness.test("the last byte of every request is held until the slowest request is ready, then each gets its own answer", () -> {
            int len = "GET /0 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".length();
            try (Server s = new Server(len, true)) {
                // The third request is made late; the first two must be held in the meantime.
                Sender slowThird = (svc, req, opt) -> {
                    if (req.path().equals("/2")) { try { Thread.sleep(500); } catch (InterruptedException ignored) { } }
                    return new HttpClient().send(svc, req, opt);
                };
                Round r = new RaceRunner(slowThird, new LastByteRelease(), 10_000, 10_000).run(requests(s.service(), 3), 1, null).rounds().get(0);
                Expect.isTrue(r.outcomes().stream().allMatch(Outcome::answered), "all answered: " + r.outcomes());
                for (int i = 0; i < 3; i++) {
                    Expect.equal(Bytes.str(r.outcomes().get(i).result().response.body()), "id/" + i, "request " + i + " got its own answer");
                }
                Expect.isFalse(r.timedOut(), "no timeout");
                long held = s.extraAfterHead.stream().filter("held"::equals).count();
                Expect.isTrue(held >= 2, "the two early requests were still missing their last byte after a pause (" + s.extraAfterHead + ")");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a refused connection fails one request and the others still complete", () -> {
            int len = "GET /0 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".length();
            try (Server s = new Server(len, true)) {
                List<RaceRequest> rs = requests(s.service(), 3);
                int dead;
                try (ServerSocket tmp = new ServerSocket(0)) { dead = tmp.getLocalPort(); }
                rs.set(1, new RaceRequest("dead", new HttpService("127.0.0.1", dead, false), rs.get(1).request(), new HttpClient.Options()));
                Round r = new RaceRunner(Sender.http(), new LastByteRelease(), 10_000, 10_000).run(rs, 1, null).rounds().get(0);
                Expect.isFalse(r.outcomes().get(1).answered(), "the dead one has no answer");
                Expect.isTrue(r.outcomes().get(0).answered() && r.outcomes().get(2).answered(), "the others answered");
                Expect.isFalse(r.timedOut(), "they were not held until the limit");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a server that never answers ends at the read limit and closes its sockets", () -> {
            int len = "GET /0 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".length();
            try (Server s = new Server(len, false)) {
                List<RaceRequest> rs = requests(s.service(), 2);
                for (RaceRequest q : rs) q.options().readTimeoutMs = 600;
                Round r = new RaceRunner(Sender.http(), new LastByteRelease(), 10_000, 10_000).run(rs, 1, null).rounds().get(0);
                Expect.isTrue(r.outcomes().stream().noneMatch(Outcome::answered), "no answers");
                Expect.equal(r.outcomes().get(0).error(), "timeout", "reported as a timeout");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
