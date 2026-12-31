package osertsuite.dashboard;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.Scope;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.SwingUtilities;

/** The live audit's figures: the Proxy's traffic it is handed, with or without a scope, and no other tool's. */
public final class LiveAuditCountTest {

    private static LogEntry entry(String tool, String host, String path) {
        return new LogEntry(tool, new HttpService(host, 80, false),
                new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n").getBytes()));
    }

    private static ScanTask liveAudit(SuiteContext ctx) {
        for (ScanTask t : ctx.tasks()) if (t.title().startsWith("Live audit from Proxy")) return t;
        return null;
    }

    public void run() {
        Harness.suite("live audit figures");

        Harness.test("a finding's source is named as the task that found it", () -> {
            Expect.equal(DashboardTool.taskName("Scan 3"), "Task 3", "a scan");
            Expect.equal(DashboardTool.taskName("Manual"), "Manual", "others as they are");
            Expect.equal(DashboardTool.taskName("Scan checks"), "Scan checks", "not a task's number");
        });

        Harness.test("an event line is an error by its own words, not by an address it quotes", () -> {
            Expect.equal(DashboardTool.eventType("Passive checks on \"http://shop.test/error\""), "Info", "a page called /error");
            Expect.equal(DashboardTool.eventType("Login failed for \"http://shop.test/login\""), "Error", "a failure");
            Expect.equal(DashboardTool.eventType("Could not reach the engine"), "Error", "no quotes");
        });
        if (java.awt.GraphicsEnvironment.isHeadless()) return;   // the Dashboard is a window's

        Harness.test("with no scope set, every Proxy request counts and each new address is a location; other tools' do not", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    DashboardTool d = new DashboardTool();
                    d.init(ctx);
                    ScanTask live = liveAudit(ctx);
                    Expect.isTrue(live != null, "the live audit task");
                    Expect.isTrue(ctx.scope().isEmpty(), "no scope");
                    d.countLiveRequest(entry("proxy", "shop.test", "/a"));
                    d.countLiveRequest(entry("proxy", "shop.test", "/a"));
                    d.countLiveRequest(entry("proxy", "shop.test", "/b"));
                    d.countLiveRequest(entry("repeater", "shop.test", "/c"));
                    d.countLiveRequest(entry("intruder", "shop.test", "/d"));
                    Expect.equal(live.requests(), 3, "three Proxy requests");
                    Expect.equal(live.discoveredLocations(), 2, "at two addresses");
                    long lines = live.logLines().stream().filter(l -> l.startsWith("Passive checks on \"http://shop.test/")).count();
                    Expect.equal((int) lines, 2, "a line in its log for each address, once: " + live.logLines());
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("the live audit's Audit items list each address it checked, Done, with the request behind it", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> { try {
                    SuiteContext ctx = new SuiteContext();
                    DashboardTool d = new DashboardTool();
                    d.init(ctx);
                    ScanTask live = liveAudit(ctx);
                    d.countLiveRequest(entry("proxy", "shop.test", "/a?x=1"));
                    d.countLiveRequest(entry("proxy", "shop.test", "/b"));
                    d.countLiveRequest(entry("proxy", "shop.test", "/a?x=1"));
                    d.countLiveRequest(entry("repeater", "shop.test", "/c"));
                    java.lang.reflect.Method flush = DashboardTool.class.getDeclaredMethod("flushScanLog");
                    flush.setAccessible(true);
                    flush.invoke(d);
                    java.lang.reflect.Method select = DashboardTool.class.getDeclaredMethod("selectTask", ScanTask.class);
                    select.setAccessible(true);
                    select.invoke(d, live);
                    java.lang.reflect.Method right = DashboardTool.class.getDeclaredMethod("refreshRight");
                    right.setAccessible(true);
                    right.invoke(d);
                    java.lang.reflect.Field mf = DashboardTool.class.getDeclaredField("auditItemsModel");
                    mf.setAccessible(true);
                    javax.swing.table.TableModel m = (javax.swing.table.TableModel) mf.get(d);
                    Expect.equal(m.getRowCount(), 2, "two addresses, the repeat and Repeater's not listed again");
                    Expect.equal(String.valueOf(m.getValueAt(0, 2)), "http://shop.test/a", "the first address, without its query");
                    Expect.equal(String.valueOf(m.getValueAt(0, 3)), "Done", "its status");
                    Expect.equal(String.valueOf(m.getValueAt(1, 2)), "http://shop.test/b", "the second, in order");
                    Expect.equal(String.valueOf(m.getValueAt(0, 6)), "", "no requests of its own: passive checks send none");
                    for (ScanTask t : ctx.tasks()) if (t != live && t.title().startsWith("Live passive crawl")) {
                        select.invoke(d, t);
                        right.invoke(d);
                        Expect.equal(m.getRowCount(), 0, "another task does not show them");
                    }
                } catch (ReflectiveOperationException e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); } });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("a scan whose audit reported its items shows their counts, not a percentage", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> { try {
                    SuiteContext ctx = new SuiteContext();
                    DashboardTool d = new DashboardTool();
                    d.init(ctx);
                    ScanTask scan = new ScanTask(ScanTask.Type.AUDIT, "Crawl and audit of shop.test", "Crawl and audit - Lightweight");
                    ctx.addTask(scan);
                    scan.rules().started("Cross Site Scripting (Reflected)", "http://shop.test/a");
                    scan.rules().started("Cross Site Scripting (Reflected)", "http://shop.test/b");
                    java.lang.reflect.Method select = DashboardTool.class.getDeclaredMethod("selectTask", ScanTask.class);
                    select.setAccessible(true);
                    select.invoke(d, scan);
                    java.lang.reflect.Method right = DashboardTool.class.getDeclaredMethod("refreshRight");
                    right.setAccessible(true);
                    right.invoke(d);
                    java.lang.reflect.Field cap = DashboardTool.class.getDeclaredField("capTotalItems");
                    cap.setAccessible(true);
                    java.lang.reflect.Field total = DashboardTool.class.getDeclaredField("progTotalItems");
                    total.setAccessible(true);
                    Expect.equal(((javax.swing.JLabel) cap.get(d)).getText(), "Total audit items:", "the counts' caption");
                    Expect.equal(((javax.swing.JLabel) total.get(d)).getText(), "2", "two addresses");
                    java.lang.reflect.Field er = DashboardTool.class.getDeclaredField("errorsRow");
                    er.setAccessible(true);
                    java.lang.reflect.Field ev = DashboardTool.class.getDeclaredField("progErrors");
                    ev.setAccessible(true);
                    Expect.isTrue(((java.awt.Component) er.get(d)).isVisible(), "Network errors shown for a scan");
                    Expect.equal(((javax.swing.JLabel) ev.get(d)).getText(), "0", "none yet");
                    java.lang.reflect.Field pp = DashboardTool.class.getDeclaredField("playPauseBtn");
                    pp.setAccessible(true);
                    Expect.isTrue(((java.awt.Component) pp.get(d)).isVisible(), "a running scan can be paused from its header");
                    scan.setState(ScanTask.State.FINISHED);
                    right.invoke(d);
                    Expect.isFalse(((java.awt.Component) pp.get(d)).isVisible(), "a finished one offers no play or pause");
                } catch (ReflectiveOperationException e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); } });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("with a scope set, only what is in it counts", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    ctx.scope().include().add(Scope.Rule.prefix("http://shop.test/", false));
                    DashboardTool d = new DashboardTool();
                    d.init(ctx);
                    ScanTask live = liveAudit(ctx);
                    d.countLiveRequest(entry("proxy", "shop.test", "/in"));
                    d.countLiveRequest(entry("proxy", "other.test", "/out"));
                    Expect.equal(live.requests(), 1, "the one in scope");
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
