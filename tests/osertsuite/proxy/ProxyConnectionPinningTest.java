package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.PlatformAuth;
import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A login the server ties to a connection (NTLM, Negotiate) works through the proxy, however busy it is: from the first request that
 * offers one the browser's connection has a server connection of its own, for the whole of the handshake and for as long as the
 * login is wanted, and it ends with the browser's connection. Before, every request went over a connection of its own, so the
 * handshake could not work at all; with a shared pool it worked only when nothing else was being sent to the host.
 */
public final class ProxyConnectionPinningTest {

    private static ProxyRig.Response ask(ProxyRig.Browser b, int port, String path, String auth) throws Exception {
        b.writeRaw("GET http://127.0.0.1:" + port + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n" + (auth.isEmpty() ? "" : "Authorization: " + auth + "\r\n") + "\r\n");
        return b.read(false);
    }

    /** Browsers that keep asking the origin for something else, so that the shared pool is in use all the time. */
    private static List<Thread> noise(ProxyRig rig, FakeOrigin o, AtomicBoolean stop, int browsers) {
        List<Thread> ts = new ArrayList<>();
        for (int t = 0; t < browsers; t++) {
            Thread th = new Thread(() -> {
                try (ProxyRig.Browser b = rig.browser()) { while (!stop.get()) b.send("GET", o.port(), "/echo/noise", ""); }
                catch (Exception ignored) { }
            });
            th.setDaemon(true);
            ts.add(th);
            th.start();
        }
        return ts;
    }

    public void run() {
        Harness.suite("proxy connection pinning");

        Harness.test("which requests offer a login tied to the connection", () -> {
            String base = "GET / HTTP/1.1\r\nHost: x\r\n";
            Expect.isTrue(ProxyServer.connectionBound(new HttpMessage((base + "Authorization: NTLM TlRMTVNTUAAB\r\n\r\n").getBytes())), "NTLM");
            Expect.isTrue(ProxyServer.connectionBound(new HttpMessage((base + "authorization: negotiate YIIB\r\n\r\n").getBytes())), "Negotiate, in any case");
            Expect.isTrue(ProxyServer.connectionBound(new HttpMessage((base + "Proxy-Authorization: NTLM TlRM\r\n\r\n").getBytes())), "to a proxy");
            Expect.isFalse(ProxyServer.connectionBound(new HttpMessage((base + "Authorization: Basic eDp5\r\n\r\n").getBytes())), "Basic is not");
            Expect.isFalse(ProxyServer.connectionBound(new HttpMessage((base + "Authorization: Bearer abc\r\n\r\n").getBytes())), "nor Bearer");
            Expect.isFalse(ProxyServer.connectionBound(new HttpMessage((base + "\r\n").getBytes())), "nor none");
        });

        Harness.test("a login tied to the connection works through a busy proxy, every time, and what it proves lasts for the browser's connection and no other", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin()) {
                AtomicBoolean stop = new AtomicBoolean();
                List<Thread> ts = noise(rig, o, stop, 4);
                int worked = 0, kept = 0, other401 = 0;
                for (int i = 0; i < 40; i++) {
                    try (ProxyRig.Browser b = rig.browser()) {
                        boolean ok = ask(b, o.port(), "/ntlm", "").status() == 401
                                && ask(b, o.port(), "/ntlm", "NTLM TYPE1").status() == 401
                                && ask(b, o.port(), "/ntlm", "NTLM TYPE3").status() == 200;
                        if (ok) worked++;
                        if (ok && ask(b, o.port(), "/secret", "").status() == 200) kept++;
                        try (ProxyRig.Browser stranger = rig.browser()) {
                            if (ask(stranger, o.port(), "/secret", "").status() == 401) other401++;
                        }
                    }
                }
                stop.set(true);
                for (Thread th : ts) th.join(10_000);
                Expect.equal(worked, 40, "the handshake worked every time with other browsers busy on the same host");
                Expect.equal(kept, 40, "and the page that needs the login is open to the same browser connection with no header");
                Expect.equal(other401, 40, "while another browser connection is not logged in by it");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the server connection of a login ends with the browser's connection, and other traffic still shares the pool", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin()) {
                try (ProxyRig.Browser b = rig.browser()) {
                    ask(b, o.port(), "/ntlm", "NTLM TYPE1");
                    Expect.isTrue(ask(b, o.port(), "/ntlm", "NTLM TYPE3").status() == 200, "logged in");
                    Expect.equal(o.open.get(), 1, "one server connection for it");
                }
                long end = System.currentTimeMillis() + 5000;
                while (o.open.get() > 0 && System.currentTimeMillis() < end) Thread.sleep(20);
                Expect.equal(o.open.get(), 0, "gone with the browser's connection");
                o.resetCounters();
                try (ProxyRig.Browser b = rig.browser()) {
                    for (int i = 0; i < 20; i++) Expect.isTrue(b.send("GET", o.port(), "/echo/" + i, "").status() == 200, "answered");
                }
                Expect.equal(o.connections.get(), 1, "requests with no such login share one kept connection, as before");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a caller's pin keeps the two steps of a login on one connection while other sends use the pool", () -> {
            HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); HttpClient.Pin pin = new HttpClient.Pin()) {
                AtomicBoolean stop = new AtomicBoolean();
                List<Thread> ts = noise(rig, o, stop, 4);
                HttpService svc = new HttpService("127.0.0.1", o.port(), false);
                int worked = 0;
                for (int i = 0; i < 30; i++) {
                    HttpClient.Options opt = new HttpClient.Options();
                    opt.pin = pin;
                    opt.platformAuth = false;
                    HttpClient.Result t1 = new HttpClient().send(svc, req("/ntlm", "NTLM TYPE1"), opt);
                    HttpClient.Result t3 = new HttpClient().send(svc, req("/ntlm", "NTLM TYPE3"), opt);
                    if (t1.ok() && t1.response.statusCode() == 401 && t3.ok() && t3.response.statusCode() == 200) worked++;
                    pin.close();
                }
                stop.set(true);
                for (Thread th : ts) th.join(10_000);
                Expect.equal(worked, 30, "every handshake kept to its connection");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the client's own platform login keeps its handshake on one connection however busy the host is", () -> {
            HttpClient.closeIdle();
            Settings s = new Settings();
            s.set(PlatformAuth.ROWS, "true\t127.0.0.1\tNTLMv2\talice\tpw\tCORP\tPC1\n");
            s.setBool(PlatformAuth.ON, true);
            PlatformAuth.bind(s);
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin()) {
                AtomicBoolean stop = new AtomicBoolean();
                List<Thread> ts = noise(rig, o, stop, 4);
                HttpService svc = new HttpService("127.0.0.1", o.port(), false);
                AtomicInteger worked = new AtomicInteger();
                List<Thread> askers = new ArrayList<>();
                for (int t = 0; t < 4; t++) {
                    Thread th = new Thread(() -> {
                        for (int i = 0; i < 12; i++) {
                            HttpClient.Options opt = new HttpClient.Options();
                            opt.keepAlive = true;
                            opt.platformAuth = true;
                            HttpClient.Result r = new HttpClient().send(svc, req("/ntlm", ""), opt);
                            if (r.ok() && r.response.statusCode() == 200) worked.incrementAndGet();
                        }
                    });
                    askers.add(th);
                    th.start();
                }
                for (Thread th : askers) th.join(60_000);
                stop.set(true);
                for (Thread th : ts) th.join(10_000);
                Expect.equal(worked.get(), 48, "all 48 requests logged in by the client, four at a time with the host busy");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { s.remove(PlatformAuth.ROWS); s.remove(PlatformAuth.ON); PlatformAuth.bind(null); }
        });
    }

    private static HttpMessage req(String path, String auth) {
        return new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n" + (auth.isEmpty() ? "" : "Authorization: " + auth + "\r\n") + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
    }
}
