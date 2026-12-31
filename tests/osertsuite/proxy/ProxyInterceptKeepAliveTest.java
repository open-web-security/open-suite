package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Intercept with a kept connection to the server and the browser answered before the exchange is recorded: a request held and
 * edited reaches the server as edited and once; one dropped never reaches it; a response held is not recorded until it is let
 * go, and is recorded as it was let go; and none of it spoils the connections kept for the next exchange.
 */
public final class ProxyInterceptKeepAliveTest {

    private static final String RESPOND_FIRST = "osertsuite.proxy.respondFirst";

    private static InterceptQueue.Pending awaitHeld(ProxyRig rig, boolean request) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            for (InterceptQueue.Pending p : rig.server.interceptQueue().held()) if (p.isRequest == request) return p;
            Thread.sleep(10);
        }
        throw new AssertionError("nothing was held within five seconds");
    }

    private static Thread async(java.util.concurrent.Callable<ProxyRig.Response> call, AtomicReference<ProxyRig.Response> into) {
        Thread t = new Thread(() -> {
            try { into.set(call.call()); } catch (Exception e) { into.set(new ProxyRig.Response(-1, "", String.valueOf(e), true)); }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void intercept(ProxyRig rig, boolean requests, boolean responses) {
        rig.server.interceptQueue().setPresenter(held -> { });   // a presenter is what makes the queue hold
        rig.server.interceptRequests = requests;
        rig.server.interceptResponses = responses;
        rig.server.interceptingEnabled = true;
    }

    public void run() {
        Harness.suite("proxy intercept with kept connections");

        Harness.test("a request held and edited reaches the server as edited, once, and the next one uses the same connection", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/orig", ""), got);
                InterceptQueue.Pending p = awaitHeld(rig, true);
                Expect.equal(o.requests.get(), 0, "held: the server has not seen it");
                p.resolve(InterceptQueue.Action.FORWARD, new String(p.message.raw(), StandardCharsets.ISO_8859_1).replace("/echo/orig", "/echo/edited").getBytes(StandardCharsets.ISO_8859_1));
                t.join(10_000);
                Expect.isTrue(got.get().body().contains("GET /echo/edited"), "the browser has the answer to the edit: " + got.get().body());
                Expect.equal(o.seen.toString(), "[GET /echo/edited]", "the server saw the edit and only that");
                rig.server.interceptingEnabled = false;
                Expect.isTrue(b.send("GET", o.port(), "/echo/second", "").body().contains("GET /echo/second"), "the next exchange");
                Expect.equal(o.connections.get(), 1, "over one connection to the server");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a request dropped never reaches the server, and the next exchange is its own", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/dropped", ""), got);
                awaitHeld(rig, true).resolve(InterceptQueue.Action.DROP, null);
                t.join(10_000);
                Expect.equal(got.get().status(), 0, "the browser gets no answer");
                Expect.equal(o.requests.get(), 0, "the server never saw it");
                rig.server.interceptingEnabled = false;
                try (ProxyRig.Browser again = rig.browser()) {
                    Expect.isTrue(again.send("GET", o.port(), "/echo/after", "").body().contains("GET /echo/after"), "the next exchange");
                }
                Expect.equal(o.seen.toString(), "[GET /echo/after]", "the server saw only that");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        for (boolean first : new boolean[]{true, false}) {
            Harness.test("a response held is not recorded until it is let go, and is recorded as let go (answer first " + (first ? "on" : "off") + ")", () -> {
                String before = System.getProperty(RESPOND_FIRST);
                System.setProperty(RESPOND_FIRST, String.valueOf(first));
                HttpClient.closeIdle();
                try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                    intercept(rig, false, true);
                    AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                    Thread t = async(() -> b.send("GET", o.port(), "/echo/r", ""), got);
                    InterceptQueue.Pending p = awaitHeld(rig, false);
                    Thread.sleep(200);
                    Expect.equal(rig.ctx.store().size(), 0, "held: not recorded");
                    Expect.isTrue(got.get() == null, "and the browser has no answer yet");
                    p.resolve(InterceptQueue.Action.FORWARD, new String(p.message.raw(), StandardCharsets.ISO_8859_1).replace("GET /echo/r", "XXX /echo/r").getBytes(StandardCharsets.ISO_8859_1));
                    t.join(10_000);
                    Expect.isTrue(got.get().body().startsWith("XXX /echo/r"), "the browser has the edited answer: " + got.get().body());
                    Expect.isTrue(rig.awaitLogged(1), "recorded once it is let go");
                    LogEntry e = rig.ctx.store().get(0);
                    Expect.isTrue(e.response().bodyText().startsWith("XXX /echo/r"), "as it was let go");
                    Expect.equal(rig.ctx.store().size(), 1, "once");
                } catch (Exception e) { throw new RuntimeException(e); }
                finally { if (before == null) System.clearProperty(RESPOND_FIRST); else System.setProperty(RESPOND_FIRST, before); }
            });
        }

        Harness.test("a response dropped reaches no one and is not recorded, and the server's connection is still good for the next exchange", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, false, true);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/lost", ""), got);
                awaitHeld(rig, false).resolve(InterceptQueue.Action.DROP, null);
                t.join(10_000);
                Expect.equal(got.get().status(), 0, "the browser gets nothing");
                Thread.sleep(300);
                Expect.equal(rig.ctx.store().size(), 0, "nothing is recorded");
                rig.server.interceptingEnabled = false;
                try (ProxyRig.Browser again = rig.browser()) {
                    Expect.isTrue(again.send("GET", o.port(), "/echo/next", "").body().contains("GET /echo/next"), "the next exchange is its own answer");
                }
                Expect.equal(o.connections.get(), 1, "on the connection that was kept");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
