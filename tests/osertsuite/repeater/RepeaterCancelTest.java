package osertsuite.repeater;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JButton;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.Socket;

/** Cancel on a Repeater tab whose server takes the request and never answers. */
public final class RepeaterCancelTest {

    private interface OnEdt { void run() throws Exception; }

    private static void onEdt(OnEdt action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { action.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static Object field(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("repeater cancel");

        Harness.test("Cancel ends a send to a server that never answers", () -> {
            try (ServerSocket server = new ServerSocket(0)) {
                // Takes the connection and the request, and says nothing.
                Thread accept = new Thread(() -> {
                    try { Socket s = server.accept(); s.getInputStream().read(new byte[4096]); Thread.sleep(60_000); }
                    catch (Exception ignored) { }
                }, "silent-server");
                accept.setDaemon(true);
                accept.start();

                RepeaterTool tool = new RepeaterTool();
                SuiteContext ctx = new SuiteContext();
                RepeaterTool.RepeaterTab[] tab = new RepeaterTool.RepeaterTab[1];
                onEdt(() -> {
                    tool.init(ctx);
                    tool.tabs();
                    ctx.sendTo("repeater", new HttpService("127.0.0.1", server.getLocalPort(), false),
                            new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")), null, null);
                });
                onEdt(() -> { });   // the tab is opened from a queued event
                onEdt(() -> {
                    JTabbedPane strip = (JTabbedPane) field(tool, "tabs");
                    for (int i = 0; i < strip.getTabCount(); i++) {
                        if (strip.getComponentAt(i) instanceof RepeaterTool.RepeaterTab t && !t.unused()) tab[0] = t;
                    }
                });
                Expect.isTrue(tab[0] != null, "the tab opened");
                onEdt(() -> tab[0].sendNow(null, false));
                Thread.sleep(500);   // the request is out and the server is holding it
                onEdt(() -> ((JButton) field(tab[0], "cancel")).doClick());

                long until = System.currentTimeMillis() + 5_000;
                boolean[] goEnabled = new boolean[1];
                String[] status = new String[1];
                while (System.currentTimeMillis() < until) {
                    onEdt(() -> {
                        goEnabled[0] = ((JButton) field(tab[0], "go")).isEnabled();
                        status[0] = tab[0].statusText();
                    });
                    if (goEnabled[0]) break;
                    Thread.sleep(50);
                }
                Thread w = (Thread) field(tab[0], "worker");
                Expect.isTrue(goEnabled[0], "Send is usable again within 5 s of Cancel (status: " + status[0] + ")");
                if (w != null) w.join(2_000);   // the closed socket ends it a moment after the tab is restored
                Expect.isFalse(w != null && w.isAlive(), "the send thread has ended after Cancel");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
