package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/** A SOCKS proxy that asks for a login is given the one set for it, or none: never the computer's own account name. */
public final class SocksLoginTest {

    /** A SOCKS5 server that asks for a user name and password and keeps the user name it is given ("" when none came). */
    private static String userNameSent(Settings s) throws Exception {
        AtomicReference<String> got = new AtomicReference<>("");
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket c = server.accept()) {
                    c.setSoTimeout(5000);
                    InputStream in = c.getInputStream();
                    OutputStream out = c.getOutputStream();
                    in.read();                                   // version 5
                    int n = in.read();
                    in.readNBytes(n);                            // the methods offered
                    out.write(new byte[]{5, 2});                 // user name and password, please
                    out.flush();
                    if (in.read() != 1) return;                  // the client gave up: nothing sent
                    int len = in.read();
                    got.set(new String(in.readNBytes(len), StandardCharsets.US_ASCII));
                    out.write(new byte[]{1, 1});                 // refused either way
                    out.flush();
                } catch (Exception ignored) { }
            }, "socks-stand-in");
            t.setDaemon(true);
            t.start();
            java.net.Authenticator before = java.net.Authenticator.getDefault();
            NetworkConfig.bind(s);
            java.net.Authenticator.setDefault(NetworkConfig.socksAuthenticator());
            try (Socket via = new Socket(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", server.getLocalPort())))) {
                via.connect(InetSocketAddress.createUnresolved("target.example", 80), 5000);
            } catch (Exception expected) {
                // the stand-in never lets a connection through
            } finally {
                java.net.Authenticator.setDefault(before);
                NetworkConfig.bind(null);
            }
            t.join(5000);
        }
        return got.get();
    }

    public void run() {
        Harness.suite("SOCKS login");

        Harness.test("with no SOCKS login set, the proxy is not sent the computer's own account name", () -> {
            try {
                String sent = userNameSent(new Settings());
                Expect.isFalse(!sent.isEmpty() && sent.equals(System.getProperty("user.name")), "the local account name was sent: " + sent);
                Expect.equal(sent, "", "nothing sent");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("with a SOCKS login set, the proxy is given that name", () -> {
            try {
                Settings s = new Settings();
                s.setBool(NetworkConfig.SOCKS_ON, true);
                s.set(NetworkConfig.SOCKS_HOST, "127.0.0.1");
                s.set(NetworkConfig.SOCKS_USER, "tester");
                s.set(NetworkConfig.SOCKS_PASSWORD, "pw");
                try {
                    Expect.equal(userNameSent(s), "tester", "the name set for it");
                } finally {
                    // Settings are shared between tests: nothing set here is left for the next.
                    for (String k : new String[]{NetworkConfig.SOCKS_ON, NetworkConfig.SOCKS_HOST, NetworkConfig.SOCKS_USER, NetworkConfig.SOCKS_PASSWORD}) s.remove(k);
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
