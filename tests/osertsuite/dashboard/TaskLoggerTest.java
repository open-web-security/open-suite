package osertsuite.dashboard;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.proxy.HistoryFilter;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A task's Logger tab: its rows have the history's right-click menu, and its view filter and search box narrow what is shown. */
public final class TaskLoggerTest {

    private static LogEntry entry(String host, String method, String path, int status) {
        LogEntry e = new LogEntry("audit", HttpService.of(host, 80, false),
                new HttpMessage((method + " " + path + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1)));
        e.setResponse(new HttpMessage(("HTTP/1.1 " + status + " X\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1)));
        return e;
    }

    private static void walk(Component c, List<Component> out) {
        out.add(c);
        if (c instanceof Container k) for (Component each : k.getComponents()) walk(each, out);
    }

    public void run() {
        Harness.suite("a task's Logger tab");

        Harness.test("a row is shown when it is of the chosen site, passes the view filter and holds the search text", () -> {
            HistoryFilter all = HistoryFilter.everything();
            LogEntry get = entry("shop.test", "GET", "/cart?id=1", 200), post = entry("shop.test", "POST", "/api/pay", 500), other = entry("cdn.test", "GET", "/a.js", 200);
            Expect.isTrue(DashboardTool.taskLogShows(get, all, "", null), "with nothing set, every row");
            Expect.isFalse(DashboardTool.taskLogShows(null, all, "", null), "a row that is gone is not");
            Expect.isTrue(DashboardTool.taskLogShows(post, all, "api/pay", null) && !DashboardTool.taskLogShows(get, all, "api/pay", null), "the search text in the address");
            Expect.isTrue(DashboardTool.taskLogShows(post, all, "post", null) && !DashboardTool.taskLogShows(get, all, "post", null), "or the method, whatever its case");
            Expect.isTrue(DashboardTool.taskLogShows(post, all, "500", null) && !DashboardTool.taskLogShows(get, all, "500", null), "or the status");
            Expect.isTrue(DashboardTool.taskLogShows(get, all, "", "http://shop.test") && !DashboardTool.taskLogShows(other, all, "", "http://shop.test"), "only the chosen site's");
            HistoryFilter noPost = HistoryFilter.everything();
            noPost.setMethodShown("POST", false);
            Expect.isTrue(DashboardTool.taskLogShows(get, noPost, "", null) && !DashboardTool.taskLogShows(post, noPost, "", null), "what the view filter hides is hidden");
            Expect.equal(DashboardTool.taskLogViewText(all, ""), "View filter: Showing all items", "the bar with nothing set");
            Expect.isTrue(DashboardTool.taskLogViewText(all, "pay").contains("\"pay\""), "the bar names the search text");
            Expect.isFalse(DashboardTool.taskLogViewText(noPost, "").contains("Showing all items"), "and says when the filter hides something");
        });

        Harness.test("rows arriving while one is chosen do not redraw the request it shows", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> { try {
                    SuiteContext ctx = new SuiteContext();
                    DashboardTool d = new DashboardTool();
                    d.init(ctx);
                    java.lang.reflect.Field tf = DashboardTool.class.getDeclaredField("allTabs");
                    tf.setAccessible(true);
                    List<Component> all = new ArrayList<>();
                    for (Object o : (List<?>) tf.get(d)) if ("Logger".equals(((Object[]) o)[0])) walk((Component) ((Object[]) o)[1], all);
                    JTable table = null;
                    for (Component c : all) if (c instanceof JTable t && t.getColumnCount() == 9 && "Tool".equals(t.getColumnName(2))) table = t;
                    Expect.isTrue(table != null, "the task's Logger table");
                    java.lang.reflect.Field mf = DashboardTool.class.getDeclaredField("scanLogModel");
                    mf.setAccessible(true);
                    Object model = mf.get(d);
                    java.lang.reflect.Method add = model.getClass().getDeclaredMethod("addAll", List.class);
                    add.setAccessible(true);
                    add.invoke(model, List.of(entry("shop.test", "GET", "/first", 200)));
                    table.setRowSelectionInterval(0, 0);
                    // From here on, every change to the text of any viewer in the tab is counted.
                    int[] changes = { 0 };
                    javax.swing.event.DocumentListener count = new javax.swing.event.DocumentListener() {
                        @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { changes[0]++; }
                        @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { changes[0]++; }
                        @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { }
                    };
                    for (Component c : all) if (c instanceof javax.swing.text.JTextComponent t && !(c instanceof javax.swing.JTextField)) t.getDocument().addDocumentListener(count);
                    Object chosen = table.getValueAt(table.getSelectedRow(), 5);
                    for (int batch = 0; batch < 40; batch++) {
                        List<LogEntry> more = new ArrayList<>();
                        for (int k = 0; k < 25; k++) more.add(entry("shop.test", "GET", "/more/" + batch + "/" + k, 200));
                        add.invoke(model, more);
                    }
                    Expect.equal(table.getValueAt(table.getSelectedRow(), 5), chosen, "the same request is still chosen after a thousand rows came");
                    Expect.equal(changes[0], 0, "and its viewers were not drawn again");
                } catch (ReflectiveOperationException e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); } });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause().getMessage()), e); }
        });

        Harness.test("the tab's table has the rows' right-click menu, and its view filter bar opens the filter", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> { try {
                    SuiteContext ctx = new SuiteContext();
                    DashboardTool d = new DashboardTool();
                    d.init(ctx);
                    List<Component> all = new ArrayList<>();
                    walk((JComponent) d.tabs()[0].component(), all);
                    int tables = 0, bars = 0;
                    for (Component c : all) {
                        if (c instanceof JTable t && t.getColumnCount() == 9 && "Tool".equals(t.getColumnName(2)) && "Length".equals(t.getColumnName(8))) {
                            tables++;
                            Expect.isTrue(t.getClientProperty(osertsuite.ui.Hotkeys.MENU) != null, "a table of a task's traffic has the right-click menu");
                        }
                        if (c instanceof JButton b && b.getText() != null && b.getText().startsWith("View filter:")) {
                            bars++;
                            Expect.isTrue(b.getActionListeners().length > 0, "the view filter bar does something when clicked: " + b.getText());
                        }
                    }
                    // A right click for real: rows in the table, one chosen, and the menu that comes up for it.
                    java.lang.reflect.Field mf = DashboardTool.class.getDeclaredField("scanLogModel");
                    mf.setAccessible(true);
                    Object model = mf.get(d);
                    java.lang.reflect.Method add = model.getClass().getDeclaredMethod("add", LogEntry.class);
                    add.setAccessible(true);
                    add.invoke(model, entry("shop.test", "GET", "/cart?id=1", 200));
                    for (Component c : all) {
                        if (!(c instanceof JTable t) || t.getColumnCount() != 9 || !"Tool".equals(t.getColumnName(2)) || !"Length".equals(t.getColumnName(8))) continue;
                        t.setRowSelectionInterval(0, 0);
                        @SuppressWarnings("unchecked")
                        javax.swing.JPopupMenu menu = ((java.util.function.Supplier<javax.swing.JPopupMenu>) t.getClientProperty(osertsuite.ui.Hotkeys.MENU)).get();
                        List<String> items = new ArrayList<>();
                        for (Component each : menu.getComponents()) if (each instanceof javax.swing.JMenuItem i) items.add(i.getText());
                        Expect.isTrue(items.contains("Save item"), "a right click on a row brings up the menu, with Save item in it: " + items);
                        Expect.isTrue(items.contains("Scan") && items.contains("Copy URL"), "with the rest of the rows' menu: " + items);
                    }
                    Expect.isTrue(tables >= 1, "the task's Logger table was found: " + tables);
                    Expect.isTrue(bars >= 1, "its view filter bar was found: " + bars);
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e.getCause() == null ? e.toString() : e.getCause() + " at " + java.util.Arrays.toString(java.util.Arrays.copyOf(e.getCause().getStackTrace(), 4)), e); } });
            } catch (Exception e) { throw new RuntimeException(e.getCause() == null ? e.toString() : String.valueOf(e.getCause().getMessage()), e); }
        });
    }
}
