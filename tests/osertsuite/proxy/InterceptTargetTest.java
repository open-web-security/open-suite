package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A held request can be sent to another host, port or protocol than the one the browser asked for, and its answer can be held
 * too even when response interception is off. The Host header is left as it is: only where the request is sent changes.
 */
public final class InterceptTargetTest {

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
        rig.server.interceptQueue().setPresenter(held -> { });
        rig.server.interceptRequests = requests;
        rig.server.interceptResponses = responses;
        rig.server.interceptingEnabled = true;
    }

    private static HttpMessage get(String path) {
        return new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: a.test\r\n\r\n").getBytes());
    }

    private static HttpService svc() { return new HttpService("a.test", 80, false); }

    public void run() {
        Harness.suite("intercept: edit target and hold the response");

        // ---- the target as typed ----
        Harness.test("a typed target becomes a service, with the port of the protocol when none is typed", () -> {
            Expect.equal(TargetEdit.parse("example.org", "", true), new HttpService("example.org", 443, true), "https default");
            Expect.equal(TargetEdit.parse("example.org", "  ", false), new HttpService("example.org", 80, false), "http default");
            Expect.equal(TargetEdit.parse("  127.0.0.1 ", "8080", false), new HttpService("127.0.0.1", 8080, false), "trimmed, with a port");
            Expect.equal(TargetEdit.parse("[::1]", "65535", true), new HttpService("::1", 65535, true), "an IPv6 literal loses its brackets; the highest port");
            Expect.equal(TargetEdit.parse("localhost", "1", false).port(), 1, "the lowest port");
            Expect.equal(TargetEdit.parse("_dmarc.example.org", "", false).host(), "_dmarc.example.org", "an underscore name");
            Expect.equal(TargetEdit.parse("Example.ORG", "", false).host(), "Example.ORG", "case is kept");
            Expect.equal(TargetEdit.parse("10.0.0.255", "", false).host(), "10.0.0.255", "an IPv4 address");
            Expect.equal(TargetEdit.parse("[::ffff:1.2.3.4]", "", false).host(), "::ffff:1.2.3.4", "a mapped IPv6 address");
            Expect.equal(TargetEdit.parse("a".repeat(63) + ".org", "", false).host(), "a".repeat(63) + ".org", "the longest label");
        });

        Harness.test("a target that cannot be a host and port is refused with a reason", () -> {
            String[][] bad = {
                    {"", "80"}, {"   ", "80"}, {"a b", "80"}, {"a/b", "80"}, {"a@b", "80"}, {"a?b", "80"}, {"a#b", "80"},
                    {"http://a", "80"}, {"a:80", "80"}, {"a\r\nb", "80"}, {"a\u0000b", "80"}, {"a\\b", "80"},
                    {"exämple.org", "80"}, {"-", "80"}, {"[::1", "80"}, {"[not:ipv6]", "80"}, {"[]", "80"},
                    {"a..b", "80"}, {"a.", "80"}, {".a", "80"}, {"1.2.3", "80"}, {"999.1.1.1", "80"}, {"[fe80::1%eth0]", "80"}, {"[::]x", "80"},
                    {"a".repeat(64) + ".org", "80"}, {("a".repeat(60) + ".").repeat(5) + "org", "80"},
                    {"a", "0"}, {"a", "65536"}, {"a", "-1"}, {"a", "http"}, {"a", "80.5"}, {"a", "99999999999"}, {"a", "+80"}};
            for (String[] b : bad) {
                try { TargetEdit.parse(b[0], b[1], false); throw new AssertionError("accepted host '" + b[0] + "' port '" + b[1] + "'"); }
                catch (IllegalArgumentException expected) {
                    Expect.isTrue(!expected.getMessage().isBlank(), "a reason for '" + b[0] + "' / '" + b[1] + "'");
                }
            }
        });

        Harness.test("null host or port is refused, not thrown as a null pointer", () -> {
            try { TargetEdit.parse(null, "80", false); throw new AssertionError("null host accepted"); } catch (IllegalArgumentException expected) { }
            Expect.equal(TargetEdit.parse("a", null, false).port(), 80, "no port typed is the default");
        });

        // ---- the held message ----
        Harness.test("only a held HTTP request can be retargeted or have its response held", () -> {
            InterceptQueue.Pending req = new InterceptQueue.Pending(svc(), get("/x"), true, null);
            InterceptQueue.Pending resp = new InterceptQueue.Pending(svc(), get("/x"), false, get("/x"));
            Expect.isTrue(req.target() == null && !req.holdsResponse(), "nothing set at first");
            req.retarget(new HttpService("b.test", 81, true));
            req.holdResponse(true);
            Expect.equal(req.target(), new HttpService("b.test", 81, true), "target kept");
            Expect.isTrue(req.holdsResponse(), "flag kept");
            req.retarget(null);
            Expect.isTrue(req.target() == null, "a target can be cleared");
            for (Runnable r : List.<Runnable>of(() -> resp.retarget(svc()), () -> resp.holdResponse(true))) {
                try { r.run(); throw new AssertionError("a response accepted a request-only change"); } catch (IllegalStateException expected) { }
            }
            InterceptQueue.Pending ws = new InterceptQueue.Pending(svc(),
                    new osertsuite.core.WebSocketMessage(1, "a.test", osertsuite.core.WebSocketMessage.Direction.C2S, osertsuite.core.WebSocketMessage.Op.TEXT, new byte[0], false), "ws://a.test/");
            try { ws.retarget(svc()); throw new AssertionError("a WebSocket message was retargeted"); } catch (IllegalStateException expected) { }
        });

        Harness.test("the status line says where a held request will be sent", () -> {
            InterceptQueue.Pending req = new InterceptQueue.Pending(svc(), get("/x"), true, null);
            Expect.equal(ProxyTool.InterceptPanel.statusFor(req), "Request to http://a.test", "as before when nothing is changed");
            req.retarget(new HttpService("b.test", 8443, true));
            Expect.equal(ProxyTool.InterceptPanel.statusFor(req), "Request to https://b.test:8443", "the line names where it is sent");
            req.holdResponse(true);
            Expect.equal(ProxyTool.InterceptPanel.statusFor(req), "Request to https://b.test:8443", "holding the response does not change it");
            InterceptQueue.Pending resp = new InterceptQueue.Pending(svc(), get("/x"), false, get("/x"));
            Expect.equal(ProxyTool.InterceptPanel.statusFor(resp), "Response from http://a.test", "a response is unchanged");
        });

        Harness.test("a request already forwarded or dropped refuses a late change instead of losing it", () -> {
            InterceptQueue.Pending req = new InterceptQueue.Pending(svc(), get("/x"), true, null);
            req.resolve(InterceptQueue.Action.FORWARD, null);
            try { req.retarget(new HttpService("b.test", 80, false)); throw new AssertionError("a late target was taken"); } catch (IllegalStateException expected) { }
            try { req.holdResponse(true); throw new AssertionError("a late hold was taken"); } catch (IllegalStateException expected) { }
            Expect.isTrue(req.target() == null && !req.holdsResponse(), "nothing was changed");
        });

        // ---- through the proxy ----
        Harness.test("a request sent to another target reaches that one and not the one it was asked for", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin asked = new FakeOrigin(); FakeOrigin chosen = new FakeOrigin();
                 ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<LogEntry> logged = new AtomicReference<>();
                rig.server.setObserver(new ProxyServer.Observer() {
                    public void exchangeLogged(LogEntry entry) { logged.set(entry); }
                    public void statusChanged(String text) { }
                });
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", asked.port(), "/echo/where", ""), got);
                InterceptQueue.Pending p = awaitHeld(rig, true);
                p.retarget(new HttpService("127.0.0.1", chosen.port(), false));
                p.resolve(InterceptQueue.Action.FORWARD, null);
                t.join(10_000);
                Expect.equal(chosen.seen.toString(), "[GET /echo/where]", "the chosen server saw it");
                Expect.equal(chosen.hosts.toString(), "[127.0.0.1:" + asked.port() + "]", "with the Host header of the server first asked for");
                Expect.equal(asked.requests.get(), 0, "the server first asked for saw nothing");
                Expect.isTrue(got.get().body().contains("GET /echo/where"), "the browser has the chosen server's answer: " + got.get().body());
                long end = System.currentTimeMillis() + 3000;
                while (logged.get() == null && System.currentTimeMillis() < end) Thread.sleep(10);
                Expect.isTrue(logged.get() != null && logged.get().service().port() == chosen.port(), "the history shows where it was sent");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a new target together with an edited request sends the edit to the new target", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin asked = new FakeOrigin(); FakeOrigin chosen = new FakeOrigin();
                 ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", asked.port(), "/echo/one", ""), got);
                InterceptQueue.Pending p = awaitHeld(rig, true);
                p.retarget(new HttpService("127.0.0.1", chosen.port(), false));
                p.resolve(InterceptQueue.Action.FORWARD,
                        new String(p.message.raw(), java.nio.charset.StandardCharsets.ISO_8859_1).replace("/echo/one", "/echo/two")
                                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                t.join(10_000);
                Expect.equal(chosen.seen.toString(), "[GET /echo/two]", "edit and target both applied");
                Expect.equal(asked.requests.get(), 0, "the first server saw nothing");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a target that is dropped sends nothing anywhere", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin asked = new FakeOrigin(); FakeOrigin chosen = new FakeOrigin();
                 ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", asked.port(), "/echo/gone", ""), got);
                InterceptQueue.Pending p = awaitHeld(rig, true);
                p.retarget(new HttpService("127.0.0.1", chosen.port(), false));
                p.resolve(InterceptQueue.Action.DROP, null);
                t.join(10_000);
                Expect.equal(asked.requests.get() + chosen.requests.get(), 0, "neither server saw it");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a request nobody retargets goes where it was asked, as before", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin asked = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", asked.port(), "/echo/plain", ""), got);
                awaitHeld(rig, true).resolve(InterceptQueue.Action.FORWARD, null);
                t.join(10_000);
                Expect.equal(asked.seen.toString(), "[GET /echo/plain]", "the asked-for server saw it");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a target that cannot be reached is an error to the browser, not a hang", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin asked = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", asked.port(), "/echo/lost", ""), got);
                InterceptQueue.Pending p = awaitHeld(rig, true);
                int dead;
                try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) { dead = s.getLocalPort(); }
                p.retarget(new HttpService("127.0.0.1", dead, false));
                p.resolve(InterceptQueue.Action.FORWARD, null);
                t.join(15_000);
                Expect.isFalse(t.isAlive(), "the browser was answered");
                Expect.equal(asked.requests.get(), 0, "the first server was not tried instead");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a response held on request is held with response interception off, and let go on forward", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/hold", ""), got);
                InterceptQueue.Pending req = awaitHeld(rig, true);
                req.holdResponse(true);
                req.resolve(InterceptQueue.Action.FORWARD, null);
                rig.server.interceptQueue().completed(req);
                InterceptQueue.Pending resp = awaitHeld(rig, false);
                Expect.isTrue(got.get() == null, "the browser has nothing while the response is held");
                Expect.equal(o.seen.toString(), "[GET /echo/hold]", "the server was asked once");
                resp.resolve(InterceptQueue.Action.FORWARD, null);
                t.join(10_000);
                Expect.isTrue(got.get().body().contains("GET /echo/hold"), "released: the browser has its answer");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("notes and a highlight given while a request is held are on its history row once it is logged", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/noted", ""), got);
                InterceptQueue.Pending req = awaitHeld(rig, true);
                req.setNotes("login form");
                req.setHighlight("red");
                req.resolve(InterceptQueue.Action.FORWARD, null);
                t.join(10_000);
                Expect.isTrue(rig.awaitLogged(1), "logged");
                osertsuite.core.LogEntry e = rig.ctx.store().all().get(0);
                Expect.equal(e.notes(), "login form", "the notes");
                Expect.equal(e.highlight(), "red", "the highlight");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the held response can be dropped, and the browser gets no answer", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/dropresp", ""), got);
                InterceptQueue.Pending req = awaitHeld(rig, true);
                req.holdResponse(true);
                req.resolve(InterceptQueue.Action.FORWARD, null);
                rig.server.interceptQueue().completed(req);
                awaitHeld(rig, false).resolve(InterceptQueue.Action.DROP, null);
                t.join(10_000);
                Expect.equal(got.get().status(), 0, "no answer for the browser");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("only the marked request has its response held; the next one runs through", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/first", ""), got);
                InterceptQueue.Pending req = awaitHeld(rig, true);
                req.holdResponse(true);
                req.resolve(InterceptQueue.Action.FORWARD, null);
                rig.server.interceptQueue().completed(req);
                awaitHeld(rig, false).resolve(InterceptQueue.Action.FORWARD, null);
                t.join(10_000);
                AtomicReference<ProxyRig.Response> second = new AtomicReference<>();
                Thread t2 = async(() -> b.send("GET", o.port(), "/echo/second", ""), second);
                awaitHeld(rig, true).resolve(InterceptQueue.Action.FORWARD, null);
                t2.join(10_000);
                Expect.isTrue(second.get().body().contains("GET /echo/second"), "the second answer came with no hold");
                Expect.isTrue(rig.server.interceptQueue().held().isEmpty(), "nothing else held");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a request marked for its response, with interception switched off before the answer, is not held", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, false);
                o.delayMs = 300;
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/off", ""), got);
                InterceptQueue.Pending req = awaitHeld(rig, true);
                req.holdResponse(true);
                req.resolve(InterceptQueue.Action.FORWARD, null);
                rig.server.interceptingEnabled = false;
                t.join(10_000);
                Expect.isTrue(got.get().body().contains("GET /echo/off"), "the switch off wins: the answer came through");
                Expect.isTrue(rig.server.interceptQueue().held().isEmpty(), "nothing held");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("with response interception on, a marked request still has exactly one response held", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                intercept(rig, true, true);
                AtomicReference<ProxyRig.Response> got = new AtomicReference<>();
                Thread t = async(() -> b.send("GET", o.port(), "/echo/both", ""), got);
                InterceptQueue.Pending req = awaitHeld(rig, true);
                req.holdResponse(true);
                req.resolve(InterceptQueue.Action.FORWARD, null);
                rig.server.interceptQueue().completed(req);
                awaitHeld(rig, false).resolve(InterceptQueue.Action.FORWARD, null);
                t.join(10_000);
                Expect.isTrue(got.get().body().contains("GET /echo/both"), "answered after one release");
                Expect.isTrue(rig.server.interceptQueue().held().isEmpty(), "no second hold");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
