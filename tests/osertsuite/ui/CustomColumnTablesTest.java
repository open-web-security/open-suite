package osertsuite.ui;

import osertsuite.core.SuiteContext;
import osertsuite.script.ColumnRun;
import osertsuite.script.Compiled;
import osertsuite.script.ScriptCompiler;
import osertsuite.script.ScriptKind;
import osertsuite.script.WsColumnFn;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Utilities;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import javax.tools.ToolProvider;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Custom columns beyond the Proxy HTTP history: WebSocket column scripts run
 * on a WebSocket message, a table's own sorter follows the wrapped model so a
 * custom column can be sorted, columns go into and come out of the script
 * library, a project's columns come back on any table, and a table with no
 * message behind its rows offers no custom column at all.
 */
public final class CustomColumnTablesTest {

    private static ScriptCompiler compiler() { return new ScriptCompiler(ToolProvider.getSystemJavaCompiler()); }

    private static osertsuite.core.WebSocketMessage ws(String text, boolean toServer) {
        return new osertsuite.core.WebSocketMessage(7, "h",
                toServer ? osertsuite.core.WebSocketMessage.Direction.C2S : osertsuite.core.WebSocketMessage.Direction.S2C,
                osertsuite.core.WebSocketMessage.Op.TEXT, text.getBytes(StandardCharsets.UTF_8), false);
    }

    /** Rows over a list of WebSocket messages, as the WebSockets history gives them. */
    private static ColumnRows wsRows(List<osertsuite.core.WebSocketMessage> list) {
        return new ColumnRows() {
            @Override public Object key(int row) { return list.get(row); }
            @Override public HttpRequestResponse message(int row) { return null; }
            @Override public ScriptKind kind() { return ScriptKind.WS_COLUMN; }
            @Override public ColumnRun.Result run(Object fn, int row, Utilities u) {
                return ColumnRun.value((WsColumnFn) fn, osertsuite.script.api.WebSocketMessage.of(list.get(row)), u);
            }
        };
    }

