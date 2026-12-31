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
import java.awt.Color;
import java.awt.Component;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One send per tab: pressing Send again while a send is still out must not launch a second send of the
 * same request. The Send button is disabled while a request is out, but the hotkey and a group's Send
 * reach the same path; they queue or refuse rather than racing on the tab.
 */
public final class RepeaterSendGuardTest {

    private interface OnEdt { void run() throws Exception; }

    private static void onEdt(OnEdt action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { action.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /**
     * Answers every request slowly, so a second Send claimed before the first answer lands while the
     * first is still out. It takes one request per connection and counts it.
     */
    private static final class SlowServer implements AutoCloseable {
        private final ServerSocket server;
        private final AtomicInteger requests = new AtomicInteger();
        private volatile boolean open = true;
        private final Thread thread;

        SlowServer() throws java.io.IOException {
            server = new ServerSocket(0);
            thread = new Thread(() -> {
                while (open) {
                    try (Socket s = server.accept()) {
                        s.setSoTimeout(5_000);
                        readRequest(s.getInputStream());
                        requests.incrementAndGet();
                        Thread.sleep(400);   // the answer is late enough for a second Send to overlap
                        OutputStream out = s.getOutputStream();
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"
                                .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                        out.flush();
                    } catch (Exception e) {
                        // A connection the tool opened and gave up on is not a request.
                    }
                }
            }, "slow-server");
            thread.setDaemon(true);
            thread.start();
        }

        int port() { return server.getLocalPort(); }

        int requests() { return requests.get(); }

        private static void readRequest(InputStream in) throws java.io.IOException {
            int ending = 0;
            int b;
            while (ending < 4 && (b = in.read()) >= 0) ending = b == '\r' || b == '\n' ? ending + 1 : 0;
        }

        @Override public void close() {
            open = false;
            try { server.close(); } catch (java.io.IOException ignored) { }
        }
    }

    private static JTabbedPane tabsOf(RepeaterTool tool) {
        try {
            Field f = RepeaterTool.class.getDeclaredField("tabs");
            f.setAccessible(true);
            return (JTabbedPane) f.get(tool);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static Object field(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** A tool with {@code n} request tabs to the server, all in one group. */
    private static Object[] setup(int port, int n) {
        RepeaterTool tool = new RepeaterTool();
        SuiteContext ctx = new SuiteContext();
        RepeaterTool.RepeaterTab[] tabs = new RepeaterTool.RepeaterTab[n];
        RepeaterTool.TabGroup[] g = new RepeaterTool.TabGroup[1];
        onEdt(() -> {
            tool.init(ctx);
            tool.tabs();
            for (int i = 0; i < n; i++) {
                ctx.sendTo("repeater", new HttpService("127.0.0.1", port, false),
                        new HttpMessage(Bytes.bytes("GET /" + i + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")), null, null);
            }
        });
        onEdt(() -> { });   // the tabs are opened from queued events
        onEdt(() -> {
            JTabbedPane strip = tabsOf(tool);
            int k = 0;
            List<Component> members = new ArrayList<>();
            for (int i = 0; i < strip.getTabCount(); i++) {
                if (strip.getComponentAt(i) instanceof RepeaterTool.RepeaterTab t && !t.unused() && k < n) {
                    tabs[k++] = t;
                    members.add(t);
                }
            }
            g[0] = tool.createGroup("Sent twice", new Color(0x26, 0x64, 0x9D), members);
        });
        return new Object[]{tool, ctx, tabs, g[0]};
    }

    /** Wait until the server has stopped receiving requests for a moment, or the limit passes. */
    private static void waitStable(SlowServer server) {
        int last = -1;
        long quietSince = System.nanoTime();
        long until = System.nanoTime() + 15_000_000_000L;
        while (System.nanoTime() < until) {
            int now = server.requests();
            if (now != last) {
                last = now;
                quietSince = System.nanoTime();
            } else if (System.nanoTime() - quietSince > 1_500_000_000L) {
                return;
            }
            try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    public void run() {
        Harness.suite("repeater send guard");

        Harness.test("a second Send while the first is out does not send the tab again", () -> {
            try (SlowServer server = new SlowServer()) {
                Object[] set = setup(server.port(), 1);
                RepeaterTool.RepeaterTab tab = ((RepeaterTool.RepeaterTab[]) set[2])[0];
                Method send = RepeaterTool.RepeaterTab.class.getDeclaredMethod("send");
                send.setAccessible(true);
                // The Send hotkey and the arrow's rows reach send() whether or not the button is usable.
                onEdt(() -> { send.invoke(tab); send.invoke(tab); });
                waitStable(server);
                String status = tab.statusText();
                Expect.equal(server.requests(), 1, "the request went out once, not twice (status: " + status + ")");
                Expect.isTrue(((JButton) field(tab, "go")).isEnabled(), "Send is usable again once the answer is in");
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        Harness.test("pressing Send twice on a group sent in sequence sends each tab once", () -> {
            try (SlowServer server = new SlowServer()) {
                Object[] set = setup(server.port(), 2);
                RepeaterTool tool = (RepeaterTool) set[0];
                RepeaterTool.TabGroup g = (RepeaterTool.TabGroup) set[3];
                onEdt(() -> {
                    g.mode = RepeaterTool.SendMode.SEQUENCE_SEPARATE;
                    tool.sendGroup(g);
                    tool.sendGroup(g);
                });
                waitStable(server);
                Expect.equal(server.requests(), 2, "each of the two tabs went out once, not twice");
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }
}
