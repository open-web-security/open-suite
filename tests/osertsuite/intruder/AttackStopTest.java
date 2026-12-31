package osertsuite.intruder;

import osertsuite.core.HttpMode;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;

/**
 * Stop ends an attack whose request is in flight to a server that never
 * answers. Interrupting the pool threads cannot unblock a socket read, so
 * the send itself is cancelled (the socket it is using is closed), as
 * Repeater's Cancel does, and the cancelled request is not recorded.
 */
public final class AttackStopTest {

    private static Object field(Object o, String name) {
        try {
            java.lang.reflect.Field f = ResultsWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("intruder stop");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("stop ends the attack and records nothing for the request it cancelled", () -> {
            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                Thread silent = new Thread(() -> {
                    try (Socket s = server.accept()) {
                        s.getInputStream().read(new byte[4096]);
                        Thread.sleep(60_000);
                    } catch (Exception ignored) { }
                }, "silent-server");
                silent.setDaemon(true);
                silent.start();

                HttpService svc = HttpService.of("127.0.0.1", server.getLocalPort(), false);
                SuiteContext ctx = new SuiteContext();
                ResultsWindow w = new ResultsWindow(ctx, 1, ResponseGrep.none(), svc);
                try {
                    String marked = "GET /?q=§x§ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n";
                    AttackEngine e = new AttackEngine(ctx, svc, marked, AttackType.SNIPER, 1,
                            List.of(List.of("payload")), ResponseGrep.none(), 1, false, 0, HttpMode.HTTP_1, w);
                    e.start();
                    Thread.sleep(700);   // the request is out and the server is holding it
                    e.stop();

                    JLabel status = (JLabel) field(w, "status");
                    long end = System.currentTimeMillis() + 5000;
                    while (!status.getText().startsWith("Finished") && System.currentTimeMillis() < end) Thread.sleep(50);
                    Expect.isTrue(status.getText().startsWith("Finished"),
                            "the attack finishes promptly after stop (status: " + status.getText() + ")");
                    Expect.equal(((List<?>) field(w, "rows")).size(), 0,
                            "the cancelled request is not recorded as a result");
                } finally {
                    w.dispose();
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
