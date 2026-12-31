package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.Scope;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A project opens on a thread of its own, and tells the scope listeners from
 * there. The HTTP history refilters itself on a scope change, and did so on
 * that thread: its rows changed under a table the event thread was drawing,
 * which then asked for rows that were no longer there.
 */
public final class HistoryScopeThreadTest {

    private static final HttpService SVC = new HttpService("example.com", 443, true);

    private static LogEntry entry(String path) {
        LogEntry e = new LogEntry("proxy", SVC, new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: example.com\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n<p>")));
        return e;
    }

    public void run() {
        Harness.suite("History and scope changes off the event thread");

        Harness.test("a scope change heard on another thread does not change the history's rows under the event thread", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                ProxyServer server = new ProxyServer(ctx, Files.createTempDirectory("ot-history-scope"));
                ctx.scope().include().add(Scope.Rule.prefix("https://example.com/", false));
                ProxyTool.HistoryPanel[] panel = new ProxyTool.HistoryPanel[1];
                SwingUtilities.invokeAndWait(() -> {
                    panel[0] = new ProxyTool.HistoryPanel(ctx, server);
                    panel[0].filter.inScopeOnly = true;      // "Show only in-scope items"
                    panel[0].applyFilter();
                });
                List<LogEntry> entries = new ArrayList<>();
                for (int i = 0; i < 20; i++) entries.add(entry("/page" + i));
                ctx.store().replaceAll(entries);
                SwingUtilities.invokeAndWait(() -> { });  // the reload the store asked for
                JTable table = find(panel[0], JTable.class);

                boolean[] offEdt = {false};
                table.getModel().addTableModelListener(e -> { if (!SwingUtilities.isEventDispatchThread()) offEdt[0] = true; });
                AtomicReference<Throwable> thrown = new AtomicReference<>();
                int[] rows = {0};
                SwingUtilities.invokeAndWait(() -> {
                    // As a paint does: the row count first, then each row's cells.
                    rows[0] = table.getRowCount();
                    // The project-restore thread lands a project with another scope meanwhile.
                    Thread restore = new Thread(() -> {
                        ctx.scope().include().clear();
                        ctx.scope().include().add(Scope.Rule.prefix("https://other.test/", false));
                        ctx.scopeChanged();
                    }, "project-restore");
                    restore.start();
                    try { restore.join(5000); } catch (InterruptedException e) { throw new RuntimeException(e); }
                    try {
                        for (int r = 0; r < rows[0]; r++)
                            for (int c = 0; c < table.getColumnCount(); c++) table.getValueAt(r, c);
                    } catch (Throwable t) { thrown.set(t); }
                });
                Expect.equal(rows[0], 20, "every in-scope item listed first");
                Expect.equal(thrown.get() == null ? null : thrown.get().toString(), null, "the rows being drawn were still there to draw");
                Expect.isFalse(offEdt[0], "and the history's table events all came on the event thread");
                SwingUtilities.invokeAndWait(() -> { });
                Expect.equal(table.getRowCount(), 0, "the new scope is applied on the event thread straight after");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static <T> T find(java.awt.Container c, Class<T> type) {
        for (java.awt.Component k : c.getComponents()) {
            if (type.isInstance(k)) return type.cast(k);
            if (k instanceof java.awt.Container kc) { T t = find(kc, type); if (t != null) return t; }
        }
        return null;
    }
}
