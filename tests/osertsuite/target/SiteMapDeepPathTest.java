package osertsuite.target;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JComponent;
import javax.swing.JTree;
import javax.swing.SwingUtilities;

/**
 * A proxied HTML page can link to a URL with a very deep path. The live passive
 * crawl adds that link to the site map, and the tree sync walks the map one
 * folder at a time by recursion, so a deep enough path overflows the EDT stack.
 */
public final class SiteMapDeepPathTest {

    public void run() {
        Harness.suite("Site map deep paths");

        Harness.test("a page linking to a 100,000-folder path does not overflow the tree sync", () -> {
            Throwable[] thrown = {null};
            Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((t, ex) -> { if (thrown[0] == null) thrown[0] = ex; });
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                target.init(ctx);
                JComponent[] map = new JComponent[1];
                SwingUtilities.invokeAndWait(() -> {
                    for (ToolModule.Tab t : target.tabs()) if (t.title().equals("Site map")) map[0] = t.component();
                });
                StringBuilder deep = new StringBuilder();
                for (int i = 0; i < 100_000; i++) deep.append("/a");
                HttpService svc = new HttpService("deep.test", 443, true);
                LogEntry e = new LogEntry("proxy", svc, new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: deep.test\r\n\r\n")));
                e.setResponse(new HttpMessage(Bytes.bytes(
                        "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n<a href=\"" + deep + "\">x</a>")));
                ctx.siteMapChanged(e);
                long until = System.currentTimeMillis() + 5000;
                int[] rows = {0};
                while (System.currentTimeMillis() < until && thrown[0] == null) {
                    Thread.sleep(200);
                    SwingUtilities.invokeAndWait(() -> rows[0] = tree(map[0]).getRowCount());
                    if (rows[0] > 0) break;
                }
                Thread.sleep(300);
                SwingUtilities.invokeAndWait(() -> {});
                Expect.equal(thrown[0] == null ? null : thrown[0].getClass().getName(), null,
                        "the EDT does not throw while syncing the tree");
                Expect.isTrue(rows[0] > 0, "the host shows in the site map");
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                Thread.setDefaultUncaughtExceptionHandler(old);
            }
        });
    }

    private static JTree tree(java.awt.Container c) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof JTree t) return t;
            if (k instanceof java.awt.Container kc) { JTree t = tree(kc); if (t != null) return t; }
        }
        return null;
    }
}
