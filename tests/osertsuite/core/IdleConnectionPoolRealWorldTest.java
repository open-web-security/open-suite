package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** The connection pool against servers that behave the ways real ones do: timeouts, last requests, chunks, no length, half a body. */
public final class IdleConnectionPoolRealWorldTest {

    private static HttpClient.Result send(FakeOrigin o, String method, String path, String body, int readTimeoutMs) {
        HttpClient.Options opt = new HttpClient.Options();
        opt.keepAlive = true;
        opt.platformAuth = false;
        opt.readTimeoutMs = readTimeoutMs;
        String raw = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: " + body.length() + "\r\n\r\n" + body;
        return new HttpClient().send(new HttpService("127.0.0.1", o.port(), false), new HttpMessage(Bytes.bytes(raw)), opt);
    }

    private static HttpClient.Result send(FakeOrigin o, String method, String path) { return send(o, method, path, "", 5000); }

    public void run() {
        Harness.suite("idle connection pool, real servers");

        Harness.test("a server that says how long it keeps an idle connection is believed", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                o.keepAliveTimeoutSeconds = 1;   // the client takes 0.5 s of it
                Expect.isTrue(send(o, "GET", "/a").ok(), "first");
                Expect.isTrue(send(o, "GET", "/b").ok(), "soon after");
                Expect.equal(o.connections.get(), 1, "the same connection soon after");
                Thread.sleep(800);
                Expect.isTrue(send(o, "GET", "/c").ok(), "after the time it named");
                Expect.equal(o.connections.get(), 2, "a new connection, not one the server is about to close");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a server that says this is its last request on the connection gets a new one next time", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                o.keepAliveTimeoutSeconds = 5;
                o.keepAliveMax = 1;
                for (int i = 0; i < 3; i++) Expect.isTrue(send(o, "GET", "/a").ok(), "answered");
                Expect.equal(o.connections.get(), 3, "no connection kept");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a server that closes an idle connection without a word costs a GET nothing", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                o.idleCloseMs = 150;
                for (int i = 0; i < 4; i++) {
                    HttpClient.Result r = send(o, "GET", "/echo/" + i);
                    Expect.isTrue(r.ok() && r.response.bodyText().contains("/echo/" + i), "answered: " + r.error);
                    Thread.sleep(400);   // longer than the server waits
                }
                Expect.equal(o.connections.get(), 4, "each GET had to find a new connection, and none failed");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("an answer that runs to the close, a chunked one, HEAD, 204 and 304 each come whole, and only the framed ones keep the connection", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                HttpClient.Result close = send(o, "GET", "/close/x");
                Expect.isTrue(close.ok() && close.response.bodyText().contains("GET /close/x"), "to the close: " + close.error);
                Expect.isTrue(send(o, "POST", "/chunked/y", "payload-y", 5000).response.bodyText().endsWith("payload-y"), "chunked, whole");
                Expect.isTrue(send(o, "HEAD", "/echo/z").ok(), "HEAD");
                HttpClient.Result nc = send(o, "GET", "/204");
                Expect.isTrue(nc.ok() && nc.response.statusCode() == 204, "204");
                Expect.equal(send(o, "GET", "/304").response.statusCode(), 304, "304");
                Expect.isTrue(send(o, "GET", "/echo/last").response.bodyText().contains("/echo/last"), "and the next is the right answer");
                Expect.equal(o.connections.get(), 2, "one connection for the answer that ended with it, one for all the framed ones");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a connection that gave half an answer is never used again, so the next answer is not that one's rest", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                HttpClient.Result stalled = send(o, "GET", "/stall", "", 600);
                Expect.isFalse(stalled.ok(), "the half answer times out");
                HttpClient.Result next = send(o, "GET", "/echo/after");
                Expect.isTrue(next.ok() && next.response.bodyText().startsWith("GET /echo/after"), "the next is its own answer: " + next.error);
                Expect.equal(o.connections.get(), 2, "on a connection of its own");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("sixteen threads, four hundred requests of every kind: each gets exactly its own answer", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                o.maxPerConnection = 7;    // announced: connections come and go
                o.delayMs = 2;
                AtomicInteger wrong = new AtomicInteger(), failed = new AtomicInteger();
                List<Thread> ts = new ArrayList<>();
                for (int t = 0; t < 16; t++) {
                    final int id = t;
                    Thread th = new Thread(() -> {
                        for (int i = 0; i < 25; i++) {
                            String mark = id + "-" + i, kind = i % 3 == 0 ? "/chunked/" : "/echo/";
                            boolean post = i % 2 == 0;
                            HttpClient.Result r = send(o, post ? "POST" : "GET", kind + mark, post ? "body-" + mark : "", 10_000);
                            if (!r.ok()) { failed.incrementAndGet(); continue; }
                            String text = r.response.bodyText();
                            if (!text.contains(kind + mark + " HTTP/1.1") || (post && !text.endsWith("body-" + mark))) wrong.incrementAndGet();
                        }
                    });
                    ts.add(th);
                    th.start();
                }
                for (Thread th : ts) th.join(60_000);
                Expect.equal(failed.get(), 0, "none failed");
                Expect.equal(wrong.get(), 0, "none got another's answer");
                Expect.equal(o.requests.get(), 400, "the server saw each request once");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
