package osertsuite.proxy;

import osertsuite.core.ProjectObjectFilter;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.ColumnRows;
import osertsuite.ui.CustomColumnState;
import osertsuite.ui.TableLayoutMenu;

import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumn;
import java.util.List;

/**
 * What the Proxy tool keeps in a project: the history filter and the custom
 * columns. The project file admits only the classes on its list, so the state
 * is put through the same copy a save makes and read back as an open would.
 */
public final class ProxyStateTest {

    public void run() {
        Harness.suite("proxy saved state");

        Harness.test("the filter and the custom columns survive a save and an open", () -> {
            String src = "return requestResponse.request().method();";
            String ws = "return message.direction();";
            ProxyTool.ProxyState state = new ProxyTool.ProxyState(HistoryFilter.proxyDefaults(),
                    new CustomColumnState(List.of(new CustomColumnState.Def("Method", src))),
                    new CustomColumnState(List.of(new CustomColumnState.Def("Way", ws))));
            Object back;
            try { back = ProjectObjectFilter.copyForSnapshot(state); }
            catch (Exception e) { throw new RuntimeException("the project file refused it: " + e, e); }
            Expect.isTrue(back instanceof ProxyTool.ProxyState, "the same kind of state comes back");
            ProxyTool.ProxyState got = (ProxyTool.ProxyState) back;
            Expect.isTrue(got.filter != null, "the filter is there");
            Expect.equal(got.columns.columns().size(), 1, "one column");
            Expect.equal(got.columns.columns().get(0).name(), "Method", "its name");
            Expect.equal(got.columns.columns().get(0).source(), src, "its script");
            Expect.equal(got.wsColumns.columns().size(), 1, "one WebSockets history column");
            Expect.equal(got.wsColumns.columns().get(0).source(), ws, "the WebSockets column's script");
        });

        Harness.test("a state with no custom columns survives too", () -> {
            ProxyTool.ProxyState state = new ProxyTool.ProxyState(HistoryFilter.proxyDefaults(),
                    new CustomColumnState(List.of()), null);
            Object back;
            try { back = ProjectObjectFilter.copyForSnapshot(state); }
            catch (Exception e) { throw new RuntimeException("the project file refused it: " + e, e); }
            Expect.isTrue(back instanceof ProxyTool.ProxyState ps && ps.columns.isEmpty(), "an empty list of columns");
        });

        Harness.test("clearing the custom columns leaves the table's own columns as they were", () -> {
            DefaultTableModel base = new DefaultTableModel(new Object[][] {{"a", "b", "c"}}, new Object[] {"One", "Two", "Three"});
            JTable t = new JTable(base);
            t.getColumnModel().getColumn(0).setPreferredWidth(123);
            t.moveColumn(2, 1);
            TableColumn two = t.getColumnModel().getColumn(2);
            t.getColumnModel().removeColumn(two);   // hidden by the user
            ColumnRows rows = new ColumnRows() {
                @Override public Object key(int row) { return row; }
                @Override public osertsuite.script.api.HttpRequestResponse message(int row) { return null; }
            };
            TableLayoutMenu.addInactive(t, rows, "Extra", "return 1;");
            Expect.equal(t.getColumnCount(), 3, "the custom column is on show");

            TableLayoutMenu.clear(t);
            Expect.isTrue(t.getModel() == base, "the table is back on its own model");
            Expect.equal(t.getColumnCount(), 2, "the hidden column stays hidden and the custom one is gone");
            Expect.equal(String.valueOf(t.getColumnModel().getColumn(0).getHeaderValue()), "One", "first column");
            Expect.equal(String.valueOf(t.getColumnModel().getColumn(1).getHeaderValue()), "Three", "the order the user chose");
            Expect.equal(t.getColumnModel().getColumn(0).getPreferredWidth(), 123, "the width the user chose");
            Expect.isTrue(TableLayoutMenu.definitions(t).isEmpty(), "no custom columns left");
        });
    }
}
