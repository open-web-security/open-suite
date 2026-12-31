package osertsuite.ui;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Every table that lists requests has the rows' right-click menu: the Logger, the search and find windows, the Locator. */
public final class RequestTableMenuTest {

    private static void walk(Component c, List<JTable> out) {
        if (c instanceof JTable t) out.add(t);
        if (c instanceof Container k) for (Component each : k.getComponents()) walk(each, out);
    }

    /** The tables under {@code root} that have the rows' menu. */
    private static int withMenu(Component root) {
        List<JTable> tables = new ArrayList<>();
        walk(root, tables);
        int n = 0;
        for (JTable t : tables) if (t.getClientProperty(Hotkeys.MENU) != null) n++;
        return n;
    }

    private static osertsuite.core.LogEntry entry() {
        osertsuite.core.LogEntry e = new osertsuite.core.LogEntry("proxy", HttpService.of("shop.test", 80, false),
                new HttpMessage("GET /cart HTTP/1.1\r\nHost: shop.test\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)));
        e.setResponse(new HttpMessage("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)));
        return e;
    }

    /**
     * Put one request in the list a table is drawn from, choose its row, and give the items of the menu a right click
     * brings up for it. The list is the private field {@code field} of {@code owner}; its items are {@code item}.
     */
    private static List<String> rightClick(Component root, Object owner, String field, Object item) throws ReflectiveOperationException {
        java.lang.reflect.Field f = owner.getClass().getDeclaredField(field);
        f.setAccessible(true);
        @SuppressWarnings("unchecked") List<Object> rows = (List<Object>) f.get(owner);
        rows.add(item);
        List<JTable> tables = new ArrayList<>();
        walk(root, tables);
        for (JTable t : tables) {
            if (t.getClientProperty(Hotkeys.MENU) == null) continue;
            ((javax.swing.table.AbstractTableModel) t.getModel()).fireTableDataChanged();
            t.setRowSelectionInterval(0, 0);
            @SuppressWarnings("unchecked")
            javax.swing.JPopupMenu menu = ((java.util.function.Supplier<javax.swing.JPopupMenu>) t.getClientProperty(Hotkeys.MENU)).get();
            List<String> items = new ArrayList<>();
            for (Component each : menu.getComponents()) if (each instanceof javax.swing.JMenuItem i) items.add(i.getText());
            return items;
        }
        return List.of();
    }

    public void run() {
        Harness.suite("the right-click menu on tables of requests");

        Harness.test("the Logger, the Locator, the search window and the find window each give their request rows the menu", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> { try {
                    SuiteContext ctx = new SuiteContext();
                    osertsuite.logger.LoggerTool logger = new osertsuite.logger.LoggerTool();
                    logger.init(ctx);
                    Expect.equal(withMenu((Component) logger.tabs()[0].component()), 1, "the Logger's table");

                    osertsuite.locator.LocatorTool locator = new osertsuite.locator.LocatorTool();
                    locator.init(ctx);
                    Expect.equal(withMenu((Component) locator.tabs()[0].component()), 1, "the Locator's results (its list of watches holds no requests)");

                    Expect.isTrue(rightClick((Component) locator.tabs()[0].component(), locator, "hits", new osertsuite.locator.LocatorSearch.Hit(entry(), 1, "x")).contains("Save item"),
                            "a right click on a Locator result brings up the menu");

                    SearchWindow search = new SearchWindow(ctx);
                    try {
                        Expect.equal(withMenu(search), 1, "the search window's results");
                        Expect.isTrue(rightClick(search, search, "results", entry()).contains("Save item"), "a right click on a search result brings up the menu");
                    } finally { search.dispose(); }

                    HttpService svc = HttpService.of("example.test", 80, false);
                    HttpMessage req = new HttpMessage("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    Window find = new osertsuite.engagement.FindWindow(ctx, osertsuite.engagement.FindWindow.Kind.values()[0], svc, req);
                    try { Expect.equal(withMenu(find), 1, "the find window's results"); } finally { find.dispose(); }
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); } });
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
