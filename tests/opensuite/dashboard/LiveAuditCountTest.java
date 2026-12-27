package opensuite.dashboard;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.LogEntry;
import opensuite.core.Scope;
import opensuite.core.ScanTask;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
                });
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
