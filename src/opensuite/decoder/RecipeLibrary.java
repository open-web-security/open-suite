package opensuite.decoder;

import opensuite.ui.Glyphs;
import opensuite.ui.NoticeDialog;
import opensuite.ui.Theme;
import opensuite.ui.Ui;
import opensuite.ui.Unbuilt;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The Decoder's Library pane: the saved recipes in a table (name, type, steps), with Use to run the one picked on the data in the
 * first pane, and buttons to save this chain's steps, rename, copy as text, add one copied as text, and delete. A recipe added from
 * the clipboard is only listed: it runs when Use is pressed, once its steps can be seen.
 */
final class RecipeLibrary extends JPanel {
    static final String TYPE = "Saved recipe";
    static final String ATTACK_TEMPLATES_NOT_YET = "Attack templates: not yet implemented (" + Unbuilt.DECODER_ATTACK_TEMPLATES.code() + ")";

    private RecipeBook book;
    private final Supplier<Recipe> chain;
    private final Consumer<Recipe> use;
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JTextField search = Ui.field("");
    private final JLabel said = Ui.label(" ");
    final JButton useButton = Ui.button("Use", "Run the selected recipe on the data in the first pane");
    final JButton save = Glyphs.button(Glyphs.save(16, Theme.ICON), "Save the steps of this chain as a recipe", this::saveChain);
    final JButton rename = Glyphs.button(Glyphs.pencil(), "Rename", this::renameSelected);
    final JButton copy = Glyphs.button(Glyphs.copy(), "Copy the recipe as one line of text, to send to someone", this::copySelected);
    final JButton paste = Glyphs.button(Glyphs.clipboard(16, Theme.ICON), "Add a recipe copied as text", this::pasteRecipe);
    final JButton delete = Glyphs.button(Glyphs.trash(), "Delete", this::deleteSelected);
    private String problem = "";

    RecipeLibrary(Supplier<Recipe> chain, Consumer<Recipe> use) {
        super(new BorderLayout(0, 8));
        this.chain = chain;
        this.use = use;
        setOpaque(false);
        setBorder(Ui.pad(8, 10, 10, 10));

        useButton.addActionListener(e -> useSelected());
        JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        tools.setOpaque(false);
        tools.add(useButton);
        for (JButton b : new JButton[] { save, rename, copy, paste, delete }) tools.add(b);

        JLabel filter = Ui.label("Filter");
        filter.setIcon(Glyphs.funnel(14, Theme.ICON));
        JToggleButton saved = Ui.chip("Saved recipes", true, on -> { });
        JToggleButton templates = Ui.chip("Attack templates", false, on -> { });
        templates.setEnabled(false);
        templates.setToolTipText(ATTACK_TEMPLATES_NOT_YET);
        search.putClientProperty("JTextField.placeholderText", "Search");
        search.setColumns(1);
        search.setPreferredSize(new java.awt.Dimension(Ui.em(110), search.getPreferredSize().height));
        search.setMinimumSize(new java.awt.Dimension(Ui.em(60), search.getPreferredSize().height));
        search.setMaximumSize(new java.awt.Dimension(Ui.em(150), search.getPreferredSize().height));
        Ui.onEdit(search, this::refresh);
        JPanel filterRow = new JPanel();
        filterRow.setLayout(new javax.swing.BoxLayout(filterRow, javax.swing.BoxLayout.X_AXIS));
        filterRow.setOpaque(false);
        filterRow.add(filter);
        filterRow.add(javax.swing.Box.createHorizontalStrut(6));
        filterRow.add(saved);
        filterRow.add(javax.swing.Box.createHorizontalStrut(6));
        filterRow.add(templates);
        filterRow.add(javax.swing.Box.createHorizontalGlue());
        filterRow.add(javax.swing.Box.createHorizontalStrut(6));
        filterRow.add(search);

        JPanel top = new JPanel(new BorderLayout(0, 8));
        top.setOpaque(false);
        top.add(tools, BorderLayout.NORTH);
        top.add(filterRow, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);

        Ui.styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getSelectionModel().addListSelectionListener(e -> enableButtons());
        Ui.distributeWidths(table, 150, 100, 200);
        add(Ui.scroll(table), BorderLayout.CENTER);
        said.setForeground(Ui.ERROR_RED);
        add(said, BorderLayout.SOUTH);
        enableButtons();
    }

    void setBook(RecipeBook book) { this.book = book; refresh(); }

    String problem() { return problem; }

    void say(String message) {
        problem = message;
        said.setText(message.isEmpty() ? " " : message);
    }

    /** The recipes shown, after the search. */
    List<String> shown() {
        List<String> out = new ArrayList<>();
        for (Recipe r : model.rows) out.add(r.name());
        return out;
    }

    void select(String name) {
        for (int i = 0; i < model.rows.size(); i++) if (model.rows.get(i).name().equalsIgnoreCase(name)) table.setRowSelectionInterval(i, i);
    }

