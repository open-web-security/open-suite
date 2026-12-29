package opensuite.logger;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.LogEntry;
import opensuite.core.ProjectOptions;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

/**
 * The Logger keeps up with a scan: thousands of requests come in, and as many old audit requests leave the record, and the
 * table takes them in a few batches rather than one row at a time, with every row right and the chosen row kept.
 */
public final class LoggerBatchTest {

    private static LogEntry probe(int n) {
        HttpService svc = new HttpService("shop.test", 80, false);
        LogEntry e = new LogEntry(ProjectOptions.AUDIT_TOOL, svc,
                new HttpMessage(Bytes.bytes("GET /p" + n + " HTTP/1.1\r\nHost: shop.test\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")));
        return e;
    }

    private static JTable table(Component c) {
        if (c instanceof JTable t) return t;
        if (c instanceof Container k) for (Component x : k.getComponents()) { JTable t = table(x); if (t != null) return t; }
        return null;
    }

    private static void settle() throws Exception {
        for (int i = 0; i < 6; i++) { SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(150); }
    }

    public void run() {
        Harness.suite("the Logger under a scan's traffic");

        Harness.test("thousands of requests in and old ones out reach the table in batches, rows right and the chosen row kept", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                LoggerTool logger = new LoggerTool();
                JTable[] t = {null};
                SwingUtilities.invokeAndWait(() -> {
                    logger.init(ctx);
                    t[0] = table((Component) logger.tabs()[0].component());
                });
                int[] events = {0};
                SwingUtilities.invokeAndWait(() -> t[0].getModel().addTableModelListener(ev -> events[0]++));
                List<LogEntry> sent = new ArrayList<>();
                for (int i = 0; i < 3000; i++) { LogEntry e = probe(i); sent.add(e); ctx.store().add(e); }
                settle();
                int[] rows = {0};
                SwingUtilities.invokeAndWait(() -> rows[0] = t[0].getModel().getRowCount());
                Expect.equal(rows[0], 3000, "every request is listed");
                Expect.isTrue(events[0] < 100, "in a few batches, not a table event a row: " + events[0]);
                // Choose a late row, then let the cap drop the oldest audit requests.
                LogEntry pick = sent.get(2900);
                SwingUtilities.invokeAndWait(() -> {
                    javax.swing.table.TableModel m = t[0].getModel();
                    for (int r = 0; r < m.getRowCount(); r++) {
                        int v = t[0].convertRowIndexToView(r);
                        if (String.valueOf(m.getValueAt(r, 5)).equals("/p2900")) t[0].setRowSelectionInterval(v, v);
                    }
                });
                long each = ctx.store().auditBytes() / 3000;
                ctx.store().setAuditCapBytes(each * 1000);
                for (int i = 3000; i < 3010; i++) { LogEntry e = probe(i); sent.add(e); ctx.store().add(e); }
                settle();
                List<LogEntry> kept = ctx.store().all();
                String[] check = {null, null};
                SwingUtilities.invokeAndWait(() -> {
                    javax.swing.table.TableModel m = t[0].getModel();
                    rows[0] = m.getRowCount();
                    check[0] = String.valueOf(m.getValueAt(0, 5));
                    int v = t[0].getSelectedRow();
                    check[1] = v < 0 ? null : String.valueOf(m.getValueAt(t[0].convertRowIndexToModel(v), 5));
                });
                Expect.equal(rows[0], kept.size(), "the table lists what the record holds");
                Expect.equal(check[0], kept.get(0).request().path(), "its first row is the record's oldest");
                Expect.equal(check[1], "/p2900", "the chosen row stays chosen: " + pick.request().path());
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
