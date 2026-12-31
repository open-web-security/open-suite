package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** The proxy with its kept connections and its answer-first recording, against servers that behave the ways real ones do. */
public final class ProxyRealWorldTest {

    public void run() {
        Harness.suite("proxy against real-world servers");

        Harness.test("one browser connection carries every kind of answer in turn, each whole, over few connections to the server", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                Expect.isTrue(b.send("GET", o.port(), "/echo/a", "").body().contains("GET /echo/a"), "plain");
                Expect.isTrue(b.send("POST", o.port(), "/chunked/b", "payload-b").body().endsWith("payload-b"), "chunked");
                Expect.equal(b.send("HEAD", o.port(), "/echo/c", "").status(), 200, "HEAD");
                Expect.equal(b.send("GET", o.port(), "/204", "").status(), 204, "204");
                Expect.equal(b.send("GET", o.port(), "/304", "").status(), 304, "304");
                Expect.isTrue(b.send("GET", o.port(), "/close/d", "").body().contains("GET /close/d"), "to the close");
                Expect.isTrue(b.send("GET", o.port(), "/echo/e", "").body().contains("GET /echo/e"), "and one after it");
                Expect.equal(o.requests.get(), 7, "every request reached the server once");
                Expect.isTrue(o.connections.get() <= 2, "over at most two connections to it: " + o.connections.get());
                Expect.isTrue(rig.awaitLogged(7), "and all are in the history");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a server that ends each connection after three answers is followed, announced or not", () -> {
            for (boolean announced : new boolean[]{true, false}) {
                HttpClient.closeIdle();
                try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                    o.maxPerConnection = 3;
                    o.announceClose = announced;
                    int wrong = 0;
                    for (int i = 0; i < 10; i++) {
                        ProxyRig.Response r = b.send("GET", o.port(), "/echo/" + i, "");
                        if (r.status() != 200 || !r.body().contains("GET /echo/" + i)) wrong++;
                    }
                    Expect.equal(wrong, 0, (announced ? "announced" : "silent") + ": every answer is its own");
                    Expect.equal(o.requests.get(), 10, "and reached the server once");
                } catch (Exception e) { throw new RuntimeException(e); }
            }
        });

        Harness.test("a server that closes idle connections without a word is no trouble to a browser that pauses", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                o.idleCloseMs = 150;
                for (int i = 0; i < 4; i++) {
                    ProxyRig.Response r = b.send("GET", o.port(), "/echo/" + i, "");
                    Expect.isTrue(r.status() == 200 && r.body().contains("GET /echo/" + i), "answered " + i + ": " + r.status());
                    Thread.sleep(400);
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("eight browser connections at once, each request answered with its own answer and each recorded once", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin()) {
                o.delayMs = 3;
                AtomicInteger wrong = new AtomicInteger();
                List<Thread> ts = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    final int id = t;
                    Thread th = new Thread(() -> {
                        try (ProxyRig.Browser b = rig.browser()) {
                            for (int i = 0; i < 12; i++) {
                                String mark = id + "-" + i;
                                boolean post = i % 2 == 0;
                                ProxyRig.Response r = b.send(post ? "POST" : "GET", o.port(), "/echo/" + mark, post ? "body-" + mark : "");
                                if (r.status() != 200 || !r.body().contains("/echo/" + mark + " HTTP/1.1") || (post && !r.body().endsWith("body-" + mark))) wrong.incrementAndGet();
                            }
                        } catch (Exception e) { wrong.incrementAndGet(); }
                    });
                    ts.add(th);
                    th.start();
                }
                for (Thread th : ts) th.join(60_000);
                Expect.equal(wrong.get(), 0, "no answer was another's or missing");
                Expect.equal(o.requests.get(), 96, "the server saw each request once");
                Expect.isTrue(rig.awaitLogged(96), "recorded: " + rig.ctx.store().size());
                Expect.equal(rig.ctx.store().size(), 96, "once each");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a browser that goes before the answer comes does not stop the exchange being recorded, or spoil the next one", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin()) {
                o.delayMs = 300;
                ProxyRig.Browser gone = rig.browser();
                gone.write("GET", o.port(), "/echo/gone", "");
                Thread.sleep(50);
                gone.leave();
                Expect.isTrue(rig.awaitLogged(1), "the exchange is recorded all the same");
                try (ProxyRig.Browser b = rig.browser()) {
                    ProxyRig.Response r = b.send("GET", o.port(), "/echo/next", "");
                    Expect.isTrue(r.status() == 200 && r.body().contains("GET /echo/next"), "the next exchange is its own answer");
                }
                Expect.equal(o.connections.get(), 1, "on the connection the first one had kept");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
