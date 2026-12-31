package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** The suite's HTTP sockets send what is written at once, unless that is switched off. */
public final class SocketTuningTest {

    private static final String PROPERTY = "osertsuite.net.tcpNoDelay";

    public void run() {
        Harness.suite("socket tuning");

        Harness.test("tune sets TCP_NODELAY, and leaves a socket alone when the property says false", () -> {
            String before = System.getProperty(PROPERTY);
            try (Socket on = new Socket(); Socket off = new Socket()) {
                System.clearProperty(PROPERTY);
                HttpClient.tune(on);
                Expect.isTrue(on.getTcpNoDelay(), "on by default");
                System.setProperty(PROPERTY, "false");
                HttpClient.tune(off);
                Expect.isFalse(off.getTcpNoDelay(), "left as it was with the switch off");
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
            finally { if (before == null) System.clearProperty(PROPERTY); else System.setProperty(PROPERTY, before); }
        });

        Harness.test("a connection the client opens to a server is tuned", () -> {
            String before = System.getProperty(PROPERTY);
            System.clearProperty(PROPERTY);
            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                try (Socket s = HttpClient.openSocket(new HttpService("127.0.0.1", server.getLocalPort(), false), 3000, 3000)) {
                    Expect.isTrue(s.getTcpNoDelay(), "TCP_NODELAY on the outgoing connection");
                }
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { if (before == null) System.clearProperty(PROPERTY); else System.setProperty(PROPERTY, before); }
        });
    }
}
