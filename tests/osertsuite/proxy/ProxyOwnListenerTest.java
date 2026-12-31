package osertsuite.proxy;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** A request for the proxy's own listener, however the address is written, is refused at once and does not loop. */
public final class ProxyOwnListenerTest {

    public void run() {
        Harness.suite("proxy own listener");

        Harness.test("the machine's own addresses are recognised in every spelling, other hosts are not", () -> {
            for (String own : new String[]{"127.0.0.1", "127.1", "127.0.0.1.", "[::1]", "::1", "0.0.0.0", "::ffff:127.0.0.1"})
                Expect.isTrue(OwnAddress.is(own), own);
            for (String other : new String[]{"192.0.2.55", "203.0.113.9", ""})
                Expect.isFalse(OwnAddress.is(other), "[" + other + "]");
            Expect.isFalse(OwnAddress.is(null), "null");
        });

        Harness.test("a listener is reached by the address it is bound to, the wildcard, or any local address when it is on every interface, and by nothing else", () -> {
            java.net.InetAddress loop = java.net.InetAddress.getLoopbackAddress(), any = new java.net.InetSocketAddress(0).getAddress();
            Expect.isTrue(OwnAddress.reaches("127.1", loop), "loopback spelled short");
            Expect.isTrue(OwnAddress.reaches("::ffff:127.0.0.1", loop), "IPv4-mapped");
            Expect.isTrue(OwnAddress.reaches("0.0.0.0", loop), "the wildcard connects to this machine");
            Expect.isTrue(OwnAddress.reaches("localhost.", any), "a listener on every interface, by name");
            Expect.isFalse(OwnAddress.reaches("203.0.113.7", any), "not this machine");
            Expect.isFalse(OwnAddress.reaches("203.0.113.7", loop), "not this machine");
            Expect.isFalse(OwnAddress.reaches("127.0.0.2", loop), "another loopback address is not a listener bound to 127.0.0.1");
            Expect.isFalse(OwnAddress.reaches(null, loop), "no host");
        });

        Harness.test("a name is judged where the user's DNS settings send it: an override to this machine is the listener, one elsewhere is not", () -> {
            osertsuite.core.Settings s = new osertsuite.core.Settings();
            java.net.InetAddress loop = java.net.InetAddress.getLoopbackAddress();
            try {
                osertsuite.core.NetworkConfig.bind(s);
                s.set(osertsuite.core.NetworkConfig.DNS_OVERRIDES, "true\there.test\t127.0.0.1\ntrue\tlocalhost\t203.0.113.7\n");
                Expect.isTrue(OwnAddress.reaches("here.test", loop), "a name overridden to this machine");
                Expect.isFalse(OwnAddress.reaches("localhost", loop), "localhost overridden to another machine goes there, so it is not refused");
            } finally { s.remove(osertsuite.core.NetworkConfig.DNS_OVERRIDES); osertsuite.core.NetworkConfig.clearDnsCache(); osertsuite.core.NetworkConfig.bind(null); }
        });

        Harness.test("a plain request for the proxy's own port is answered with an error, not forwarded to itself", () -> {
            try (ProxyRig rig = new ProxyRig(); ProxyRig.Browser b = rig.browser()) {
                for (String spelling : new String[]{"127.1", "127.0.0.1.", "0.0.0.0"}) {
                    b.writeRaw("GET http://" + spelling + ":" + rig.port + "/loop HTTP/1.1\r\nHost: " + spelling + ":" + rig.port + "\r\n\r\n");
                    ProxyRig.Response r = b.read(false);
                    Expect.equal(r.status(), 502, spelling);
                    Expect.isTrue(r.body().contains("own listeners") || r.body().contains("could not determine"), spelling + ": " + r.body());
                    Expect.isFalse(r.body().contains("failed to connect"), spelling + " was forwarded: " + r.body());
                }
                Expect.equal(rig.ctx.store().size(), 0, "nothing was recorded as an exchange");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a CONNECT to the proxy's own port is refused", () -> {
            try (ProxyRig rig = new ProxyRig(); ProxyRig.Browser b = rig.browser()) {
                b.writeRaw("CONNECT 127.1:" + rig.port + " HTTP/1.1\r\nHost: 127.1:" + rig.port + "\r\n\r\n");
                Expect.equal(b.read(false).status(), 502, "refused, no tunnel");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
