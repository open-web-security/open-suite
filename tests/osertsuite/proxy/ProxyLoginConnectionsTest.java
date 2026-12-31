package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

/**
 * The server connections a browser connection keeps for a login tied to a connection (NTLM, Negotiate): one for each server, so a
 * request for another server never goes over the login's connection; kept whether or not "Use keep-alive for HTTP/1" is ticked; and
 * not used past the time the server said it would keep it.
 */
public final class ProxyLoginConnectionsTest {

    private static ProxyRig.Response ask(ProxyRig.Browser b, int port, String path, String auth) throws Exception {
        b.writeRaw("GET http://127.0.0.1:" + port + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n" + (auth.isEmpty() ? "" : "Authorization: " + auth + "\r\n") + "\r\n");
        return b.read(false);
    }

    public void run() {
        Harness.suite("proxy login connections");

        Harness.test("after a login, a request on the same browser connection for another server goes to that server, and the login stays", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin login = new FakeOrigin(); FakeOrigin other = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                Expect.equal(ask(b, login.port(), "/ntlm", "NTLM TYPE1").status(), 401, "challenged");
                Expect.equal(ask(b, login.port(), "/ntlm", "NTLM TYPE3").status(), 200, "logged in");
                ask(b, other.port(), "/echo/elsewhere", "");
                Expect.equal(other.requests.get(), 1, "the request for the other server reached it");
                Expect.isFalse(login.seen.contains("GET /echo/elsewhere"), "and not the server the login was made to: " + login.seen);
                Expect.equal(ask(b, login.port(), "/secret", "").status(), 200, "the login still holds on its own server afterwards");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("with keep-alive unticked, the default, a login through the proxy works and lasts for its browser connection", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(false); FakeOrigin o = new FakeOrigin()) {
                try (ProxyRig.Browser b = rig.browser()) {
                    Expect.equal(ask(b, o.port(), "/ntlm", "").status(), 401, "asked to log in");
                    o.resetCounters();
                    Expect.equal(ask(b, o.port(), "/ntlm", "NTLM TYPE1").status(), 401, "challenged");
                    Expect.equal(ask(b, o.port(), "/ntlm", "NTLM TYPE3").status(), 200, "logged in");
                    Expect.equal(ask(b, o.port(), "/secret", "").status(), 200, "and still in for the next request with no header");
                    Expect.equal(o.connections.get(), 1, "the login and what follows it went over one server connection");
                }
                o.resetCounters();
                try (ProxyRig.Browser plain = rig.browser()) {
                    for (int i = 0; i < 3; i++) Expect.isTrue(plain.send("GET", o.port(), "/echo/" + i, "").body().contains("GET /echo/" + i), "answered " + i);
                }
                Expect.equal(o.connections.get(), 3, "a browser connection with no such login still has a server connection for each request");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a login's connection is not used past the time the server said it would keep it", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                o.keepAliveTimeoutSeconds = 2;
                Expect.equal(ask(b, o.port(), "/ntlm", "NTLM TYPE1").status(), 401, "challenged");
                Expect.equal(ask(b, o.port(), "/ntlm", "NTLM TYPE3").status(), 200, "logged in");
                Thread.sleep(1800);
                o.resetCounters();
                Expect.isTrue(ask(b, o.port(), "/echo/later", "").body().contains("GET /echo/later"), "answered");
                Expect.equal(o.connections.get(), 1, "on a new connection, as the server said it would have closed the old one by now");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
