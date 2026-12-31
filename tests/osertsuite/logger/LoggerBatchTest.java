package osertsuite.logger;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.ProjectOptions;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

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

    private static LogEntry browsed(int n) {
        HttpService svc = new HttpService("shop.test", 80, false);
        LogEntry e = new LogEntry("proxy", svc, new HttpMessage(Bytes.bytes("GET /b" + n + " HTTP/1.1\r\nHost: shop.test\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")));
        return e;
    }

    private static <T> T find(Component c, Class<T> type) {
        if (type.isInstance(c)) return type.cast(c);
        if (c instanceof Container k) for (Component x : k.getComponents()) { T t = find(x, type); if (t != null) return t; }
        return null;
    }

    /** {@code every}: one browsed request after that many audit requests, so the dropped rows lie in runs among them. */
    private static void scan(int every) throws Exception {
        SuiteContext ctx = new SuiteContext();
        LoggerTool logger = new LoggerTool();
        JTable[] t = {null};
        Component[] tab = {null};
        SwingUtilities.invokeAndWait(() -> {
            logger.init(ctx);
            tab[0] = (Component) logger.tabs()[0].component();
            t[0] = table(tab[0]);
        });
        int[] events = {0};
        SwingUtilities.invokeAndWait(() -> t[0].getModel().addTableModelListener(ev -> events[0]++));
        int added = 0;
        for (int i = 0; i < 3000; i++) {
            ctx.store().add(probe(i));
            added++;
            if (i % every == every - 1) { ctx.store().add(browsed(i)); added++; }
        }
        settle();
        int[] rows = {0};
        SwingUtilities.invokeAndWait(() -> rows[0] = t[0].getModel().getRowCount());
        Expect.equal(rows[0], added, "every request is listed");
        Expect.isTrue(events[0] < 100, "in a few batches, not a table event a row: " + events[0]);
        // Choose a late audit row, then let the cap drop the oldest audit requests.
        Object[] first = {null};
        SwingUtilities.invokeAndWait(() -> {
            javax.swing.table.TableModel m = t[0].getModel();
            for (int r = 0; r < m.getRowCount(); r++) {
                if (!String.valueOf(m.getValueAt(r, 5)).equals("/p2900")) continue;
                int v = t[0].convertRowIndexToView(r);
                t[0].setRowSelectionInterval(v, v);
            }
            first[0] = find(tab[0], osertsuite.ui.MessagePair.class).request().message();
        });
        Expect.isTrue(first[0] != null, "the chosen request is shown");
        long each = ctx.store().auditBytes() / 3000;
        ctx.store().setAuditCapBytes(each * 1000);
        for (int i = 3000; i < 3010; i++) ctx.store().add(probe(i));
        settle();
        List<LogEntry> kept = ctx.store().all();
        String[] check = {null, null};
        Object[] now = {null};
        SwingUtilities.invokeAndWait(() -> {
            javax.swing.table.TableModel m = t[0].getModel();
            rows[0] = m.getRowCount();
            List<String> listed = new ArrayList<>();
            for (int r = 0; r < m.getRowCount(); r++) listed.add(String.valueOf(m.getValueAt(r, 5)));
            List<String> held = new ArrayList<>();
            for (LogEntry e : kept) held.add(e.request().path());
            check[0] = listed.equals(held) ? "same" : "listed " + listed.size() + " held " + held.size();
            int v = t[0].getSelectedRow();
            check[1] = v < 0 ? null : String.valueOf(m.getValueAt(t[0].convertRowIndexToModel(v), 5));
            now[0] = find(tab[0], osertsuite.ui.MessagePair.class).request().message();
        });
        Expect.equal(rows[0], kept.size(), "the table lists what the record holds");
        Expect.equal(check[0], "same", "row for row, in order");
        Expect.equal(check[1], "/p2900", "the chosen row stays chosen");
        Expect.isTrue(now[0] == first[0], "and its request is not drawn again");
    }

    public void run() {
        Harness.suite("the Logger under a scan's traffic");

        Harness.test("a scan's requests in and old ones out reach the table in batches, rows right and the chosen row kept", () -> {
            try { scan(100); } catch (Exception e) { throw new RuntimeException(e); }
        });
        Harness.test("the same with the dropped rows scattered among other traffic", () -> {
            try { scan(2); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
