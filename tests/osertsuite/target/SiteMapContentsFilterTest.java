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
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;

/**
 * The site map's Contents table can be searched, which filters its rows. The
 * table picks its first row when another node is chosen, and keeps the chosen
 * row as the site map grows; both counted the rows the search had hidden too.
 */
public final class SiteMapContentsFilterTest {

    private static LogEntry entry(String host, String path) { return entry(host, path, "200 OK"); }

    private static LogEntry entry(String host, String path, String status) {
        HttpService svc = new HttpService(host, 443, true);
        LogEntry e = new LogEntry("proxy", svc, new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 " + status + "\r\nContent-Type: text/html\r\n\r\n<p>")));
        return e;
    }

    public void run() {
        Harness.suite("Site map Contents search");

        Harness.test("choosing another node while the Contents search hides every row of it does not throw", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                target.init(ctx);
                JComponent[] map = new JComponent[1];
                SwingUtilities.invokeAndWait(() -> {
                    for (ToolModule.Tab t : target.tabs()) if (t.title().equals("Site map")) map[0] = t.component();
                });
                List<LogEntry> entries = new ArrayList<>();
                for (String host : new String[]{ "a.test", "b.test" })
                    for (int i = 0; i < 3; i++) entries.add(entry(host, "/page" + i));
                ctx.siteMapReloaded(entries);
                Throwable[] thrown = {null};
                int[] shown = {-1};
                SwingUtilities.invokeAndWait(() -> {
                    JTree tree = all(map[0], JTree.class).get(0);
                    JTable items = null;
                    for (JTable t : all(map[0], JTable.class)) if (t.getColumnCount() == 10 && "Host".equals(t.getColumnName(0))) items = t;
                    // The Contents panel: the table's scroll pane and the heading with the search.
                    java.awt.Container contents = items.getParent().getParent().getParent();
                    JTextField search = all(contents, JTextField.class).get(0);
                    search.setText("nothing-matches-this");
                    int row = -1;
                    for (int r = 0; r < tree.getRowCount(); r++)
                        if (tree.getPathForRow(r).getLastPathComponent().toString().contains("b.test")) row = r;
                    Expect.isTrue(row >= 0, "the second host is in the tree");
                    try { tree.setSelectionRow(row); }
                    catch (Throwable t) { thrown[0] = t; }
                    shown[0] = items.getRowCount();
                });
                Expect.equal(thrown[0] == null ? null : thrown[0].toString(), null, "the node is chosen without an exception");
                Expect.equal(shown[0], 0, "and the search still hides its rows");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the item shown is the row chosen, not the row in its place before the search", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                target.init(ctx);
                JComponent[] map = new JComponent[1];
                SwingUtilities.invokeAndWait(() -> {
                    for (ToolModule.Tab t : target.tabs()) if (t.title().equals("Site map")) map[0] = t.component();
                });
                List<LogEntry> entries = new ArrayList<>();
                for (int i = 0; i < 3; i++) entries.add(entry("a.test", "/page" + i));
                ctx.siteMapReloaded(entries);
                String[] path = {null};
                SwingUtilities.invokeAndWait(() -> {
                    JTree tree = all(map[0], JTree.class).get(0);
                    JTable items = null;
                    for (JTable t : all(map[0], JTable.class)) if (t.getColumnCount() == 10 && "Host".equals(t.getColumnName(0))) items = t;
                    java.awt.Container contents = items.getParent().getParent().getParent();
                    all(contents, JTextField.class).get(0).setText("page2");
                    for (int r = 0; r < tree.getRowCount(); r++)
                        if (tree.getPathForRow(r).getLastPathComponent().toString().contains("a.test")) tree.setSelectionRow(r);
                    items.clearSelection();
                    items.setRowSelectionInterval(0, 0);          // the one row the search leaves
                    osertsuite.ui.MessagePair pair = all(map[0], osertsuite.ui.MessagePair.class).get(0);
                    path[0] = pair.request().message().path();
                });
                Expect.equal(path[0], "/page2", "the request shown is the row's own");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        newTrafficKeepsTheChosenItem();
        newTrafficDoesNotRedrawTheChosenItem();
    }

    void newTrafficDoesNotRedrawTheChosenItem() {
        Harness.test("new traffic under the chosen node does not draw the chosen item again; an update of that item does", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                target.init(ctx);
                JComponent[] map = new JComponent[1];
                SwingUtilities.invokeAndWait(() -> {
                    for (ToolModule.Tab t : target.tabs()) if (t.title().equals("Site map")) map[0] = t.component();
                });
                List<LogEntry> entries = new ArrayList<>();
                LogEntry chosen = entry("a.test", "/b", "302 Found");
                entries.add(entry("a.test", "/a", "302 Found"));
                entries.add(chosen);
                ctx.siteMapReloaded(entries);
                SwingUtilities.invokeAndWait(() -> {
                    JTree tree = all(map[0], JTree.class).get(0);
                    for (int r = 0; r < tree.getRowCount(); r++)
                        if (tree.getPathForRow(r).getLastPathComponent().toString().contains("a.test")) tree.setSelectionRow(r);
                    JTable items = itemsOf(map[0]);
                    for (int r = 0; r < items.getRowCount(); r++)
                        if ("/b".equals(items.getValueAt(r, 2))) items.setRowSelectionInterval(r, r);
                });
                for (int i = 0; i < 4; i++) { SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(150); }
                // Every time the viewer is drawn afresh it is handed a new copy of the request.
                Object[] first = {null};
                SwingUtilities.invokeAndWait(() -> first[0] = all(map[0], osertsuite.ui.MessagePair.class).get(0).request().message());
                Object[] now = {null};
                for (int round = 0; round < 5; round++) {
                    for (String p : new String[]{"/c" + round, "/d" + round}) { LogEntry e = entry("a.test", p, "200 OK"); ctx.store().add(e); ctx.siteMapChanged(e); }
                    for (int i = 0; i < 3; i++) { SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(150); }
                }
                String[] shown = {null};
                int[] rows = {0};
                SwingUtilities.invokeAndWait(() -> {
                    osertsuite.ui.MessagePair pair = all(map[0], osertsuite.ui.MessagePair.class).get(0);
                    shown[0] = pair.request().message() == null ? null : pair.request().message().path();
                    now[0] = pair.request().message();
                    rows[0] = itemsOf(map[0]).getRowCount();
                });
                Expect.equal(rows[0], 12, "the new items are listed");
                Expect.equal(chosenPath(map[0]), "/b", "the chosen item stays chosen");
                Expect.equal(shown[0], "/b", "and its request is the one shown");
                Expect.isTrue(now[0] == first[0], "and it was not drawn again for traffic to other pages");
                // The chosen exchange itself comes in again (its answer arrived later, say): it is drawn afresh.
                ctx.siteMapChanged(chosen);
                for (int i = 0; i < 3; i++) { SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(150); }
                SwingUtilities.invokeAndWait(() -> now[0] = all(map[0], osertsuite.ui.MessagePair.class).get(0).request().message());
                Expect.isTrue(now[0] != first[0], "an update of the chosen item is drawn");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    /** The table of a node's contents. */
    private static JTable itemsOf(JComponent map) {
        for (JTable t : all(map, JTable.class)) if (t.getColumnCount() == 10 && "Host".equals(t.getColumnName(0))) return t;
        return null;
    }

    private static String chosenPath(JComponent map) {
        JTable items = itemsOf(map);
        int r = items.getSelectedRow();
        return r < 0 ? null : String.valueOf(items.getValueAt(r, 2));
    }

    void newTrafficKeepsTheChosenItem() {
        Harness.test("an item chosen in the contents stays chosen, and shown, when new traffic sorts in above it", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                target.init(ctx);
                JComponent[] map = new JComponent[1];
                SwingUtilities.invokeAndWait(() -> {
                    for (ToolModule.Tab t : target.tabs()) if (t.title().equals("Site map")) map[0] = t.component();
                });
                List<LogEntry> entries = new ArrayList<>();
                entries.add(entry("a.test", "/a", "302 Found"));
                entries.add(entry("a.test", "/b", "302 Found"));
                ctx.siteMapReloaded(entries);
                SwingUtilities.invokeAndWait(() -> {
                    JTree tree = all(map[0], JTree.class).get(0);
                    for (int r = 0; r < tree.getRowCount(); r++)
                        if (tree.getPathForRow(r).getLastPathComponent().toString().contains("a.test")) tree.setSelectionRow(r);
                    JTable items = itemsOf(map[0]);
                    for (int r = 0; r < items.getRowCount(); r++)
                        if ("/b".equals(items.getValueAt(r, 2))) items.setRowSelectionInterval(r, r);
                });
                String[] before = {null};
                SwingUtilities.invokeAndWait(() -> {
                    JTable items = itemsOf(map[0]);
                    JTree tree = all(map[0], JTree.class).get(0);
                    StringBuilder seen = new StringBuilder();
                    for (int r = 0; r < tree.getRowCount(); r++) seen.append(tree.getPathForRow(r).getLastPathComponent()).append(';');
                    for (int r = 0; r < items.getRowCount(); r++) seen.append('[').append(items.getValueAt(r, 2)).append(']');
                    before[0] = chosenPath(map[0]) + " " + seen;
                });
                Expect.isTrue(before[0].startsWith("/b "), "the item is chosen: " + before[0]);
                // New traffic to the same host with a lower status code: it sorts in above the chosen row.
                for (String p : new String[]{"/c", "/d", "/e"}) { LogEntry e = entry("a.test", p, "200 OK"); ctx.store().add(e); ctx.siteMapChanged(e); }
                for (int i = 0; i < 6; i++) { SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(150); }
                String[] after = {null, null};
                int[] rows = {0};
                SwingUtilities.invokeAndWait(() -> {
                    after[0] = chosenPath(map[0]);
                    osertsuite.ui.MessagePair pair = all(map[0], osertsuite.ui.MessagePair.class).get(0);
                    after[1] = pair.request().message() == null ? null : pair.request().message().path();
                    rows[0] = itemsOf(map[0]).getRowCount();
                });
                Expect.equal(rows[0], 5, "the new items are listed");
                Expect.equal(after[0], "/b", "the chosen item stays chosen");
                Expect.equal(after[1], "/b", "and its request is the one shown");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static <T> List<T> all(java.awt.Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof java.awt.Container kc) out.addAll(all(kc, type));
        }
        return out;
    }
}