    void refresh() {
        String keep = selected() == null ? null : selected().name();
        model.rows.clear();
        if (book != null) {
            String q = search.getText().strip().toLowerCase(Locale.ROOT);
            for (String n : book.names()) {
                Recipe r = book.find(n);
                if (r != null && (q.isEmpty() || n.toLowerCase(Locale.ROOT).contains(q) || steps(r).toLowerCase(Locale.ROOT).contains(q))) model.rows.add(r);
            }
        }
        model.fireTableDataChanged();
        if (keep != null) select(keep);
        enableButtons();
    }

    /** A recipe's steps as the table shows them. */
    static String steps(Recipe r) {
        StringBuilder sb = new StringBuilder();
        for (Recipe.Step s : r.steps()) {
            if (sb.length() > 0) sb.append(" → ");
            String shown = Transforms.CRYPTO.equals(s.kind()) ? null : Transforms.canonical(s.kind(), s.name());
            sb.append(shown != null ? shown : s.name()).append(Transforms.CRYPTO.equals(s.kind()) ? "" : " " + s.kind());
        }
        return sb.toString();
    }

    private Recipe selected() {
        int row = table.getSelectedRow();
        return row < 0 || row >= model.rows.size() ? null : model.rows.get(table.convertRowIndexToModel(row));
    }

    private void enableButtons() {
        boolean one = selected() != null;
        for (JButton b : new JButton[] { useButton, rename, copy, delete }) b.setEnabled(one);
    }

    void useSelected() {
        Recipe r = selected();
        if (r != null) use.accept(r);
    }

    /** Save this chain's steps under a new name, and start editing that name. */
    void saveChain() {
        Recipe r = chain.get();
        if (r.steps().isEmpty()) { say("apply an operation first, then save the chain"); return; }
        if (book == null) return;
        String name = freeName();
        book.save(new Recipe(name, r.steps()));
        say("");
        search.setText("");
        refresh();
        select(name);
        renameSelected();
    }

    private String freeName() {
        for (int i = 1; ; i++) if (book.find("Recipe " + i) == null) return "Recipe " + i;
    }

    void renameSelected() {
        int row = table.getSelectedRow();
        if (row < 0) return;
        if (table.editCellAt(row, 0)) {
            table.getEditorComponent().requestFocusInWindow();
            if (table.getEditorComponent() instanceof JTextField f) f.selectAll();
        }
    }

    /** Rename a recipe; a blank, overlong or taken name is refused and said so. */
    boolean rename(String from, String to) {
        String name = to == null ? "" : to.strip();
        if (name.equalsIgnoreCase(from) && name.equals(from)) return true;
        if (name.isEmpty() || name.length() > Recipe.MOST_NAME) { say("a recipe needs a name of 1 to " + Recipe.MOST_NAME + " characters"); return false; }
        if (!name.equalsIgnoreCase(from) && book.find(name) != null) { say("there is already a recipe called " + name); return false; }
        book.rename(from, name);
        say("");
        refresh();
        select(name);
        return true;
    }

    void copySelected() {
        Recipe r = selected();
        if (r == null) return;
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(r.withoutKeys().text()), null);
            say("");
        } catch (IllegalStateException | java.awt.HeadlessException ex) { say("the clipboard is not available"); }
    }

    void pasteRecipe() {
        String text;
        try {
            text = (String) Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
        } catch (Exception ex) { say("there is no text on the clipboard"); return; }
        add(text);
    }

    /** Add a recipe given as text to the list, without running it. */
    void add(String text) {
        if (book == null) return;
        try {
            Recipe r = Recipe.parse(text == null ? "" : text.strip());
            book.save(r);
            say("");
            search.setText("");
            refresh();
            select(r.name());
        } catch (Transforms.Failure | IllegalArgumentException f) { say(String.valueOf(f.getMessage())); }
    }

    void deleteSelected() {
        Recipe r = selected();
        if (r == null) return;
        NoticeDialog.Answer a = NoticeDialog.ask(this, NoticeDialog.Kind.ERROR, "Delete recipe",
                "Delete the recipe \"" + r.name() + "\"? This cannot be undone.", null, null, null, 0, "Keep", "Delete");
        if (a.button() == 1) { book.remove(r.name()); refresh(); }
    }

    /** Delete without asking, for the tests. */
    void deleteNow(String name) { book.remove(name); refresh(); }

    JTable table() { return table; }

    JTextField searchField() { return search; }

    private final class Model extends AbstractTableModel {
        final List<Recipe> rows = new ArrayList<>();
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return 3; }
        @Override public String getColumnName(int c) { return new String[] { "Name", "Type", "Steps" }[c]; }
        @Override public Object getValueAt(int r, int c) {
            Recipe x = rows.get(r);
            return c == 0 ? x.name() : c == 1 ? TYPE : steps(x);
        }
        @Override public boolean isCellEditable(int r, int c) { return c == 0; }
        @Override public void setValueAt(Object v, int r, int c) {
            if (c == 0 && r < rows.size()) {
                String from = rows.get(r).name();
                javax.swing.SwingUtilities.invokeLater(() -> rename(from, String.valueOf(v)));
            }
        }
    }

}
