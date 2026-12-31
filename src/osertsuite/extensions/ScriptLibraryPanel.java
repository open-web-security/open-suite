package osertsuite.extensions;


import osertsuite.i18n.I18n;
import osertsuite.script.ScriptKind;
import osertsuite.script.ScriptLibrary;
import osertsuite.ui.Glyphs;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A library of small scripts that tools across the suite run: filters,
 * custom actions and custom scan checks. One screen manages them all: a table
 * (name, function, location, modified) with New / Import and edit, duplicate,
 * export and delete, and a script editor on the right. Scripts are files under
 * {@code ~/.osertsuite/scripts/<function>/<name>.java}, so they survive restarts
 * and can be shared.
 *
 * <p>Built for two homes: the Extensions tab's library (every function) and
 * the Custom scan checks tab (one function), by passing the function filter.
 */
public final class ScriptLibraryPanel extends JPanel {

    public record Script(String name, ScriptKind function, Path file, long modified) {}

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("HH:mm:ss dd MMM yyyy").withZone(ZoneId.systemDefault());

    private final ScriptKind only;              // null = every function
    private final List<Script> scripts = new ArrayList<>();
    private final DefaultTableModel model;
    private final JTable table;
    private boolean loading;                   // rows are being filled in: a changed tick is not the user's
    private final JPanel right = new JPanel(new BorderLayout());
    private final JTextArea editor = new JTextArea();
    private final JTextField nameField = Ui.field("");
    private final JComboBox<String> functionBox;
    private Script editing;
    private boolean editorOpen;                 // the editor is up (on a script, or on a new one), not the empty state
    private final java.util.function.BiFunction<ScriptKind, String, List<String>> checker;   // null: no Check; a null result: not for this kind
    private final LibraryExtras extras;
    private final ScriptLibrary files;          // the folder of the one kind this panel shows, or null when it shows every kind
    private final Map<Path, Cached> texts = new HashMap<>();   // each script as last read: the ticks and Run never read its file again
    private final JTextArea checkResult = Ui.note("");
    private final JButton edit, duplicate, export, delete;

    public static Path root() { return ScriptKind.root(); }

    /** The plain library: every kind, or one, with nothing added. */
    public ScriptLibraryPanel(ScriptKind only, String title, String blurb, String emptyTitle, String emptyText,
                              java.util.function.BiFunction<ScriptKind, String, List<String>> checker) {
        this(only, title, blurb, emptyTitle, emptyText, checker, null);
    }

