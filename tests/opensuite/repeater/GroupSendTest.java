package opensuite.repeater;

import opensuite.core.Bytes;
import opensuite.core.HttpClient;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.race.BatchSender;
import opensuite.race.Outcome;
import opensuite.race.Round;
import opensuite.race.Sender;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** A grouped tab's Send arrow and the group sends it chooses. */
public final class GroupSendTest {

    private interface OnEdt { void run() throws Exception; }

    private static void onEdt(OnEdt action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { action.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static JTabbedPane tabsOf(RepeaterTool tool) {
        try {
            Field f = RepeaterTool.class.getDeclaredField("tabs");
            f.setAccessible(true);
            return (JTabbedPane) f.get(tool);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static JPopupMenu groupMenuOf(RepeaterTool tool, RepeaterTool.TabGroup g) {
        try {
            Method m = RepeaterTool.class.getDeclaredMethod("groupMenu", RepeaterTool.TabGroup.class);
            m.setAccessible(true);
            return (JPopupMenu) m.invoke(tool, g);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static JPopupMenu tabMenuOf(RepeaterTool tool, Component tab) {
        try {
            Method m = RepeaterTool.class.getDeclaredMethod("tabMenu", Component.class);
            m.setAccessible(true);
            return (JPopupMenu) m.invoke(tool, tab);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static RepeaterTool makeTool() {
        RepeaterTool tool = new RepeaterTool();
        tool.init(new SuiteContext());
        tool.tabs();
        return tool;
    }

    private static HttpClient.Result answer(String body) {
        HttpClient.Result r = new HttpClient.Result();
        r.response = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
        return r;
    }

    /** A sender that does what the client does with the hooks, without a network. */
    private static Sender fake(String body) {
        return (svc, req, opt) -> {
            try {
                if (opt.gate != null) opt.gate.await();
                if (opt.writer != null) opt.writer.write(new java.io.ByteArrayOutputStream(), req.raw());
            } catch (Exception e) { throw new RuntimeException(e); }
            return answer(body);
        };
    }

    /** A tool with {@code n} tabs that have a target, in one group. */
    private static Object[] setup(int n) {
        RepeaterTool tool = new RepeaterTool();
        SuiteContext ctx = new SuiteContext();
        RepeaterTool.RepeaterTab[] tabs = new RepeaterTool.RepeaterTab[n];
        RepeaterTool.TabGroup[] g = new RepeaterTool.TabGroup[1];
        onEdt(() -> {
            tool.init(ctx);
            tool.tabs();
            for (int i = 0; i < n; i++) {
                ctx.sendTo("repeater", new HttpService("host" + i + ".test", 80, false),
                        new HttpMessage(Bytes.bytes("GET /" + i + " HTTP/1.1\r\nHost: h\r\n\r\n")), null, null);
            }
        });
        onEdt(() -> { });   // the tabs are opened from queued events
        onEdt(() -> {
            JTabbedPane strip = tabsOf(tool);
            int k = 0;
            java.util.List<Component> members = new java.util.ArrayList<>();
            for (int i = 0; i < strip.getTabCount(); i++) {
                if (strip.getComponentAt(i) instanceof RepeaterTool.RepeaterTab t && !t.unused() && k < n) { tabs[k++] = t; members.add(t); }
            }
            g[0] = tool.createGroup("Coupon", new Color(0x26, 0x64, 0x9D), members);
        });
        return new Object[]{tool, ctx, tabs, g[0]};
    }

    private static void waitFor(java.util.function.BooleanSupplier done) {
        long until = System.nanoTime() + 8_000_000_000L;
        while (System.nanoTime() < until) {
            boolean[] ok = new boolean[1];
            onEdt(() -> ok[0] = done.getAsBoolean());
            if (ok[0]) return;
            try { Thread.sleep(25); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    private static Object field(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static List<String> texts(JPopupMenu m) {
        List<String> out = new java.util.ArrayList<>();
        for (Component c : m.getComponents()) out.add(c instanceof JMenuItem mi ? mi.getText() : "---");
        return out;
    }

    public void run() {
        Harness.suite("repeater group send");

        Harness.test("a grouped tab's Send has the arrow; a tab that leaves its group loses it", () -> {
            Object[] set = setup(2);
            RepeaterTool tool = (RepeaterTool) set[0];
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) set[2];
            boolean[] seen = new boolean[3];
            onEdt(() -> {
                seen[0] = ((javax.swing.JButton) field(tabs[0], "sendArrow")).isVisible();
                Method leave = RepeaterTool.class.getDeclaredMethod("leaveGroup", Component.class);
                leave.setAccessible(true);
                leave.invoke(tool, tabs[0]);
                seen[1] = ((javax.swing.JButton) field(tabs[0], "sendArrow")).isVisible();
                seen[2] = ((javax.swing.JButton) field(tabs[1], "sendArrow")).isVisible();
            });
            Expect.isTrue(seen[0], "shown in a group");
            Expect.isFalse(seen[1], "hidden once out of it");
            Expect.isTrue(seen[2], "still shown on the tab left in the group");
        });

        Harness.test("the arrow's menu lists the group send rows, Send (current tab) ticked until another is chosen", () -> {
            Object[] set = setup(2);
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) set[2];
            RepeaterTool.TabGroup g = (RepeaterTool.TabGroup) set[3];
            List<?>[] rows = new List<?>[1];
            boolean[] ticked = new boolean[2];
            onEdt(() -> {
                JPopupMenu m = tabs[0].sendMenu();
                rows[0] = texts(m);
                ticked[0] = ((JMenuItem) m.getComponent(2)).isSelected();
                ((JMenuItem) m.getComponent(5)).doClick();
                ticked[1] = ((JMenuItem) tabs[0].sendMenu().getComponent(5)).isSelected();
            });
            Expect.equal(rows[0], List.of("Group send options", "---", "Send (current tab)",
                    "Send group in sequence (single connection)", "Send group in sequence (separate connections)",
                    "Send group in parallel (last-byte sync)"), "the rows in order, the parallel one named for HTTP/1");
            Expect.isTrue(ticked[0], "Send (current tab) is ticked at first");
            Expect.equal(g.mode, RepeaterTool.SendMode.PARALLEL, "choosing a row sets the group's send");
            Expect.isTrue(ticked[1], "and that row is ticked next time");
            Expect.equal(RepeaterTool.parallelTitle(opensuite.core.HttpMode.HTTP_2), "Send group in parallel (single-packet attack)", "named for HTTP/2 as a single-packet attack");
            Expect.equal(RepeaterTool.parallelTitle(opensuite.core.HttpMode.HTTP_2_IGNORE_ALPN), "Send group in parallel (single-packet attack)", "the ALPN override still speaks HTTP/2");
            Expect.equal(RepeaterTool.parallelTitle(opensuite.core.HttpMode.AUTO), "Send group in parallel (start together)", "auto cannot promise one packet before it knows the protocol");
        });

        Harness.test("a parallel send puts each answer in its own tab", () -> {
            Object[] set = setup(3);
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) set[2];
            GroupSend send = new GroupSend(fake("ok"));
            onEdt(() -> send.send(List.of(tabs)));
            waitFor(() -> !send.busy());
            for (RepeaterTool.RepeaterTab t : tabs) {
                String[] status = new String[1];
                onEdt(() -> status[0] = t.statusText());
                Expect.isTrue(status[0].startsWith("Done"), "answered in its tab: " + status[0]);
            }
        });

        Harness.test("a group send offers the whole group to the batch sender before the per-request one", () -> {
            Object[] set = setup(2);
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) set[2];
            AtomicInteger took = new AtomicInteger();
            BatchSender batch = (number, requests, answerMillis) -> {
                took.set(requests.size());
                List<Outcome> out = new ArrayList<>();
                for (int i = 0; i < requests.size(); i++) {
                    out.add(new Outcome(number, i, requests.get(i).label(), null, "batch", 0, 0));
                }
                return new Round(number, out, false, 0);
            };
            GroupSend send = new GroupSend(fake("ok"), batch);
            onEdt(() -> send.send(List.of(tabs)));
            waitFor(() -> !send.busy());
            Expect.equal(took.get(), 2, "the batch was offered both tabs");
        });

        Harness.test("cancel ends a held parallel send and the tabs stop waiting", () -> {
            Object[] set = setup(2);
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) set[2];
            Sender stuck = (svc, req, opt) -> {
                try { Thread.sleep(30_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                HttpClient.Result r = new HttpClient.Result();
                r.error = "cancelled";
                return r;
            };
            GroupSend send = new GroupSend(stuck);
            onEdt(() -> send.send(List.of(tabs)));
            onEdt(send::cancel);
            waitFor(() -> !send.busy());
            boolean[] busy = new boolean[1];
            onEdt(() -> busy[0] = send.busy());
            Expect.isFalse(busy[0], "the send ended");
            for (RepeaterTool.RepeaterTab t : tabs) {
                String[] status = new String[1];
                onEdt(() -> status[0] = t.statusText());
                Expect.isFalse("Waiting".equals(status[0]), "no tab is left waiting: " + status[0]);
            }
        });

        Harness.test("the menus have no rows beyond the expected ones", () -> {
            Object[] set = setup(2);
            RepeaterTool tool = (RepeaterTool) set[0];
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) set[2];
            List<?>[] rows = new List<?>[2];
            onEdt(() -> {
                rows[0] = texts(tabMenuOf(tool, tabs[0]));
                rows[1] = texts(groupMenuOf(tool, (RepeaterTool.TabGroup) set[3]));
            });
            for (String gone : List.of("Duplicate tab N times...", "Send all tabs together...", "Send group together..."))
                Expect.isFalse(rows[0].contains(gone) || rows[1].contains(gone), "no " + gone);
        });

        Harness.test("a grouped tab, its joined Send and the arrow's menu paint", () -> {
            Object[] set = setup(2);
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) set[2];
            onEdt(() -> {
                RepeaterTool.RepeaterTab t = tabs[0];
                t.setSize(1200, 700);
                t.doLayout();
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(1200, 700, java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g2 = img.createGraphics();
                t.printAll(g2);
                JPopupMenu m = t.sendMenu();
                m.setSize(m.getPreferredSize());
                m.doLayout();
                m.printAll(g2);
                g2.dispose();
            });
        });
    }
}
