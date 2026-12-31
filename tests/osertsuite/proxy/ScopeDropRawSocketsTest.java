package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.core.Scope;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.concurrent.atomic.AtomicInteger;

/** "Drop all out-of-scope requests" also holds for the connections that are not request/response sends: a tunnel passed through, and a WebSocket upgrade. */
public final class ScopeDropRawSocketsTest {

    public void run() {
        Harness.suite("scope drop on raw sockets");

        Harness.test("a WebSocket upgrade and a passed-through tunnel to an out-of-scope host never reach it", () -> {
            try (ServerSocket origin = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
                AtomicInteger connections = new AtomicInteger();
                Thread t = new Thread(() -> {
                    try { while (true) { origin.accept().close(); connections.incrementAndGet(); } } catch (Exception ignored) { }
                });
                t.setDaemon(true);
                t.start();
                int originPort = origin.getLocalPort();
                try (ProxyRig rig = new ProxyRig()) {
                    TlsPassThrough.add(rig.ctx.settings(), "127.0.0.1:" + originPort);
                    rig.ctx.scope().include().add(Scope.Rule.prefix("http://in-scope.example/", false));
                    rig.ctx.settings().setBool(SuiteContext.DROP_OUT_OF_SCOPE, true);
                    try (ProxyRig.Browser ws = rig.browser()) {
                        ws.writeRaw("GET http://127.0.0.1:" + originPort + "/feed HTTP/1.1\r\nHost: 127.0.0.1:" + originPort
                                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n");
                        Expect.equal(ws.read(false).status(), 502, "the upgrade is refused");
                    }
                    try (ProxyRig.Browser tunnel = rig.browser()) {
                        tunnel.writeRaw("CONNECT 127.0.0.1:" + originPort + " HTTP/1.1\r\nHost: 127.0.0.1:" + originPort + "\r\n\r\n");
                        Expect.equal(tunnel.read(false).status(), 502, "the tunnel is refused");
                    }
                    Thread.sleep(300);
                    Expect.equal(connections.get(), 0, "the origin was never connected to");
                    rig.ctx.settings().setBool(SuiteContext.DROP_OUT_OF_SCOPE, false);
                    try (ProxyRig.Browser tunnel = rig.browser()) {
                        tunnel.writeRaw("CONNECT 127.0.0.1:" + originPort + " HTTP/1.1\r\nHost: 127.0.0.1:" + originPort + "\r\n\r\n");
                        Expect.equal(tunnel.read(false).status(), 200, "with the option off the tunnel opens as before");
                    }
                } finally {
                    rig_cleanup();
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void rig_cleanup() { HttpClient.setGate(null); }
}
