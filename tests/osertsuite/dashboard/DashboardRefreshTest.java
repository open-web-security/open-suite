package osertsuite.dashboard;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * The Dashboard refreshes several times a second while scans run. A refresh
 * makes again only the task cards whose task changed, and keeps a scan's site
 * tree up with the log rows added since, and what it shows is the same as if
 * everything had been made afresh.
 */
public final class DashboardRefreshTest {

    private static Object get(Object o, String name) throws ReflectiveOperationException {
        Field f = DashboardTool.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    private static void set(Object o, String name, Object v) throws ReflectiveOperationException {
        Field f = DashboardTool.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws ReflectiveOperationException {
        Method m = DashboardTool.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    /** Every word, tip and control on a list of cards, in order. */
    private static void texts(Component c, List<String> out) {
        out.add(c.getClass().getSimpleName());
        if (c instanceof JLabel l) out.add(l.getText() + "|" + l.getToolTipText());
        if (c instanceof JTextComponent t) out.add(t.getText());
        if (c instanceof Container k) for (Component x : k.getComponents()) texts(x, out);
    }

    private static List<String> shown(DashboardTool d) throws ReflectiveOperationException {
        List<String> out = new ArrayList<>();
        texts((Container) get(d, "taskList"), out);
        return out;
    }

    private static void onEdt(ThrowingRunnable r) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { r.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause() instanceof RuntimeException x ? x : new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    private interface ThrowingRunnable { void run() throws Exception; }

    public void run() {
        Harness.suite("the Dashboard's refresh");

        Harness.test("a refresh makes again only the cards whose task changed, and they read as if all were made afresh", () -> onEdt(() -> {
            SuiteContext ctx = new SuiteContext();
            DashboardTool d = new DashboardTool();
            d.init(ctx);
            List<ScanTask> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                ScanTask t = new ScanTask(i % 2 == 0 ? ScanTask.Type.AUDIT : ScanTask.Type.LIVE_ACTIVE, "Crawl and audit of site" + i + ".example", "Crawl and audit - Balanced");
                t.setState(ScanTask.State.RUNNING);
                t.sites().add("http://site" + i + ".example", "/");
                ctx.addTask(t);
                tasks.add(t);
            }
            Class<?>[] none = {};
            call(d, "rebuildTasks", none);
            int made = d.cardsMade;
            call(d, "rebuildTasks", none);
            Expect.equal(d.cardsMade, made, "nothing changed: no card made again");

            Random r = new Random(7);
            for (int round = 0; round < 60; round++) {
                ScanTask t = tasks.get(r.nextInt(tasks.size()));
                switch (r.nextInt(8)) {
                    case 0 -> t.addRequests(1 + r.nextInt(50));
                    case 1 -> t.setDiscoveredLocations(r.nextInt(500));
                    case 2 -> t.setCounts(r.nextInt(3), r.nextInt(3), r.nextInt(5), r.nextInt(9));
                    case 3 -> t.setNote(r.nextBoolean() ? "" : "Paused: the site stopped answering " + round);
                    case 4 -> t.setWaiting(r.nextBoolean() ? "" : "Waiting for the engine " + round);
                    case 5 -> t.setState(ScanTask.State.values()[r.nextInt(ScanTask.State.values().length)]);
                    case 6 -> t.setCaution(r.nextBoolean() ? "" : "out-of-band checks not in use", "the server did not answer");
                    default -> { }   // a refresh with nothing new
                }
                int before = d.cardsMade;
                call(d, "rebuildTasks", none);
                Expect.isTrue(d.cardsMade - before <= 1, "one task changed, at most one card made: " + (d.cardsMade - before));
                List<String> kept = shown(d);
                @SuppressWarnings("unchecked") List<ScanTask> listed = (List<ScanTask>) get(d, "shownTasks");
                listed.clear();   // the next refresh makes every card afresh
                call(d, "rebuildTasks", none);
                Expect.equal(kept, shown(d), "round " + round + ": the kept cards read as cards made afresh");
            }
        }));

        Harness.test("a scan's site tree kept up with new rows is the same as one read afresh", () -> onEdt(() -> {
            SuiteContext ctx = new SuiteContext();
            DashboardTool d = new DashboardTool();
            d.init(ctx);
            ScanTask t = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "Crawl and audit of two sites", "Crawl and audit - Balanced");
            t.sites().add("http://a.example", "/");
            t.sites().add("http://b.example", "/");
            Object model = get(d, "scanLogModel");
            Method addAll = model.getClass().getDeclaredMethod("addAll", List.class);
            addAll.setAccessible(true);
            Class<?>[] one = {ScanTask.class};
            Random r = new Random(11);
            for (int round = 0; round < 40; round++) {
                List<LogEntry> batch = new ArrayList<>();
                for (int i = 0, n = r.nextInt(30); i < n; i++) {
                    String host = r.nextInt(3) == 0 ? "c.example" : r.nextBoolean() ? "a.example" : "b.example";
                    String tool = r.nextInt(4) == 0 ? "audit" : "crawl";
                    HttpMessage req = new HttpMessage(Bytes.bytes("GET /p" + r.nextInt(120) + "/x?q=" + i + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n"));
                    batch.add(new LogEntry(tool, HttpService.parse("http://" + host), req));
                }
                addAll.invoke(model, batch);
                Object kept = call(d, "siteTreeOf", one, t);
                set(d, "treeTask", null);   // read afresh from the log
                Object afresh = call(d, "siteTreeOf", one, t);
                Expect.equal(kept, afresh, "round " + round);
            }
            @SuppressWarnings("unchecked") Map<String, List<String>> tree = (Map<String, List<String>>) call(d, "siteTreeOf", one, t);
            Expect.equal(tree.size(), 2, "both sites, and not the third");
            for (List<String> paths : tree.values()) Expect.isTrue(!paths.isEmpty() && paths.size() <= 200, "paths found: " + paths.size());
        }));
    }
}
