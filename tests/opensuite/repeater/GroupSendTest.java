package opensuite.repeater;

import opensuite.core.Bytes;
import opensuite.core.HttpClient;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.race.RaceRunner;
import opensuite.race.ReleaseStrategy;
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
import java.util.List;

/** Building a group to send together: duplicating a tab N times. */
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
                if (strip.getComponentAt(i) instanceof RepeaterTool.RepeaterTab t && !"1".equals(strip.getTitleAt(i)) && k < n) { tabs[k++] = t; members.add(t); }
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

    private static GroupSend.Job job(RepeaterTool.RepeaterTab[] tabs, int rounds) {
        java.util.List<RepeaterTool.RepeaterTab> list = java.util.List.of(tabs);
        java.util.List<RepeaterTool.RepeaterTab.Prepared> prepared = new java.util.ArrayList<>();
        for (RepeaterTool.RepeaterTab t : tabs) prepared.add(t.prepare(false));
        return new GroupSend.Job(list, prepared, new GroupSendDialog.Choice(ReleaseStrategy.all().get(0), rounds), 0, 0);
    }

    public void run() {
        Harness.suite("repeater group send");

        Harness.test("duplicating a tab that has no group makes a group of it and its copies", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            RepeaterTool.RepeaterTab[] first = new RepeaterTool.RepeaterTab[1];
            List<RepeaterTool.RepeaterTab>[] copies = new List[1];
            onEdt(() -> {
                tool[0] = makeTool();
                first[0] = (RepeaterTool.RepeaterTab) tabsOf(tool[0]).getComponentAt(0);
                copies[0] = tool[0].duplicateTab(first[0], 4);
            });
            Expect.equal(copies[0].size(), 4, "four copies");
            RepeaterTool.TabGroup g = tool[0].groupOfTab(first[0]);
            Expect.notNull(g, "the tab is now in a group");
            Expect.equal(g.members.size(), 5, "the group holds the tab and its four copies");
            for (RepeaterTool.RepeaterTab c : copies[0]) Expect.equal(tool[0].groupOfTab(c), g, "a copy is in the same group");
        });

        Harness.test("a copy of a grouped tab joins its group, and the count is kept to the limit", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            RepeaterTool.RepeaterTab[] first = new RepeaterTool.RepeaterTab[1];
            RepeaterTool.TabGroup[] g = new RepeaterTool.TabGroup[1];
            onEdt(() -> {
                tool[0] = makeTool();
                first[0] = (RepeaterTool.RepeaterTab) tabsOf(tool[0]).getComponentAt(0);
                g[0] = tool[0].createGroup("Coupon", new Color(0x26, 0x64, 0x9D), List.of(first[0]));
                tool[0].duplicateTab(first[0], 2);
                tool[0].duplicateTab(first[0], 1000);
            });
            Expect.equal(g[0].members.size(), 1 + 2 + RepeaterTool.MAX_COPIES, "the group has the tab, two copies and at most the limit more");
            Expect.equal(g[0].name, "Coupon", "no second group was made");
        });

        Harness.test("a group send puts each response in its own tab, logs it, and fills the results", () -> {
            Object[] t = setup(3);
            RepeaterTool tool = (RepeaterTool) t[0];
            SuiteContext ctx = (SuiteContext) t[1];
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) t[2];
            GroupSend[] send = new GroupSend[1];
            int before = ctx.store().size();
            onEdt(() -> { send[0] = new GroupSend(tool, ctx, fake("ok")); send[0].run(job(tabs, 2)); });
            waitFor(() -> "Close".equals(send[0].window().stopButton().getText()));
            Expect.equal(ctx.store().size() - before, 6, "one Logger entry for each request of each round");
            for (RepeaterTool.RepeaterTab tab : tabs) Expect.isTrue(tab.statusText().startsWith("Done"), "tab says " + tab.statusText());
            Expect.equal(send[0].window().totalRows(), 6, "every request of every round is a row");
            Expect.isTrue(send[0].window().summaryLines().get(0).contains("3 x 200"), "identical answers are grouped: " + send[0].window().summaryLines());
            Expect.isTrue(send[0].window().againButton().isEnabled(), "the run can be repeated");
            onEdt(() -> send[0].window().dispose());
        });

        Harness.test("choosing a result row brings its tab to the front; a summary line filters the rows", () -> {
            Object[] t = setup(3);
            RepeaterTool tool = (RepeaterTool) t[0];
            SuiteContext ctx = (SuiteContext) t[1];
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) t[2];
            GroupSend[] send = new GroupSend[1];
            onEdt(() -> { send[0] = new GroupSend(tool, ctx, fake("ok")); send[0].run(job(tabs, 1)); });
            waitFor(() -> "Close".equals(send[0].window().stopButton().getText()));
            onEdt(() -> {
                for (int row = 2; row >= 0; row--) {
                    send[0].window().chooseRow(row);
                    int idx = send[0].window().outcomeAt(row).index();
                    Expect.equal(tabsOf(tool).getSelectedComponent(), tabs[idx], "row " + row + " brings its own tab to the front");
                }
                send[0].window().chooseSummary(0);
                Expect.equal(send[0].window().rowCount(), 3, "the filter shows the group's rows");
                send[0].window().dispose();
            });
        });

        Harness.test("cancel ends a held run, restores the tabs and turns the button into Close", () -> {
            Object[] t = setup(2);
            RepeaterTool tool = (RepeaterTool) t[0];
            SuiteContext ctx = (SuiteContext) t[1];
            RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) t[2];
            GroupSend[] send = new GroupSend[1];
            Sender stuck = (svc, req, opt) -> {
                try {
                    if (req.path().equals("/1")) Thread.sleep(20_000);   // never reaches the meeting
                    if (opt.writer != null) opt.writer.write(new java.io.ByteArrayOutputStream(), req.raw());
                } catch (Exception e) { throw new RuntimeException(e); }
                return answer("ok");
            };
            onEdt(() -> { send[0] = new GroupSend(tool, ctx, stuck); send[0].run(job(tabs, 3)); });
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            onEdt(() -> send[0].window().stopButton().doClick());
            waitFor(() -> "Close".equals(send[0].window().stopButton().getText()));
            Expect.equal(send[0].window().stopButton().getText(), "Close", "the run ended");
            Expect.isFalse(send[0].busy(), "a new send can begin");
            for (RepeaterTool.RepeaterTab tab : tabs) Expect.isFalse("Waiting".equals(tab.statusText()), "no tab is left waiting: " + tab.statusText());
            onEdt(() -> send[0].window().dispose());
        });

        Harness.test("the menus offer Send group together, enabled with two request tabs and explained when not", () -> {
            Object[] two = setup(2);
            Object[] none = setup(1);
            boolean[] results = new boolean[4];
            String[] tips = new String[2];
            onEdt(() -> {
                RepeaterTool toolTwo = (RepeaterTool) two[0];
                JPopupMenu m = groupMenuOf(toolTwo, (RepeaterTool.TabGroup) two[3]);
                JMenuItem first = (JMenuItem) m.getComponent(0);
                results[0] = "Send group together...".equals(first.getText());
                results[1] = first.isEnabled();
                RepeaterTool toolOne = (RepeaterTool) none[0];
                JMenuItem solo = (JMenuItem) groupMenuOf(toolOne, (RepeaterTool.TabGroup) none[3]).getComponent(0);
                results[2] = !solo.isEnabled();
                tips[0] = solo.getToolTipText();
                RepeaterTool.RepeaterTab[] tabs = (RepeaterTool.RepeaterTab[]) two[2];
                for (Component c : tabMenuOf(toolTwo, tabs[0]).getComponents()) {
                    if (c instanceof JMenuItem mi && "Send all tabs together...".equals(mi.getText())) results[3] = true;
                }
            });
            Expect.isTrue(results[0], "the group menu starts with the item");
            Expect.isTrue(results[1], "enabled with two request tabs");
            Expect.isTrue(results[2], "disabled with one");
            Expect.isTrue(tips[0] != null && tips[0].contains("at least two"), "and it says why: " + tips[0]);
            Expect.isTrue(results[3], "the tab menu offers Send all tabs together");
        });

        Harness.test("the dialog states the cap and names the hosts", () -> {
            Expect.isNull(GroupSendDialog.problem(RaceRunner.MAX_REQUESTS), "the cap itself is allowed");
            Expect.equal(GroupSendDialog.problem(120), "Cap is 100 requests a round; this group has 120.", "over the cap is explained");
            Expect.equal(GroupSendDialog.hostLine(List.of("a:1", "a:1")), "a:1", "one host once");
            Expect.equal(GroupSendDialog.hostLine(List.of("a:1", "b:1", "c:1", "d:1")), "a:1, b:1 and 2 more", "many hosts shortened");
        });
    }
}
