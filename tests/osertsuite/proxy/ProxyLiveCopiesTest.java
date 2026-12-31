package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.NetworkConfig;
import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The proxy with the live audit on, as it is by default: the traffic goes where the user's settings send it, the history's IP
 * column names the server it reached, and the audit is handed a copy of each exchange, the request as it was sent and the
 * response as the server sent it.
 */
public final class ProxyLiveCopiesTest {

    /** One copy as the audit was handed it. */
    private record Copy(HttpService svc, HttpMessage request, HttpMessage response, long sent) {}

    private static List<Copy> audit(ProxyRig rig) {
        List<Copy> copies = new CopyOnWriteArrayList<>();
        rig.ctx.setLiveCopies((svc, request, response, sent, took) -> copies.add(new Copy(svc, request, response, sent)));
        return copies;
    }

    private static LogEntry logged(ProxyRig rig, int i) throws Exception {
        Expect.isTrue(rig.awaitLogged(i + 1), "exchange " + i + " is in the history");
        return rig.ctx.store().get(i);
    }

    public void run() {
        Harness.suite("proxy with the live audit on");

        Harness.test("a request goes straight to its server, the IP column names that server, and the audit gets a copy", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                List<Copy> copies = audit(rig);
                Expect.isTrue(b.send("GET", o.port(), "/echo/live", "").body().contains("GET /echo/live"), "answered by the server itself");
                Expect.isTrue(o.seen.stream().anyMatch(l -> l.startsWith("GET /echo/live")), "which saw the request");
                Expect.equal(logged(rig, 0).remoteIp(), "127.0.0.1", "the IP column names the server's own address");
                Expect.equal(copies.size(), 1, "the audit was handed one copy");
                Copy c = copies.get(0);
                Expect.equal(c.svc().port(), o.port(), "of the exchange with that server");
                Expect.isTrue(c.request().startLine().startsWith("GET /echo/live"), "the request as it was sent: " + c.request().startLine());
                Expect.isTrue(c.response().bodyText().contains("GET /echo/live"), "the response as it came back");
                Expect.isTrue(c.sent() > 0, "with when it was sent");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a DNS override holds with the audit on: the request goes to the address the setting gives", () -> {
            HttpClient.closeIdle();
            Settings s = null;
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                s = rig.ctx.settings();
                s.set(NetworkConfig.DNS_OVERRIDES, "true\tlive-override.test\t127.0.0.1\n");
                List<Copy> copies = audit(rig);
                String host = "live-override.test:" + o.port();
                b.writeRaw("GET http://" + host + "/echo/override HTTP/1.1\r\nHost: " + host + "\r\n\r\n");
                Expect.isTrue(b.read(false).body().contains("GET /echo/override"), "answered by the server at the address the override gives");
                Expect.equal(logged(rig, 0).remoteIp(), "127.0.0.1", "the IP column names that address");
                Expect.equal(copies.size(), 1, "and the audit was handed a copy");
                Expect.equal(copies.get(0).svc().host(), "live-override.test", "under the name the browser asked for");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                if (s != null) s.remove(NetworkConfig.DNS_OVERRIDES);
            }
        });

        Harness.test("the copy is the response as the server sent it, whatever the proxy then changes for the browser", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                List<Copy> copies = audit(rig);
                rig.server.matchReplace.add(new osertsuite.proxy.MatchReplaceRule(true, osertsuite.proxy.MatchReplaceRule.RESP_BODY, "echo/changed", "echo/CHANGED", ""));
                ProxyRig.Response r = b.send("GET", o.port(), "/echo/changed", "");
                Expect.isTrue(r.body().contains("GET /echo/CHANGED"), "the browser was handed the changed response: " + r.body());
                Expect.equal(copies.size(), 1, "the audit was handed a copy");
                Expect.isTrue(copies.get(0).response().bodyText().contains("GET /echo/changed"), "of the server's own response, unchanged");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
