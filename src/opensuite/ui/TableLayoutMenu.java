package opensuite.ui;

import opensuite.script.Compiled;
import opensuite.script.ScriptCompiler;
import opensuite.script.TableColumnFn;

import javax.swing.*;
import javax.swing.table.TableColumn;
import javax.swing.table.TableColumnModel;
import javax.swing.table.TableModel;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;

/**
 * The menu every table's kebab opens: "Table layout" with one check item per
 * column to show or hide it, "Restore default layout", and "Add custom
 * column". Hidden columns are kept (removed from the column model, remembered
 * on the table) so they can be restored; the default layout is whatever the
 * table had the first time the menu saw it.
 *
 * <p>A table that can name the message behind a row passes {@link ColumnRows}
 * to {@link #build(JTable, ColumnRows)}. Its custom columns are compiled and
 * show the value the script computes. Other tables keep the old placeholder,
 * so adding the menu to a table never required wiring a script API first.
 */
public final class TableLayoutMenu {
    private TableLayoutMenu() {}

    private static final String HIDDEN = "opensuite.table.hidden";
    private static final String DEFAULT = "opensuite.table.default";

    /** What the script box starts with: the status code of the response. */
    private static final String FIRST_SCRIPT =
        "return requestResponse.response() == null ? \"\" : requestResponse.response().statusCode();\n";

    /** Build the menu for a table with no custom-column support. */
    public static JPopupMenu build(JTable table) { return build(table, null); }

