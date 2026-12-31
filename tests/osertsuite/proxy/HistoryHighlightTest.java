package osertsuite.proxy;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.TableColumn;
import java.awt.Color;
import java.awt.Component;
import java.nio.charset.StandardCharsets;

/** A highlighted item's row in HTTP history shows its colour. */
public final class HistoryHighlightTest {

    private static LogEntry entry(String path) {
        return new LogEntry("proxy", new HttpService("example.com", 80, false),
                new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: example.com\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1)));
    }

    private static Color background(JTable t, int row, int col) {
        Component c = t.prepareRenderer(t.getCellRenderer(row, col), row, col);
        return c.getBackground();
    }

    private interface Check { void run() throws Exception; }

    private static void onEdt(Check c) {
        Throwable[] failed = new Throwable[1];
        try { SwingUtilities.invokeAndWait(() -> { try { c.run(); } catch (Throwable e) { failed[0] = e; } }); }
        catch (Exception e) { throw new RuntimeException(e); }
        if (failed[0] instanceof RuntimeException r) throw r;
        if (failed[0] instanceof Error err) throw err;
        if (failed[0] != null) throw new RuntimeException(failed[0]);
    }

    public void run() {
        Harness.suite("http history highlight");

        Harness.test("a highlighted row is painted in its colour in every column, and a selected one is not", () -> onEdt(() -> {
            HistoryModel model = new HistoryModel("proxy");
            LogEntry plain = entry("/a"), red = entry("/b");
            model.add(plain);
            model.add(red);
            JTable table = new JTable(model);
            Ui.styleTable(table);
            Ui.centerCells(table);
            new HistoryContextMenu(new SuiteContext(), table, model).install();
            red.setHighlight("red");
            Color want = Theme.highlight("red");
            for (int c = 0; c < table.getColumnCount(); c++)
                Expect.equal(background(table, 1, c), want, "column " + table.getColumnName(c) + " of the red row");
            Expect.isFalse(want.equals(background(table, 0, 0)), "the other row is not");
            for (int c = 0; c < table.getColumnCount(); c++) {
                background(table, 1, c);
                Component plainCell = table.prepareRenderer(table.getCellRenderer(0, c), 0, c);
                Expect.isFalse(want.equals(plainCell.getBackground()), "a plain row painted straight after a red one keeps its own colour, column " + c);
                Expect.isFalse(Theme.HIGHLIGHT_TEXT.equals(plainCell.getForeground()), "and its own text colour, column " + c);
            }
            table.setRowSelectionInterval(1, 1);
            Expect.isFalse(want.equals(background(table, 1, 0)), "the selected row shows the selection");
            table.clearSelection();
            TableColumn added = new TableColumn(1);
            table.addColumn(added);
            Expect.equal(background(table, 1, table.getColumnCount() - 1), want, "a column added later is painted too");
            red.setHighlight("");
            Expect.isFalse(want.equals(background(table, 1, 0)), "taking the highlight off clears it");
        }));

        Harness.test("every colour in the Highlight menu has a colour to paint", () -> {
            for (String[] c : Theme.HIGHLIGHTS) {
                if (c[0].isEmpty()) Expect.isNull(Theme.highlight(c[1]), "none paints nothing");
                else Expect.equal(Theme.highlight(c[1]), Color.decode(c[0]), c[1]);
            }
            Expect.equal(Theme.highlight("Red"), Theme.highlight("red"), "any case");
            Expect.isNull(Theme.highlight("plaid"), "an unknown name paints nothing");
        });
    }
}
