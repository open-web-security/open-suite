package osertsuite.ui;


import osertsuite.i18n.I18n;
import osertsuite.script.Compiled;
import osertsuite.script.ScriptCompiler;
import osertsuite.script.ScriptKind;
import osertsuite.script.ScriptLibrary;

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
 * show the value the script computes. A table with no message behind its rows
 * has no "Add custom column".
 */
public final class TableLayoutMenu {
    private TableLayoutMenu() {}

    private static final String HIDDEN = "osertsuite.table.hidden";
    private static final String DEFAULT = "osertsuite.table.default";

    /** What the script box starts with: the response's status code, or a WebSocket message's direction. */
    static String firstScript(ScriptKind kind) {
        return kind == ScriptKind.WS_COLUMN
                ? "return message.direction() == WebSocketMessage.Direction.CLIENT_TO_SERVER ? \"out\" : \"in\";\n"
                : "return requestResponse.response() == null ? \"\" : requestResponse.response().statusCode();\n";
    }

    /** Build the menu for a table with no custom-column support. */
    public static JPopupMenu build(JTable table) { return build(table, null); }

    /** Build the menu for this table. */
    public static JPopupMenu build(JTable table, ColumnRows rows) {
        JPopupMenu m = new JPopupMenu();
        JMenu layout = new JMenu(I18n.t("Table layout"));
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
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(name.startsWith("(column ") ? name : Ui.headerText(name), !hidden.contains(col));
            item.setFont(Ui.PLAIN);
            item.addActionListener(e -> {
                if (item.isSelected()) { hidden.remove(col); cm.addColumn(col); }
                else if (cm.getColumnCount() > 1) { hidden.add(col); cm.removeColumn(col); }
            });
            layout.add(item);
        }
        layout.addSeparator();
        JMenuItem restore = new JMenuItem(I18n.t("Restore default layout"));
        restore.setFont(Ui.PLAIN);
        restore.addActionListener(e -> restoreDefault(table));
        layout.add(restore);
        m.add(layout);
        if (rows == null) return m;

        JMenuItem custom = new JMenuItem(I18n.t("Add custom column"));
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
        ScriptKind kind = rows.kind();
        JTextField name = Ui.field("");
        JTextArea script = new JTextArea(firstScript(kind), 6, 48);
        JPanel form = dialogForm(t, kind, name, script);

