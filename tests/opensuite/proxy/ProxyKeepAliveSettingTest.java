package opensuite.proxy;

import opensuite.core.HttpClient;
import opensuite.testkit.Expect;
import opensuite.testkit.FakeOrigin;
import opensuite.testkit.Harness;

/** The proxy keeps its connections to a server only when "Use keep-alive for HTTP/1" is ticked, and never reuses one the server has sent more on. */
public final class ProxyKeepAliveSettingTest {

    public void run() {
        Harness.suite("proxy keep-alive setting");

        Harness.test("with keep-alive unticked, the default, each request through the proxy has its own server connection", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(false); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                for (int i = 0; i < 4; i++) Expect.isTrue(b.send("GET", o.port(), "/echo/" + i, "").body().contains("GET /echo/" + i), "answered " + i);
                Expect.equal(o.connections.get(), 4, "four requests, four connections");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("with keep-alive ticked, the proxy keeps one server connection for a browser's requests in turn", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(true); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                for (int i = 0; i < 4; i++) Expect.isTrue(b.send("GET", o.port(), "/echo/" + i, "").body().contains("GET /echo/" + i), "answered " + i);
                Expect.equal(o.connections.get(), 1, "four requests, one connection");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a kept connection on which the server sent an answer nobody asked for is not used again", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(true); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                Expect.isTrue(b.send("GET", o.port(), "/extra/a", "").body().contains("GET /extra/a"), "the first answer");
                Thread.sleep(200);
                ProxyRig.Response next = b.send("GET", o.port(), "/echo/b", "");
                Expect.isTrue(next.body().contains("GET /echo/b"), "the next request gets its own answer, not the unasked one: " + next.body());
                Expect.equal(o.connections.get(), 2, "on a new connection");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
