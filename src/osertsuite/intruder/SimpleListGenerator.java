package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.SystemClipboard;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;

/** A hand-built list of payload strings. */
class SimpleListGenerator extends AbstractGenerator {

    private final DefaultTableModel model =
            new DefaultTableModel(new Object[]{"item"}, 0) {
                @Override public boolean isCellEditable(int r, int c) { return false; }
            };
    private final JTable table = new JTable(model);
    private final JTextField entry = Ui.field("");
    private final JLabel countLabel = Ui.label(I18n.t("0 items"));
    private final JPanel panel;

    SimpleListGenerator() {
        Ui.styleTable(table);
        Ui.setWidths(table, 300);
        JScrollPane sp = Ui.scroll(table);
        sp.setPreferredSize(new Dimension(200, 150));

        JButton add    = Ui.button(I18n.t("Add"));
        JButton load   = Ui.button(I18n.t("Load..."), I18n.t("Load payloads from a file"));
        JButton paste  = Ui.button(I18n.t("Paste"));
        JButton delete = Ui.button(I18n.t("Remove"));
        JButton clear  = Ui.button(I18n.t("Clear"));
        JButton dedupe = Ui.button(I18n.t("Deduplicate"), I18n.t("Remove duplicate items, keeping the first occurrence of each"));

        entry.putClientProperty("JTextField.placeholderText", I18n.t("Enter a new item"));
        entry.putClientProperty(Ui.ITALIC_PLACEHOLDER, Boolean.TRUE);
        add.addActionListener(e -> addEntry());
        entry.addActionListener(e -> addEntry());
        load.addActionListener(e -> load());
        paste.addActionListener(e -> paste());
        delete.addActionListener(e -> deleteSelected());
        clear.addActionListener(e -> { model.setRowCount(0); changed(); });
        dedupe.addActionListener(e -> deduplicate());

        // The button column to the left of a plain list
        // (no header), then Add with its entry field across the row, and the
        // built-in list chooser across the full width under that.
        table.setTableHeader(null);
        JPanel buttons = Ui.buttonColumn(paste, load, delete, clear, dedupe);
        // List names are shown as written: "a-z", "3 letter words", the user's own file names.
        final java.util.List<ListChoices.Choice> offered = new java.util.ArrayList<>();
        JComboBox<String> fromList = Ui.comboAsWritten(new String[]{ListChoices.FIRST_ROW});
        fromList.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> l, Object v, int i, boolean sel, boolean focus) {
                super.getListCellRendererComponent(l, v, i, sel, focus);
                String text = v == null ? "" : String.valueOf(v);
                if (ListChoices.FIRST_ROW.equals(text)) {
                    setText(osertsuite.i18n.I18n.t(ListChoices.FIRST_ROW));
                } else if (i > 0 && i < offered.size() && !offered.get(i).adds() && ListChoices.SQL_HEADER.equals(text)) {
                    setText(osertsuite.i18n.I18n.t("SQL injection detection"));
                } else {
                    setText(text);
                }
                setFont(Ui.PLAIN);
                return this;
            }
        });
        // The lists on offer are the built-in ones, or the text files of the directory chosen under
        // Settings > Tools > Intruder, then the SQL injection lists; made each time the list opens.
        fromList.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
            @Override public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
                offered.clear();
                offered.addAll(ListChoices.offered(customLists.get(), osertsuite.intruder.sqli.SqlCatalogue.standard()));
                DefaultComboBoxModel<String> m = new DefaultComboBoxModel<>();
                for (ListChoices.Choice c : offered) m.addElement(c.name());
                fromList.setModel(m);
            }
            @Override public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) { }
            @Override public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) { }
        });
        fromList.addActionListener(e -> {
            int i = fromList.getSelectedIndex();
            if (i <= 0) return;
            if (i < offered.size() && offered.get(i).adds()) {
                try { choose(offered.get(i), Integer.MAX_VALUE); }
                catch (java.io.UncheckedIOException ex) {
                    JOptionPane.showMessageDialog(fromList, I18n.t("Could not read {0}: {1}", offered.get(i).name(), ex.getCause().getMessage()),
                            I18n.t("Add from list"), JOptionPane.ERROR_MESSAGE);
                }
            }
            fromList.setSelectedIndex(0);
        });

        // Add sits under the button column at the same width, so the entry
        // field starts exactly where the list does.
        int colWidth = buttons.getPreferredSize().width;
        add.setPreferredSize(new Dimension(colWidth, add.getPreferredSize().height));
        JPanel addRow = new JPanel(new BorderLayout(5, 0));
        addRow.setOpaque(false);
        addRow.add(add, BorderLayout.WEST);
        addRow.add(entry, BorderLayout.CENTER);

        JPanel upper = new JPanel(new BorderLayout(5, 0));
        upper.setOpaque(false);
        upper.add(buttons, BorderLayout.WEST);
        upper.add(sp, BorderLayout.CENTER);

        JPanel lower = new JPanel(new BorderLayout(0, 0));
        lower.setOpaque(false);
        lower.setBorder(Ui.pad(5, 0, 15, 0));
        lower.add(addRow, BorderLayout.NORTH);
        JPanel listWrap = new JPanel(new BorderLayout());
        listWrap.setOpaque(false);
        listWrap.setBorder(Ui.pad(5, 0, 0, 0));
        listWrap.add(fromList, BorderLayout.CENTER);
        lower.add(listWrap, BorderLayout.SOUTH);

        panel = new JPanel(new BorderLayout());
        panel.setOpaque(false);
        panel.add(upper, BorderLayout.CENTER);
        panel.add(lower, BorderLayout.SOUTH);
    }

    /** The directory of custom payload lists, or null for the built-in ones; set by the Intruder tool. */
    static volatile java.util.function.Supplier<java.io.File> customLists = () -> null;

    /** Add the first {@code limit} payloads of a chosen list (the most likely first, for a SQL injection list), leaving out what the table has already. */
    void choose(ListChoices.Choice c, int limit) {
        if (!c.adds()) return;
        java.util.Set<String> have = new java.util.HashSet<>();
        for (int r = 0; r < model.getRowCount(); r++) have.add(String.valueOf(model.getValueAt(r, 0)));
        int skipped = 0;
        java.util.List<String> fresh = new java.util.ArrayList<>();
        for (String item : c.items().apply(limit)) {
            if (have.add(item)) fresh.add(item); else skipped++;
        }
        addRows(fresh);
        changed();
        if (skipped > 0) countLabel.setText(I18n.t("{0} items, {1} already in the list", model.getRowCount(), skipped));
        if (c.note() != null) countLabel.setText(I18n.t("{0}. {1}", countLabel.getText(), c.note()));
    }

    /** Add rows in one go: a list of thousands of items tells the table once, not once for each. */
    private void addRows(java.util.List<String> items) {
        if (items.isEmpty()) return;
        int first = model.getRowCount();
        for (String item : items) {
            java.util.Vector<Object> row = new java.util.Vector<>(1);
            row.add(item);
            model.getDataVector().add(row);
        }
        model.fireTableRowsInserted(first, first + items.size() - 1);
    }

    /** Drop repeated items, keeping the first of each. */
    private void deduplicate() {
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        for (int r = 0; r < model.getRowCount(); r++) seen.add(String.valueOf(model.getValueAt(r, 0)));
        model.setRowCount(0);
        addRows(new java.util.ArrayList<>(seen));
        changed();
    }

    private void addEntry() {
        String t = entry.getText();
        if (t.isEmpty()) return;
        model.addRow(new Object[]{t});
        entry.setText("");
        changed();
    }

    private void deleteSelected() {
        int[] rows = table.getSelectedRows();
        for (int i = rows.length - 1; i >= 0; i--) model.removeRow(rows[i]);
        changed();
    }

    private void load() {
        JFileChooser fc = new osertsuite.ui.FileChooser();
        if (fc.showOpenDialog(panel) != JFileChooser.APPROVE_OPTION) return;
        try (BufferedReader r = new BufferedReader(new FileReader(fc.getSelectedFile()))) {
            String line;
            java.util.List<String> lines = new java.util.ArrayList<>();
            while ((line = r.readLine()) != null) lines.add(line);
            addRows(lines);
            changed();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(panel, I18n.t("Could not read file: {0}", ex.getMessage()));
        }
    }

    private void paste() {
        String data = SystemClipboard.text();
        if (data == null) return;
        for (String line : data.split("\r\n|\r|\n")) model.addRow(new Object[]{line});
        changed();
    }

    private void changed() {
        countLabel.setText(I18n.t("{0} items", model.getRowCount()));
        fire();
    }

    @Override public String label() { return " simple list"; }
    @Override public String description() { return "A plain list of strings, each used as a payload."; }
    @Override public JComponent config() { return panel; }

    @Override public List<String> generate() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < model.getRowCount() && out.size() < CAP; i++) {
            out.add(String.valueOf(model.getValueAt(i, 0)));
        }
        return out;
    }

    @Override public int count() { return model.getRowCount(); }
}