        int ok = JOptionPane.showConfirmDialog(t, form, I18n.t("Add custom column"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (ok != JOptionPane.OK_OPTION || name.getText().isBlank()) return;
        String title = name.getText().strip();
        String source = script.getText();

        ScriptCompiler compiler = ScriptCompiler.shared();
        if (!compiler.available()) {
            JOptionPane.showMessageDialog(t, I18n.t("No Java compiler is available in this runtime."),
                    I18n.t("Add custom column"), JOptionPane.ERROR_MESSAGE);
            return;
        }
        Compiled<?> made = compiler.compile(kind, source);
        if (!made.ok()) {
            JOptionPane.showMessageDialog(t, String.join("\n", made.errors()),
                    I18n.t("Add custom column"), JOptionPane.ERROR_MESSAGE);
            return;
        }

        add(t, rows, title, source, made.fn());
    }

    /** The Add custom column form: the name, the script with the signature it is the body of, and the library links. */
    static JPanel dialogForm(JTable t, ScriptKind kind, JTextField name, JTextArea script) {
        script.setFont(Ui.MONO);
        JPanel links = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 14, 0));
        links.setOpaque(false);
        links.add(CustomScopePanel.link("Select from library", () -> {
            JPopupMenu m = libraryMenu(kind, (n, text) -> {
                script.setText(text);
                script.setCaretPosition(0);
                if (name.getText().isBlank()) name.setText(n);
            });
            m.show(links, 0, links.getHeight());
        }));
        links.add(CustomScopePanel.link("Save to library", () -> saveToLibrary(t, kind, name.getText(), script.getText())));
        JPanel form = new JPanel(new BorderLayout(0, 6));
        form.add(Ui.form(I18n.t("Column name:"), name), BorderLayout.NORTH);
        form.add(Ui.vbox(Ui.label("Script (" + kind.signature + "):"),
                Ui.scroll(script)), BorderLayout.CENTER);
        form.add(links, BorderLayout.SOUTH);
        return form;
    }

    /** The column scripts of this kind in the script library, each loading into the dialog when picked. */
    static JPopupMenu libraryMenu(ScriptKind kind, java.util.function.BiConsumer<String, String> load) {
        JPopupMenu m = new JPopupMenu();
        java.util.Map<String, String> saved = new ScriptLibrary(kind.dir(ScriptKind.root())).scripts();
        if (saved.isEmpty()) {
            JMenuItem none = new JMenuItem("No " + kind.label.toLowerCase(java.util.Locale.ROOT) + " scripts in the library");
            none.setFont(Ui.PLAIN);
            none.setEnabled(false);
            m.add(none);
        }
        for (var e : saved.entrySet()) {
            JMenuItem item = new JMenuItem(e.getKey());
            item.setFont(Ui.PLAIN);
            item.addActionListener(x -> load.accept(e.getKey(), e.getValue()));
            m.add(item);
        }
        return m;
    }

    /** Write a column's script into the library, under the column's name, so Extensions > Script library lists it. */
    static java.nio.file.Path saveToLibrary(java.awt.Component parent, ScriptKind kind, String columnName, String source) {
        String n = columnName == null ? "" : columnName.strip();
        if (n.isEmpty()) {
            n = JOptionPane.showInputDialog(parent, I18n.t("Name for this script:"), I18n.t("Save to library"), JOptionPane.PLAIN_MESSAGE);
            if (n == null || n.isBlank()) return null;
            n = n.strip();
        }
        java.nio.file.Path file = kind.dir(ScriptKind.root()).resolve(n.replaceAll("[^A-Za-z0-9 _.-]", "_") + ".java");
        try {
            java.nio.file.Files.createDirectories(file.getParent());
            if (java.nio.file.Files.exists(file) && JOptionPane.showConfirmDialog(parent,
                    I18n.t("A script with this name is already in the library. Replace it?"), I18n.t("Save to library"),
                    JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return null;
            java.nio.file.Files.writeString(file, source);
            return file;
        } catch (java.io.IOException e) {
            JOptionPane.showMessageDialog(parent, I18n.t("Could not save to the library: {0}", e.getMessage()),
                    I18n.t("Save to library"), JOptionPane.ERROR_MESSAGE);
            return null;
        }
    }

    /**
     * Add a compiled custom column to a table. Shared by the dialog and by
     * project restore, so both go through exactly one path for wrapping the
     * model and adding the view column.
     */
    public static void add(JTable t, ColumnRows rows, String title, String source, Object fn) {
        CustomColumnModel model = wrap(t, rows);
        List<? extends RowSorter.SortKey> keys = sortKeys(t);
        int index = model.add(title, source, fn);
        keepSort(t, keys);
        showColumn(t, title, index);
    }

    /** Add a column whose script is kept but was not allowed to run (e.g. from another project). */
    public static void addInactive(JTable t, ColumnRows rows, String title, String source) {
        CustomColumnModel model = wrap(t, rows);
        List<? extends RowSorter.SortKey> keys = sortKeys(t);
        int index = model.addInactive(title, source);
        keepSort(t, keys);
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

    /**
     * The table's custom columns for saving with the project. Only a script
     * that actually ran here is pinned: a column kept from someone else's
     * project stays in the file but cannot gain the right to run just because
     * the project was saved again.
     */
    public static CustomColumnState save(JTable t, osertsuite.core.Settings settings) {
        new CustomColumnState(runnableDefinitions(t)).pin(settings);
        return new CustomColumnState(definitions(t));
    }

    /**
     * Put a project's columns back on this table, in place of the ones it has,
     * running only scripts this installation pinned. Returns how many were kept
     * but not run.
     */
    public static int restore(JTable t, ColumnRows rows, CustomColumnState saved, osertsuite.core.Settings settings) {
        clear(t);
        if (saved == null || saved.isEmpty()) return 0;
        ScriptCompiler compiler = ScriptCompiler.shared();
        int held = 0;
        for (CustomColumnState.Def d : saved.columns()) {
            boolean allowed = saved.mayRun(d.source(), settings);
            Compiled<?> made = allowed && compiler.available() ? compiler.compile(rows.kind(), d.source()) : null;
            if (made != null && made.ok()) add(t, rows, d.name(), d.source(), made.fn());
            else { addInactive(t, rows, d.name(), d.source()); held++; }
        }
        return held;
    }

    /** The note for columns that were kept but not run, or null when there were none. */
    public static String heldNote(int held) {
        if (held <= 0) return null;
        return held + " custom column" + (held == 1 ? " was" : "s were")
                + " kept but not run: the project was saved on another installation. Open each column's script and re-add it here to run it.";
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
        List<? extends RowSorter.SortKey> keys = sortKeys(t);
        t.setModel(c.base());
        follow(t, c.base(), keys);
    }

    private static CustomColumnModel wrap(JTable t, ColumnRows rows) {
        TableModel base = t.getModel();
        if (base instanceof CustomColumnModel c) return c;
        CustomColumnModel model = new CustomColumnModel(base, rows);
        // The existing columns keep their model indices and widths when the model is wrapped.
        t.setAutoCreateColumnsFromModel(false);
        List<? extends RowSorter.SortKey> keys = sortKeys(t);
        t.setModel(model);
        follow(t, model, keys);
        return model;
    }

    /**
     * Point the table's own sorter at its new model. JTable keeps the sorter it
     * was given when the model changes, and that sorter still knows only the old
     * model's columns, so sorting by a custom column would fail. The same sorter
     * is kept, with its row filter and comparators, so the tool that made it can
     * go on using it.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void follow(JTable t, TableModel model, List<? extends RowSorter.SortKey> keys) {
        if (t.getRowSorter() instanceof javax.swing.table.TableRowSorter trs && trs.getModel() != model) {
            trs.setModel(model);
        }
        keepSort(t, keys);
    }

    private static List<? extends RowSorter.SortKey> sortKeys(JTable t) {
        RowSorter<?> rs = t.getRowSorter();
        return rs == null ? List.of() : new ArrayList<>(rs.getSortKeys());
    }

    /** Put the sort back after the model's columns changed, when its columns are still there. */
    private static void keepSort(JTable t, List<? extends RowSorter.SortKey> keys) {
        RowSorter<?> rs = t.getRowSorter();
        if (rs == null || keys.isEmpty()) return;
        int n = t.getModel().getColumnCount();
        for (RowSorter.SortKey k : keys) if (k.getColumn() >= n) return;
        rs.setSortKeys(keys);
    }

    private static void showColumn(JTable t, String title, int index) {
        TableColumn col = new TableColumn(index);
        col.setHeaderValue(title);
        col.setIdentifier("custom:" + title);
        t.getColumnModel().addColumn(col);
    }
}