    /** Build the menu for this table. */
    public static JPopupMenu build(JTable table, ColumnRows rows) {
        JPopupMenu m = new JPopupMenu();
        JMenu layout = new JMenu("Table layout");
        layout.setFont(Ui.PLAIN);
        layout.setIcon(Glyphs.copy(14, Theme.MUTED));
        rememberDefault(table);
        List<TableColumn> hidden = hidden(table);
        // Every column the model knows, in the table's current order then the hidden ones.
        List<TableColumn> all = new ArrayList<>();
        TableColumnModel cm = table.getColumnModel();
        for (int i = 0; i < cm.getColumnCount(); i++) all.add(cm.getColumn(i));
        all.addAll(hidden);
        for (TableColumn col : all) {
            String name = String.valueOf(col.getHeaderValue());
            if (name.isBlank()) name = "(column " + (col.getModelIndex() + 1) + ")";
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(name, !hidden.contains(col));
            item.setFont(Ui.PLAIN);
            item.addActionListener(e -> {
                if (item.isSelected()) { hidden.remove(col); cm.addColumn(col); }
                else if (cm.getColumnCount() > 1) { hidden.add(col); cm.removeColumn(col); }
            });
            layout.add(item);
        }
        layout.addSeparator();
        JMenuItem restore = new JMenuItem("Restore default layout");
        restore.setFont(Ui.PLAIN);
        restore.addActionListener(e -> restoreDefault(table));
        layout.add(restore);
        m.add(layout);

        JMenuItem custom = new JMenuItem("Add custom column");
        custom.setFont(Ui.PLAIN);
        custom.setIcon(Glyphs.plus(14, Theme.MUTED));
        custom.addActionListener(e -> addCustomColumn(table, rows));
        m.add(custom);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<TableColumn> hidden(JTable t) {
        Object o = t.getClientProperty(HIDDEN);
        if (o instanceof List<?> l) return (List<TableColumn>) l;
        List<TableColumn> l = new ArrayList<>();
        t.putClientProperty(HIDDEN, l);
        return l;
    }

    private static void rememberDefault(JTable t) {
        if (t.getClientProperty(DEFAULT) != null) return;
        List<TableColumn> cols = new ArrayList<>();
        TableColumnModel cm = t.getColumnModel();
        for (int i = 0; i < cm.getColumnCount(); i++) cols.add(cm.getColumn(i));
        t.putClientProperty(DEFAULT, cols);
    }

    @SuppressWarnings("unchecked")
    private static void restoreDefault(JTable t) {
        Object o = t.getClientProperty(DEFAULT);
        if (!(o instanceof List<?> def)) return;
        TableColumnModel cm = t.getColumnModel();
        while (cm.getColumnCount() > 0) cm.removeColumn(cm.getColumn(0));
        for (TableColumn c : (List<TableColumn>) def) cm.addColumn(c);
        hidden(t).clear();
    }

    /** Ask for a name and a script, compile it, and add a column that shows what it computes. */
    private static void addCustomColumn(JTable t, ColumnRows rows) {
        JTextField name = Ui.field("");
        JTextArea script = new JTextArea(FIRST_SCRIPT, 6, 48);
        script.setFont(Ui.MONO);
        JPanel form = new JPanel(new BorderLayout(0, 6));
        form.add(Ui.form("Column name:", name), BorderLayout.NORTH);
        form.add(Ui.vbox(Ui.label("Script (Object column(HttpRequestResponse requestResponse, Utilities utilities)):"),
                Ui.scroll(script)), BorderLayout.CENTER);

        int ok = JOptionPane.showConfirmDialog(t, form, "Add custom column",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (ok != JOptionPane.OK_OPTION || name.getText().isBlank()) return;
        String title = name.getText().strip();
        String source = script.getText();

        // A table with no message source keeps the old placeholder column.
        if (rows == null) { addPlaceholder(t, title); return; }

        ScriptCompiler compiler = ScriptCompiler.shared();
        if (!compiler.available()) {
            JOptionPane.showMessageDialog(t, "No Java compiler is available in this runtime.",
                    "Add custom column", JOptionPane.ERROR_MESSAGE);
            return;
        }
        Compiled<TableColumnFn> made = compiler.compileColumn(source);
        if (!made.ok()) {
            JOptionPane.showMessageDialog(t, String.join("\n", made.errors()),
                    "Add custom column", JOptionPane.ERROR_MESSAGE);
            return;
        }

        add(t, rows, title, source, made.fn());
    }

    /**
     * Add a compiled custom column to a table. Shared by the dialog and by
     * project restore, so both go through exactly one path for wrapping the
     * model and adding the view column.
     */
    public static void add(JTable t, ColumnRows rows, String title, String source, TableColumnFn fn) {
        CustomColumnModel model = wrap(t, rows);
        int index = model.add(title, source, fn);
        showColumn(t, title, index);
    }

    /** Add a column whose script is kept but was not allowed to run (e.g. from another project). */
    public static void addInactive(JTable t, ColumnRows rows, String title, String source) {
        CustomColumnModel model = wrap(t, rows);
        int index = model.addInactive(title, source);
        showColumn(t, title, index);
    }

    /** The script-backed columns already on this table, for saving with the project. */
    public static List<CustomColumnState.Def> definitions(JTable t) {
        return t.getModel() instanceof CustomColumnModel c ? c.definitions() : List.of();
    }

    /** Only the columns whose scripts ran here: these are the ones save may pin. */
    public static List<CustomColumnState.Def> runnableDefinitions(JTable t) {
        return t.getModel() instanceof CustomColumnModel c ? c.runnableDefinitions() : List.of();
    }

    /** Whether this table has custom columns (and so a model worth saving). */
    public static boolean hasCustomColumns(JTable t) {
        return t.getModel() instanceof CustomColumnModel;
    }

    /** Remove all custom columns and unwrap back to the ordinary model. */
    public static void clear(JTable t) {
        if (!(t.getModel() instanceof CustomColumnModel c)) return;
        TableColumnModel cm = t.getColumnModel();
        for (int i = cm.getColumnCount() - 1; i >= 0; i--) {
            if (String.valueOf(cm.getColumn(i).getIdentifier()).startsWith("custom:"))
                cm.removeColumn(cm.getColumn(i));
        }
        // The table's own columns stay as they are: shown, hidden, ordered and sized.
        hidden(t).removeIf(col -> String.valueOf(col.getIdentifier()).startsWith("custom:"));
        t.setModel(c.base());
    }

    private static CustomColumnModel wrap(JTable t, ColumnRows rows) {
        TableModel base = t.getModel();
        if (base instanceof CustomColumnModel c) return c;
        CustomColumnModel model = new CustomColumnModel(base, rows);
        // The existing columns keep their model indices and widths when the model is wrapped.
        t.setAutoCreateColumnsFromModel(false);
        t.setModel(model);
        return model;
    }

    private static void showColumn(JTable t, String title, int index) {
        TableColumn col = new TableColumn(index);
        col.setHeaderValue(title);
        col.setIdentifier("custom:" + title);
        t.getColumnModel().addColumn(col);
    }

    private static void addPlaceholder(JTable t, String title) {
        TableColumn col = new TableColumn(0);
        col.setHeaderValue(title);
        col.setIdentifier("custom:" + title);
        col.setCellRenderer(new javax.swing.table.DefaultTableCellRenderer() {
            @Override public java.awt.Component getTableCellRendererComponent(JTable tb, Object v, boolean sel, boolean f, int r, int c) {
                super.getTableCellRendererComponent(tb, "", sel, f, r, c);
                setForeground(Theme.MUTED);
                setText("script");
                return this;
            }
        });
        t.getColumnModel().addColumn(col);
    }
}