    private static void run(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            // The failure itself, not the wrapper, so its message reaches the report.
            if (e.getCause() instanceof Error err) throw err;
            throw new AssertionError(e.getCause());
        }
        catch (Exception e) { throw new AssertionError(e); }
    }

    private static <T extends Component> List<T> find(Container root, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component c : root.getComponents()) {
            if (type.isInstance(c)) out.add(type.cast(c));
            if (c instanceof Container k) out.addAll(find(k, type));
        }
        return out;
    }

    private static List<String> items(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem i) out.add(i.getText());
        return out;
    }

    public void run() {
        Harness.suite("custom columns on other tables");

        Harness.test("a WebSocket column script runs on the message", () -> {
            Compiled<?> c = compiler().compile(ScriptKind.WS_COLUMN,
                    "return (message.direction() == WebSocketMessage.Direction.CLIENT_TO_SERVER ? \"out \" : \"in \") + message.payload();");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            List<osertsuite.core.WebSocketMessage> list = List.of(ws("hello", true), ws("world", false));
            DefaultTableModel base = new DefaultTableModel(new Object[][] {{"a"}, {"b"}}, new Object[] {"#"});
            CustomColumnModel model = new CustomColumnModel(base, wsRows(list));
            int col = model.add("Way", c.fn());
            Expect.equal(model.getValueAt(0, col), "out hello", "a message to the server");
            Expect.equal(model.getValueAt(1, col), "in world", "a message to the client");
        });

        Harness.test("an HTTP column script is refused as a WebSocket column", () -> {
            Compiled<?> c = compiler().compile(ScriptKind.WS_COLUMN, "return requestResponse.request().method();");
            Expect.isFalse(c.ok(), "a WebSocket column has no requestResponse");
        });

        Harness.test("the WebSocket column the dialog starts with compiles", () -> {
            Compiled<?> c = compiler().compile(ScriptKind.WS_COLUMN, TableLayoutMenu.firstScript(ScriptKind.WS_COLUMN));
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            Compiled<?> h = compiler().compile(ScriptKind.TABLE_COLUMN, TableLayoutMenu.firstScript(ScriptKind.TABLE_COLUMN));
            Expect.isTrue(h.ok(), "the HTTP one too: " + h.errors());
        });

        Harness.test("a custom column can be sorted: the table's sorter follows the wrapped model", () -> run(() -> {
            List<osertsuite.core.WebSocketMessage> list = List.of(ws("bb", true), ws("a", true), ws("ccc", true));
            DefaultTableModel base = new DefaultTableModel(new Object[][] {{"1"}, {"2"}, {"3"}}, new Object[] {"#"});
            JTable t = new JTable(base);
            TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(base);
            t.setRowSorter(sorter);
            Compiled<?> c = compiler().compile(ScriptKind.WS_COLUMN, "return message.length();");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            TableLayoutMenu.add(t, wsRows(list), "Len", "return message.length();", c.fn());
            Expect.isTrue(t.getRowSorter() == sorter, "the tool's own sorter is kept");
            Expect.isTrue(sorter.getModel() == t.getModel(), "and now sorts the wrapped model");
            sorter.setSortKeys(List.of(new RowSorter.SortKey(1, SortOrder.ASCENDING)));
            List<Object> order = new ArrayList<>();
            for (int i = 0; i < t.getRowCount(); i++) order.add(t.getValueAt(i, 1));
            Expect.equal(order.toString(), "[1, 2, 3]", "rows ordered by the script's value");
            TableLayoutMenu.clear(t);
            Expect.isTrue(sorter.getModel() == base, "clearing points the sorter back at the table's own model");
        }));

        Harness.test("a table with no message behind its rows offers no custom column", () -> run(() -> {
            JTable t = new JTable(new DefaultTableModel(new Object[] {"A"}, 0));
            Expect.isFalse(items(TableLayoutMenu.build(t)).contains("Add custom column"), "no custom column without rows");
            Expect.isTrue(items(TableLayoutMenu.build(t, wsRows(List.of()))).contains("Add custom column"), "offered with rows");
        }));

        Harness.test("a column's script is saved to the library and offered back from it", () -> {
            String home = System.getProperty("user.home");
            Path tmp;
            try { tmp = Files.createTempDirectory("columns-home"); } catch (Exception e) { throw new AssertionError(e); }
            System.setProperty("user.home", tmp.toString());
            try {
                Path f = TableLayoutMenu.saveToLibrary(null, ScriptKind.WS_COLUMN, "Way/../x", "return message.url();");
                Expect.isTrue(f != null && Files.isRegularFile(f), "written");
                Expect.equal(f.getParent(), ScriptKind.WS_COLUMN.dir(ScriptKind.root()), "in the kind's own library folder");
                Expect.isFalse(f.getFileName().toString().contains("/"), "the name cannot leave the folder");
                String[] got = new String[2];
                JPopupMenu m = TableLayoutMenu.libraryMenu(ScriptKind.WS_COLUMN, (n, text) -> { got[0] = n; got[1] = text; });
                List<String> names = items(m);
                Expect.equal(names.size(), 1, "one script offered: " + names);
                ((JMenuItem) m.getComponent(0)).doClick();
                Expect.equal(got[1], "return message.url();", "the script loads");
                Expect.equal(items(TableLayoutMenu.libraryMenu(ScriptKind.TABLE_COLUMN, (n, t) -> { })).size(), 1,
                        "HTTP columns list only their own kind (a note that there are none)");
            } catch (Exception e) {
                throw new AssertionError(e);
            } finally {
                System.setProperty("user.home", home);
            }
        });

        Harness.test("a project's columns come back on the table, and only pinned scripts run", () -> run(() -> {
            SuiteContext ctx = new SuiteContext();
            List<osertsuite.core.WebSocketMessage> list = List.of(ws("hi", true));
            JTable t = new JTable(new DefaultTableModel(new Object[][] {{"1"}}, new Object[] {"#"}));
            String src = "return message.payload().toUpperCase();";
            Compiled<?> c = compiler().compile(ScriptKind.WS_COLUMN, src);
            TableLayoutMenu.add(t, wsRows(list), "Up", src, c.fn());
            CustomColumnState saved = TableLayoutMenu.save(t, ctx.settings());
            Expect.equal(saved.columns().size(), 1, "one column saved");

            JTable again = new JTable(new DefaultTableModel(new Object[][] {{"1"}}, new Object[] {"#"}));
            int held = TableLayoutMenu.restore(again, wsRows(list), saved, ctx.settings());
            Expect.equal(held, 0, "a script saved here runs");
            Expect.equal(again.getModel().getValueAt(0, 1), "HI", "its value");

            CustomColumnState foreign = new CustomColumnState(List.of(new CustomColumnState.Def("X", "return \"never\";")));
            held = TableLayoutMenu.restore(again, wsRows(list), foreign, ctx.settings());
            Expect.equal(held, 1, "a script from elsewhere is kept, not run");
            Expect.equal(again.getModel().getColumnCount(), 2, "the earlier project's column went; the new one is there");
            Expect.isTrue(String.valueOf(again.getModel().getValueAt(0, 1)).contains("not run"), "and says so");
            Expect.isTrue(TableLayoutMenu.heldNote(held) != null, "with a note for the user");
        }));

        Harness.test("the Add custom column form builds and paints, with its library links", () -> run(() -> {
            JTable t = new JTable(new DefaultTableModel(new Object[] {"A"}, 0));
            JTextField name = new JTextField();
            JTextArea script = new JTextArea(TableLayoutMenu.firstScript(ScriptKind.WS_COLUMN), 6, 48);
            JPanel form = TableLayoutMenu.dialogForm(t, ScriptKind.WS_COLUMN, name, script);
            JFrame f = new JFrame();
            f.add(form);
            f.pack();
            Expect.isTrue(form.getWidth() > 200 && form.getHeight() > 100, "the form has a size");
            BufferedImage img = new BufferedImage(form.getWidth(), form.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            form.paint(g);
            g.dispose();
            boolean signature = false;
            for (JLabel l : find(form, JLabel.class))
                if (l.getText() != null && l.getText().contains(ScriptKind.WS_COLUMN.signature)) signature = true;
            Expect.isTrue(signature, "the form names the signature the script is the body of");
            int links = 0;
            for (JLabel l : find(form, JLabel.class)) {
                if (l.getText() != null && l.getText().contains("Select from library")) links++;
                if (l.getText() != null && l.getText().contains("Save to library")) links++;
            }
            Expect.equal(links, 2, "Select from library and Save to library");
            f.dispose();
        }));
    }
}