    /**
     * @param only       restrict to one function (the Custom scan checks tab), or null for all
     * @param title      the heading
     * @param blurb      the one-paragraph description under it
     * @param emptyTitle the empty-state headline on the right
     * @param checker    the compile errors of a script's source of a kind, or null when that kind cannot be checked, for Check
     * @param kindExtras what the kind adds to the plain library, or null
     */
    ScriptLibraryPanel(ScriptKind only, String title, String blurb, String emptyTitle, String emptyText,
                       java.util.function.BiFunction<ScriptKind, String, List<String>> checker, LibraryExtras kindExtras) {
        super(new BorderLayout(0, 8));
        this.only = only;
        this.checker = checker;
        this.extras = kindExtras == null ? LibraryExtras.NONE : kindExtras;
        this.files = only == null ? null : new ScriptLibrary(only.dir(root()));
        final boolean ticks = this.extras.ticks();
        this.model = new DefaultTableModel(ticks ? new Object[]{"Enabled", "Name", "Date last modified"}
                : new Object[]{"Name", "Function", "Location", "Date last modified"}, 0) {
            @Override public boolean isCellEditable(int r, int c) { return ticks && c == 0; }
            @Override public Class<?> getColumnClass(int c) { return ticks && c == 0 ? Boolean.class : String.class; }
            @Override public void setValueAt(Object v, int r, int c) {
                super.setValueAt(v, r, c);
                if (ticks && c == 0 && !loading) ticked(r, Boolean.TRUE.equals(v));
            }
        };
        this.table = new JTable(model);
        setOpaque(false);
        setBorder(Ui.pad(10, 12, 10, 12));

        String[] fnames = new String[ScriptKind.values().length];
        for (int i = 0; i < fnames.length; i++) fnames[i] = ScriptKind.values()[i].label;
        functionBox = Ui.combo(fnames);

        // Header: heading + blurb; GitHub + help on the right.
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.add(Ui.vbox(Ui.heading(I18n.t(title)), Ui.note(I18n.t(blurb))), BorderLayout.CENTER);
        JPanel hr = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        hr.setOpaque(false);
        hr.add(Glyphs.button(Glyphs.github(18, Theme.ICON), I18n.t("Ready-to-use scripts on GitHub"), () -> osertsuite.ui.Unbuilt.openProject(this)));
        hr.add(Glyphs.button(Glyphs.help(), I18n.t("About scripts"), () -> JOptionPane.showMessageDialog(this,
                aboutText(), I18n.t("Script library"), JOptionPane.INFORMATION_MESSAGE)));
        head.add(hr, BorderLayout.EAST);
        add(head, BorderLayout.NORTH);

        // Left column: toolbar, filter bar, table.
        JButton neu = Ui.primaryButton(I18n.t("New"), I18n.t("create a script"));
        neu.setIcon(Glyphs.plusRing(14, Color.WHITE));
        JButton importB = Ui.button(I18n.t("Import"), I18n.t("Import a script file"));
        edit = Glyphs.button(Glyphs.pencil(), I18n.t("Edit"), this::editSelected);
        duplicate = Glyphs.button(Glyphs.copy(), I18n.t("Duplicate"), this::duplicateSelected);
        export = Glyphs.button(Glyphs.export(), I18n.t("Export"), this::exportSelected);
        delete = Glyphs.button(Glyphs.trash(), I18n.t("Delete"), this::deleteSelected);
        edit.getAccessibleContext().setAccessibleName("Edit script");
        duplicate.getAccessibleContext().setAccessibleName("Duplicate script");
        export.getAccessibleContext().setAccessibleName("Export script");
        delete.getAccessibleContext().setAccessibleName("Delete script");
        neu.addActionListener(e -> newScript());
        importB.addActionListener(e -> importScript());
        JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        tools.setOpaque(false);
        tools.add(neu); tools.add(importB);
        tools.add(Box.createHorizontalStrut(6));
        tools.add(edit); tools.add(duplicate); tools.add(export); tools.add(delete);

        JButton filter = Ui.filterButton();
        filter.setText(I18n.t("Filter settings: {0}", I18n.t("Showing all items")));
        JTextField search = Ui.field("");
        search.putClientProperty("JTextField.placeholderText", I18n.t("Search"));
        JButton kebab = Glyphs.menuButton(I18n.t("More"), () -> {
            JPopupMenu m = new JPopupMenu();
            JMenuItem open = new JMenuItem(I18n.t("Open scripts folder"));
            open.setFont(Ui.PLAIN);
            open.addActionListener(e -> { try { Desktop.getDesktop().open(root().toFile()); } catch (Exception ignore) { } });
            m.add(open);
            return m;
        });
        JPanel fbar = Ui.filterBar(filter, search, kebab);
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { reload(search.getText()); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { reload(search.getText()); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { reload(search.getText()); }
        });

        Ui.styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        if (extras.ticks()) {
            Ui.distributeWidths(table, 70, 260, 150);
            table.getColumnModel().getColumn(0).setMaxWidth(90);
            javax.swing.table.JTableHeader header = table.getTableHeader();
            header.addMouseMotionListener(new java.awt.event.MouseMotionAdapter() {
                @Override public void mouseMoved(java.awt.event.MouseEvent e) {
                    header.setToolTipText(header.columnAtPoint(e.getPoint()) == 0 ? extras.tickTip() : null);
                }
            });
            table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_SPACE, 0), "toggle tick");
            table.getActionMap().put("toggle tick", new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent e) { toggleSelected(); }
            });
        } else {
            Ui.distributeWidths(table, 160, 110, 160, 140);
        }
        editor.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { extras.editorChanged(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { extras.editorChanged(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { extras.editorChanged(); }
        });
        table.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) onSelect(); });
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { if (e.getClickCount() == 2) editSelected(); }
        });

        JPanel left = new JPanel(new BorderLayout(0, 6));
        left.setOpaque(false);
        left.add(Ui.vbox(tools, Box.createVerticalStrut(4), fbar), BorderLayout.NORTH);
        JScrollPane sp = Ui.scroll(table);
        sp.setPreferredSize(new Dimension(600, 10));
        left.add(sp, BorderLayout.CENTER);

        // Right: empty state or editor.
        right.setOpaque(false);
        emptyTitleText = emptyTitle;
        emptyBody = emptyText;
        showEmpty();

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setDividerSize(1);
        split.setBorder(null);
        split.setDividerLocation(610);
        add(split, BorderLayout.CENTER);
        this.extras.attach(host);
        addHierarchyListener(e -> { if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0) showingChanged(); });
        reload("");
    }

    private final String emptyTitleText, emptyBody;

    private void showEmpty() {
        right.removeAll();
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setOpaque(false);
        JLabel icon = new JLabel(Glyphs.bolt(64, Ui.ACCENT));
        icon.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel h = new JLabel(I18n.t(emptyTitleText));
        h.setFont(new Font("Dialog", Font.BOLD, 18));
        h.setAlignmentX(Component.CENTER_ALIGNMENT);
        JTextArea t = Ui.note(emptyBody);
        Ui.sizeNote(t, 420);
        t.setAlignmentX(Component.CENTER_ALIGNMENT);
        JButton learn = Ui.button(I18n.t("Learn more"));
        learn.addActionListener(e -> osertsuite.ui.Unbuilt.openProject(this));
        JButton neu = Ui.primaryButton(I18n.t("New script"), I18n.t("create a script"));
        neu.setIcon(Glyphs.plusRing(14, Color.WHITE));
        neu.addActionListener(e -> newScript());
        List<JComponent> buttons = new ArrayList<>(List.of(learn, neu));
        buttons.addAll(extras.emptyButtons());
        JPanel btns = Ui.row(buttons.toArray(new JComponent[0]));
        btns.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel gh = new JLabel(I18n.t("<html><u>View GitHub repository</u></html>"));
        gh.setFont(Ui.PLAIN);
        gh.setForeground(new Color(0x1A, 0x5F, 0xB4));
        gh.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        gh.setAlignmentX(Component.CENTER_ALIGNMENT);
        gh.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { osertsuite.ui.Unbuilt.openProject(ScriptLibraryPanel.this); }
        });
        col.add(Box.createVerticalGlue());
        col.add(icon); col.add(Box.createVerticalStrut(18));
        col.add(h); col.add(Box.createVerticalStrut(14));
        col.add(t); col.add(Box.createVerticalStrut(16));
        col.add(btns); col.add(Box.createVerticalStrut(12));
        col.add(gh);
        col.add(Box.createVerticalGlue());
        JPanel wrap = new JPanel(new GridBagLayout());
        wrap.setOpaque(false);
        wrap.add(col, new GridBagConstraints());
        right.add(wrap, BorderLayout.CENTER);
        right.revalidate();
        right.repaint();
        editing = null;
        editorOpen = false;
        enableRowActions(false);
    }

    private void showEditor(Script s, String text) {
        right.removeAll();
        editing = s;
        editorOpen = true;
        nameField.setText(s == null ? "" : s.name());
        functionBox.setSelectedItem(s == null ? (only == null ? ScriptKind.FILTER.label : only.label) : s.function().label);
        functionBox.setEnabled(only == null);
        editor.setText(text);
        editor.setFont(Ui.MONO);
        editor.setCaretPosition(0);

        JPanel form = Ui.form(I18n.t("Name"), nameField, I18n.t("Function"), functionBox);
        JLabel sig = Ui.label(ScriptKind.of(String.valueOf(functionBox.getSelectedItem())).signature);
        sig.setFont(Ui.MONO);
        sig.setForeground(Theme.MUTED);
        functionBox.addActionListener(e -> sig.setText(ScriptKind.of(String.valueOf(functionBox.getSelectedItem())).signature));
        JButton save = Ui.primaryButton(I18n.t("Save"), I18n.t("Save the script to the library"));
        JButton cancel = Ui.button(I18n.t("Cancel"));
        JButton check = Ui.button(I18n.t("Check"), I18n.t("compile the script and list its errors"));
        save.addActionListener(e -> save());
        cancel.addActionListener(e -> { onSelect(); });
        check.addActionListener(e -> checkInBackground(check));
        functionBox.addActionListener(e -> check.setEnabled(checkable()));
        check.setEnabled(checkable());
        checkResult.setText("");
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        bar.setOpaque(false);
        bar.add(check); bar.add(cancel); bar.add(save);

        JPanel top = Ui.vbox(form, Box.createVerticalStrut(4), sig);
        top.setBorder(Ui.pad(0, 0, 6, 0));
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setOpaque(false);
        p.setBorder(Ui.pad(0, 8, 0, 0));
        p.add(top, BorderLayout.NORTH);
        p.add(Ui.scroll(editor), BorderLayout.CENTER);
        JComponent footer = extras.footer();
        p.add(footer == null ? Ui.vbox(checkResult, bar) : Ui.vbox(footer, checkResult, bar), BorderLayout.SOUTH);
        right.add(p, BorderLayout.CENTER);
        right.revalidate();
        right.repaint();
        extras.opened();
    }

    private void enableRowActions(boolean on) {
        edit.setEnabled(on); duplicate.setEnabled(on); export.setEnabled(on); delete.setEnabled(on);
    }

    // ---- actions ----

    /**
     * Show the script named {@code name}: this panel's tab is brought to the
     * front, and the script is selected and opened in the editor.
     */
    public void reveal(String name) {
        showTab();
        int row = rowOf(name);
        if (row < 0) { reload(""); row = rowOf(name); }
        if (row < 0) return;
        table.setRowSelectionInterval(row, row);
        table.scrollRectToVisible(table.getCellRect(row, 0, true));
        onSelect();
    }

    static final String TRUST = "Scripts run with your permissions, and scan checks read the in-scope responses they are given. Switch on only code you trust.";

    static String aboutText() {
        return "Scripts are small Java methods that tools run at a defined point.\n"
             + "Each function has a fixed signature, which is shown in the editor.\n"
             + TRUST + "\n"
             + "Files are stored under " + root() + ".";
    }

    /** Bring this panel's tab to the front. */
    public void showTab() {
        for (Container c = getParent(), child = this; c != null; child = c, c = c.getParent()) {
            if (c instanceof JTabbedPane tabs) { tabs.setSelectedComponent(child); break; }
        }
    }

    private int rowOf(String name) {
        for (int i = 0; i < scripts.size(); i++) {
            Script s = scripts.get(i);
            if (s.name().equals(name) && (only == null || s.function() == only)) return i;
        }
        return -1;
    }

    /** Check works on custom actions, when the panel was given a checker. */
    private boolean checkable() {
        return checker != null && ScriptKind.of(String.valueOf(functionBox.getSelectedItem())).runnable();
    }

    /** The errors of a script's text, or a line saying that this kind cannot be checked. */
    private List<String> errorsOf(ScriptKind kind, String text) {
        List<String> errors = checker.apply(kind, text);
        return errors == null ? List.of("this kind of script cannot be checked here") : errors;
    }

    /** Compile the editor's text now and show the errors. */
    List<String> checkNow() {
        List<String> errors = errorsOf(ScriptKind.of(String.valueOf(functionBox.getSelectedItem())), editor.getText());
        showCheck(errors);
        return errors;
    }

    private void checkInBackground(JButton check) {
        String text = editor.getText();
        ScriptKind kind = ScriptKind.of(String.valueOf(functionBox.getSelectedItem()));
        check.setEnabled(false);
        checkResult.setText(I18n.t("checking..."));
        Thread t = new Thread(() -> {
            List<String> errors = errorsOf(kind, text);
            SwingUtilities.invokeLater(() -> { showCheck(errors); check.setEnabled(checkable()); });
        }, "osertsuite-script-check");
        t.setDaemon(true);
        t.start();
    }

    private void showCheck(List<String> errors) {
        checkResult.setForeground(errors.isEmpty() ? Theme.MUTED : Ui.ERROR_RED);
        checkResult.setText(errors.isEmpty() ? "no errors" : String.join("\n", errors));
    }

    private Script selected() {
        int r = table.getSelectedRow();
        return r < 0 || r >= scripts.size() ? null : scripts.get(r);
    }

    private void onSelect() {
        Script s = selected();
        enableRowActions(s != null);
        if (s == null) { showEmpty(); return; }
        String text = read(s.file());
        texts.put(s.file(), new Cached(s.modified(), sizeOf(s.file()), text));
        showEditor(s, text);
    }

    private void newScript() {
        ScriptKind f = only == null ? ScriptKind.FILTER : only;
        String start = extras.starter();
        showEditor(null, start != null ? start : "// " + f.signature + "\n" + template(f));
        nameField.setText("Untitled");
        nameField.selectAll();
        nameField.requestFocusInWindow();
    }

    private static String template(ScriptKind f) {
        return switch (f) {
            case FILTER -> "return true;\n";
            case CUSTOM_ACTION -> "// act on the message\n";
            case SCAN_CHECK -> "return java.util.List.of();\n";
            case TABLE_COLUMN -> "return requestResponse.response() == null ? \"\" : requestResponse.response().statusCode();\n";
            case WS_COLUMN -> "return message.payload().length() > 40 ? message.payload().substring(0, 40) : message.payload();\n";
        };
    }

    private void editSelected() { if (selected() != null) onSelect(); }

    private void save() {
        String name = nameField.getText().strip();
        if (name.isEmpty()) { JOptionPane.showMessageDialog(this, I18n.t("Enter a name for the script."), I18n.t("Save"), JOptionPane.WARNING_MESSAGE); return; }
        ScriptKind f = ScriptKind.of(String.valueOf(functionBox.getSelectedItem()));
        Path file = f.dir(root()).resolve(safe(name) + ".java");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, editor.getText());
            if (editing != null && !editing.file().equals(file)) Files.deleteIfExists(editing.file());
            texts.remove(file);
            extras.saved(safe(name), editor.getText());
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, I18n.t("Could not save: {0}", e.getMessage()), I18n.t("Save"), JOptionPane.ERROR_MESSAGE);
            return;
        }
        reload("");
        selectByFile(file);
    }

    private void duplicateSelected() {
        Script s = selected();
        if (s == null) return;
        Path copy = s.file().resolveSibling(safe(s.name()) + " copy.java");
        try { Files.copy(s.file(), copy); texts.remove(copy); } catch (IOException e) { return; }
        reload("");
        selectByFile(copy);
    }

    private void exportSelected() {
        Script s = selected();
        if (s == null) return;
        JFileChooser fc = new osertsuite.ui.FileChooser();
        fc.setSelectedFile(new java.io.File(s.file().getFileName().toString()));
        if (fc.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            try { Files.copy(s.file(), fc.getSelectedFile().toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
            catch (IOException e) { JOptionPane.showMessageDialog(this, I18n.t("Could not export: {0}", e.getMessage())); }
        }
    }

    private void deleteSelected() {
        Script s = selected();
        if (s == null) return;
        if (JOptionPane.showConfirmDialog(this, I18n.t("Delete \"{0}\"?", s.name()), I18n.t("Delete script"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        try { Files.deleteIfExists(s.file()); texts.remove(s.file()); } catch (IOException ignore) { }
        reload("");
    }

    private void importScript() {
        JFileChooser fc = new osertsuite.ui.FileChooser();
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path src = fc.getSelectedFile().toPath();
        ScriptKind f = only == null ? ScriptKind.FILTER : only;
        if (only == null) {
            String pick = (String) JOptionPane.showInputDialog(this, I18n.t("Function of the imported script:"), I18n.t("Import"),
                    JOptionPane.QUESTION_MESSAGE, null, functionBox.getModel().getSize() > 0
                            ? java.util.stream.IntStream.range(0, functionBox.getItemCount()).mapToObj(functionBox::getItemAt).toArray(String[]::new)
                            : new String[]{ScriptKind.FILTER.label}, ScriptKind.FILTER.label);
            if (pick == null) return;
            f = ScriptKind.of(pick);
        }
        String base = src.getFileName().toString().replaceAll("\\.[^.]+$", "");
        Path dst = f.dir(root()).resolve(safe(base) + ".java");
        try {
            Files.createDirectories(dst.getParent());
            Files.copy(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            texts.remove(dst);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, I18n.t("Could not import: {0}", e.getMessage()), I18n.t("Import"), JOptionPane.ERROR_MESSAGE);
            return;
        }
        reload("");
        selectByFile(dst);
    }

    private void selectByFile(Path f) {
        for (int i = 0; i < scripts.size(); i++) if (scripts.get(i).file().equals(f)) { table.setRowSelectionInterval(i, i); return; }
    }

    private static String safe(String name) { return name.replaceAll("[^A-Za-z0-9 _.-]", "_"); }

    private static String read(Path p) {
        try { return Files.readString(p); } catch (IOException e) { return ""; }
    }

    /** Re-read the library from disk. */
    public void reload(String query) {
        String q = query == null ? "" : query.strip().toLowerCase(java.util.Locale.ROOT);
        scripts.clear();
        model.setRowCount(0);
        for (ScriptKind kind : ScriptKind.values()) {
            if (only != null && kind != only) continue;
            for (ScriptLibrary.Entry e : (files != null ? files : new ScriptLibrary(kind.dir(root()))).entries()) {
                if (!q.isEmpty() && !e.name().toLowerCase(java.util.Locale.ROOT).contains(q)) continue;
                scripts.add(new Script(e.name(), kind, e.file(), e.modified()));
            }
        }
        scripts.sort((a, b) -> Long.compare(b.modified(), a.modified()));
        loading = true;
        try {
            for (Script s : scripts) {
                String when = FMT.format(Instant.ofEpochMilli(s.modified()));
                if (extras.ticks()) model.addRow(new Object[]{extras.isOn(s.name(), textOf(s)), extras.label(s.name(), textOf(s)), when});
                else model.addRow(new Object[]{s.name(), s.function().label, "Library", when});
            }
        } finally {
            loading = false;
        }
        if (q.isEmpty()) extras.listed(scripts.stream().map(Script::name).collect(java.util.stream.Collectors.toSet()));
        if (scripts.isEmpty()) showEmpty();
    }

    // ---- what the kind adds ----

    /** A script's text as last read, with the time of the file it was read from. */
    private record Cached(long modified, long size, String text) {}

    /** The script's text; the file is read only when it is not held yet or has been written since. */
    private String textOf(Script s) {
        Cached c = texts.get(s.file());
        if (c != null && c.modified() == s.modified()) return c.text();
        String text = read(s.file());
        texts.put(s.file(), new Cached(s.modified(), sizeOf(s.file()), text));
        return text;
    }

    private static long sizeOf(Path file) {
        try { return Files.size(file); } catch (IOException e) { return -1; }
    }

    private void ticked(int row, boolean on) {
        if (row < 0 || row >= scripts.size()) return;
        Script s = scripts.get(row);
        extras.setOn(s.name(), textOf(s), on);
    }

    /** Tick or untick the selected script; bound to the space bar. */
    void toggleSelected() {
        int row = table.getSelectedRow();
        if (!extras.ticks() || row < 0 || row >= scripts.size()) return;
        model.setValueAt(!Boolean.TRUE.equals(model.getValueAt(row, 0)), row, 0);
    }

    /**
     * Read the ticks and names of the rows again: a file written since (outside the editor) is noticed by its
     * time, and only then is it read; nothing else touches the disk.
     */
    void refreshRows() {
        if (!extras.ticks()) return;
        loading = true;
        try {
            for (int i = 0; i < scripts.size() && i < model.getRowCount(); i++) {
                Script s = scripts.get(i);
                try {
                    java.nio.file.attribute.BasicFileAttributes attrs = Files.readAttributes(s.file(), java.nio.file.attribute.BasicFileAttributes.class);
                    long now = attrs.lastModifiedTime().toMillis();
                    Cached held = texts.get(s.file());
                    // Written since it was read: by its time, or by its size when the time was kept (copied with the time, say).
                    if (held != null && held.size() != attrs.size()) texts.remove(s.file());
                    if (now != s.modified()) {
                        s = new Script(s.name(), s.function(), s.file(), now);
                        scripts.set(i, s);
                        if (editing != null && editing.file().equals(s.file())) editing = s;
                    }
                } catch (IOException ignored) { /* gone: the row stays until the library is listed again */ }
                String text = textOf(s);
                boolean on = extras.isOn(s.name(), text);
                if (!Boolean.valueOf(on).equals(model.getValueAt(i, 0))) model.setValueAt(on, i, 0);
                String label = extras.label(s.name(), text);
                if (!label.equals(model.getValueAt(i, 1))) model.setValueAt(label, i, 1);
            }
        } finally {
            loading = false;
        }
    }

    /** The panel was shown or hidden (its tab was selected or left, or the window was): what the kind keeps up to date follows. */
    private void showingChanged() {
        boolean on = isShowing();
        extras.showing(on);
        if (on) relist();
    }

    /**
     * Scripts made or deleted since this panel listed them (in another tab, or in the folder) are listed now,
     * so that a tick is never made on a script that is gone, nor missing for one that is there. Left alone
     * while the editor holds something that listing again would lose.
     */
    void relist() {
        if (files == null || !extras.ticks()) return;
        if (editorOpen && (editing == null || !editor.getText().equals(textOf(editing)))) return;
        java.util.Set<String> now = new java.util.HashSet<>();
        for (ScriptLibrary.Entry e : files.entries()) now.add(e.name());
        java.util.Set<String> shown = new java.util.HashSet<>();
        for (Script s : scripts) shown.add(s.name());
        if (now.equals(shown)) return;
        Script open = editing;
        reload("");
        if (open != null) selectByFile(open.file());
    }

    private final LibraryExtras.Host host = new LibraryExtras.Host() {
        @Override public Script editing() { return editing; }
        @Override public String editorText() { return editor.getText(); }
        @Override public String savedText(Script s) { return textOf(s); }
        @Override public Component component() { return ScriptLibraryPanel.this; }
        @Override public void reload() { ScriptLibraryPanel.this.reload(""); }
        @Override public void refreshRows() { ScriptLibraryPanel.this.refreshRows(); }
    };

    // What the tests look at.
    JTable table() { return table; }
    JTextArea editor() { return editor; }
}
