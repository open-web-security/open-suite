package osertsuite.proxy;


import osertsuite.i18n.I18n;
import osertsuite.core.*;
import osertsuite.ui.Glyphs;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.Color;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Right-click actions for a history table, in order: scope,
 * scanning, send-to for each tool, record an issue, open in browser,
 * engagement tools, notes and highlight, delete and clear, copy, save, site
 * map, documentation.
 */
public class HistoryContextMenu {

    private SuiteContext ctx;
    private final JTable table;
    private final HistoryModel model;                               // null: a non-history table, driven by the resolver below
    private final java.util.function.IntFunction<LogEntry> resolver;
    private final java.util.function.Consumer<LogEntry> remover;    // null: no delete action

    public HistoryContextMenu(SuiteContext ctx, JTable table, HistoryModel model) {
        this.ctx = ctx;
        this.table = table;
        this.model = model;
        this.resolver = model::at;
        this.remover = model::remove;
    }

    /**
     * For any table of entries that is not the proxy history model: a
     * row-to-entry resolver and a remover (or null for no delete). The actions
     * that only make sense against the whole history model (clear, new history
     * window) are left off in this mode.
     */
    public HistoryContextMenu(SuiteContext ctx, JTable table,
                              java.util.function.IntFunction<LogEntry> resolver,
                              java.util.function.Consumer<LogEntry> remover) {
        this.ctx = ctx;
        this.table = table;
        this.model = null;
        this.resolver = resolver;
        this.remover = remover;
    }

    /** Repaint after a per-entry change, through the model when there is one. */
    private void refresh() {
        if (model != null) model.fireTableDataChanged(); else table.repaint();
    }

    /**
     * Give the menu the suite it acts on, for a table that was built before there was one: until then a right click shows
     * nothing, since every item of the menu needs it.
     */
    public HistoryContextMenu setContext(SuiteContext ctx) { this.ctx = ctx; return this; }

    public void install() {
        // A highlighted entry's row shows its colour.
        osertsuite.ui.RowTint.install(table, row -> {
            LogEntry e = resolver.apply(row);
            return e == null ? null : Theme.highlight(e.highlight());
        });
        // Hotkeys reach this menu's items through the table.
        table.putClientProperty(osertsuite.ui.Hotkeys.MENU, (java.util.function.Supplier<JPopupMenu>) this::build);
        table.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e)  { maybe(e); }
            @Override public void mouseReleased(MouseEvent e) { maybe(e); }
            private void maybe(MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                int row = table.rowAtPoint(e.getPoint());
                if (row >= 0 && !table.isRowSelected(row)) table.setRowSelectionInterval(row, row);
                build().show(table, e.getX(), e.getY());
            }
        });
    }

    private List<LogEntry> selected() {
        List<LogEntry> out = new ArrayList<>();
        for (int r : table.getSelectedRows()) {
            LogEntry e = resolver.apply(table.convertRowIndexToModel(r));
            if (e != null) out.add(e);
        }
        return out;
    }

    private JPopupMenu build() {
        JPopupMenu menu = new JPopupMenu();
        List<LogEntry> sel = selected();
        if (sel.isEmpty() || ctx == null) return menu;
        LogEntry first = sel.get(0);
        boolean single = sel.size() == 1;
        String path = first.request() == null ? "/" : first.request().path();

        // The heading is the item's URL in bold black, on the rows' text edge; it is not a row and does not light up.
        JLabel title = new JLabel(Ui.truncate(first.url(), 60));
        title.setFont(Ui.BOLD);
        title.setForeground(Theme.TEXT);
        title.setBorder(Ui.pad(3, 29, 3, 10));
        // Aligned as the rows are, so the menu is as wide as its widest row and no wider.
        title.setAlignmentX(java.awt.Component.CENTER_ALIGNMENT);
        title.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, title.getPreferredSize().height));
        menu.add(title);
        menu.addSeparator();

        // In order, with the groups and marks.
        boolean inScope = single && ctx.scope().isInScope(first);
        if (inScope) {
            addK(menu, "Remove from scope", null, () -> {
                ctx.scope().removeUrl(first.service(), path, false);
                ctx.scopeChanged();
            });
        } else {
            addK(menu, single ? "Add to scope" : "Add selection to scope", null, () -> {
                for (LogEntry e : sel) ctx.scope().includeUrl(e.service(), e.request() == null ? "/" : e.request().path(), false);
                ctx.scopeChanged();
            }, Glyphs.plusRing(17, Theme.TEXT));
        }

        menu.addSeparator();
        // Scanning: the live passive audit covers passive; an active scan of the item goes to the dashboard.
        addK(menu, "Scan", null, () -> scan(sel, true));
        addK(menu, "Passive scan selected message", null, () -> scan(sel, false));
        addK(menu, "Active scan selected message", null, () -> scan(sel, true));

        menu.addSeparator();
        // The tools sent to from here, in order.
        List<String> sinks = ctx.sinkNames();
        for (String tool : List.of("intruder", "repeater", "sequencer", "comparer", "decoder", "organizer")) {
            if (!sinks.contains(tool)) continue;
            String cap = capitalise(tool);
            String label = "Send to " + cap;
            String hk = switch (tool) { case "intruder" -> "Ctrl+I"; case "repeater" -> "Ctrl+R"; case "organizer" -> "Ctrl+O"; default -> null; };
            if (ctx.sinkTakesSingleItem(tool)) {
                if (first.request() != null) addK(menu, label + " (request)", I18n.t("Send to {0} (request)", cap), hk, () -> ctx.sendTo(tool, first.service(), first.request().copy(), null, null), null);
                if (first.response() != null) addK(menu, label + " (response)", I18n.t("Send to {0} (response)", cap), null, () -> ctx.sendTo(tool, first.service(), null, first.response().copy(), null), null);
            } else {
                addK(menu, label, I18n.t("Send to {0}", cap), hk, () -> { for (LogEntry e : sel) ctx.sendTo(tool, e.service(),
                        e.request() == null ? null : e.request().copy(), e.response() == null ? null : e.response().copy(), null, e.durationMillis()); }, null);
            }
        }

        menu.addSeparator();
        JMenu record = sub("Record an issue");
        addK(record, "Create a new issue", null, () -> newIssue(first));
        addK(record, "Add to existing issue", null, () -> addToIssue(first));
        menu.add(record);

        menu.addSeparator();
        browserRows(menu, first);

        menu.addSeparator();
        JMenu extensions = osertsuite.ui.ExtensionMenus.menu(ctx, osertsuite.core.ExtensionHooks.MenuContext.ofItems("proxy", sel));
        if (extensions != null) menu.add(extensions);
        JMenu eng = sub("Engagement tools");
        for (String t : sinks) if (isEngagement(t)) {
            String label = osertsuite.ui.Engagement.label(t);
            addK(eng, label, null, () -> ctx.sendTo(t, first.service(), first.request() == null ? null : first.request().copy(),
                    first.response() == null ? null : first.response().copy(), null));
        }
        addK(eng, "Schedule task", null, () -> JOptionPane.showMessageDialog(table, I18n.t("Scheduled tasks are configured under Settings > Tasks > Schedule tasks."), I18n.t("Schedule task"), JOptionPane.INFORMATION_MESSAGE));
        menu.add(eng);

        menu.addSeparator();
        addK(menu, "Add notes", null, () -> {
            String v = JOptionPane.showInputDialog(table, I18n.t("Notes:"), first.notes());
            if (v != null) { first.setNotes(v); refresh(); }
        }, Glyphs.note(17, Theme.TEXT));
        JMenu highlight = sub("Highlight");
        for (String[] c : Theme.HIGHLIGHTS) {
            JMenuItem mi = new JMenuItem(osertsuite.ui.Untrusted.text(first.service().host()));
            mi.setFont(Ui.PLAIN);
            if (!c[0].isEmpty()) { mi.setOpaque(true); mi.setBackground(Color.decode(c[0])); }
            else mi.setBorder(BorderFactory.createDashedBorder(Theme.BORDER));
            mi.addActionListener(e -> { for (LogEntry en : sel) en.setHighlight(c[1].equals("none") ? "" : c[1]); refresh(); });
            highlight.add(mi);
        }
        menu.add(highlight);

        if (remover != null) {
            menu.addSeparator();
            addK(menu, single ? "Delete item" : "Delete selected items", null, () -> { for (LogEntry e : sel) remover.accept(e); }, Glyphs.trash(17, Theme.TEXT));
        }
        if (model != null) {
            menu.addSeparator();
            addK(menu, "Clear history", null, () -> {
                if (JOptionPane.showConfirmDialog(table, I18n.t("Clear the entire history?"), I18n.t("Clear history"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION) model.clear();
            });
            menu.addSeparator();
            addK(menu, "Show new history window", null, () -> newHistoryWindow());
        }

        menu.addSeparator();
        addK(menu, single ? "Copy URL" : "Copy selected URLs", null, () -> {
            StringBuilder sb = new StringBuilder();
            for (LogEntry e : sel) sb.append(e.url()).append('\n');
            clip(sb.toString().trim());
        }, Glyphs.copy(17, Theme.TEXT));
        addK(menu, "Copy as curl command (bash)", null, () -> clip(curl(first)), Glyphs.copy(17, Theme.TEXT));
        if (first.response() != null) addK(menu, "Copy links in response", null, () -> clip(links(first)), Glyphs.copy(17, Theme.TEXT));
        addK(menu, single ? "Save item" : "Save selected items", null, () -> {
            if (single) saveItem(first);
            else osertsuite.report.Export.saveItemsDialog(table, sel);
        }, Glyphs.save(17, Theme.TEXT));
        menu.addSeparator();
        if (tail != null) { tail.accept(menu); return menu; }
        addK(menu, "Add to site map", null, () -> { for (LogEntry e : sel) ctx.siteMapChanged(e); }, Glyphs.siteMap(17, Theme.TEXT));
        menu.addSeparator();
        addK(menu, "Proxy history documentation", null, () -> osertsuite.ui.Unbuilt.openProject(table));
        return menu;
    }

    /** What ends the menu in place of the history's own last items, for a table shown somewhere else (the site map's contents). */
    private java.util.function.Consumer<JPopupMenu> tail;

    /** End the menu with these items instead of "Add to site map" and the history's documentation. */
    public HistoryContextMenu setTail(java.util.function.Consumer<JPopupMenu> tail) { this.tail = tail; return this; }

    /** The menu a right click on the selected rows brings up, for tests. */
    public JPopupMenu menuForSelection() { return build(); }

    // ---- actions ----

    /** Hand the chosen requests to the scanner: an audit of each, or a passive read of each. */
    private void scan(List<LogEntry> sel, boolean active) {
        if (!ctx.hasSink("scanner")) {
            ctx.alert("proxy", I18n.t("The scanner is not available in this window"));
            return;
        }
        for (LogEntry e : sel) {
            if (e.request() == null) continue;
            ctx.sendTo("scanner", e.service(), e.request().copy(),
                    e.response() == null ? null : e.response().copy(), active ? "active" : "passive");
        }
    }

    private void newIssue(LogEntry e) {
        JTextField title = Ui.field("");
        JComboBox<Issue.Severity> sev = Ui.combo(Issue.Severity.values());
        JComboBox<Issue.Confidence> conf = Ui.combo(Issue.Confidence.values());
        JTextArea detail = new JTextArea(5, 30);
        detail.setFont(Ui.PLAIN);
        JPanel form = Ui.vbox(Ui.form(I18n.t("Issue name:"), title, I18n.t("Severity:"), sev, I18n.t("Confidence:"), conf), Ui.label(I18n.t("Detail:")), Ui.scroll(detail));
        form.setBorder(Ui.pad(10, 10, 10, 10));
        if (JOptionPane.showConfirmDialog(table, form, I18n.t("Create a new issue"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        if (title.getText().isBlank()) return;
        Issue i = new Issue(title.getText().strip(), (Issue.Severity) sev.getSelectedItem(), (Issue.Confidence) conf.getSelectedItem(),
                e.service(), e.request() == null ? "/" : e.request().path(), "", detail.getText(), "", "", e.request(), e.response());
        ctx.addIssue(i);
    }

    private void addToIssue(LogEntry e) {
        List<Issue> issues = ctx.issues();
        if (issues.isEmpty()) { JOptionPane.showMessageDialog(table, I18n.t("No issues exist. Create a new issue instead."), I18n.t("Add to existing issue"), JOptionPane.INFORMATION_MESSAGE); return; }
        Object pick = JOptionPane.showInputDialog(table, I18n.t("Issue:"), I18n.t("Add to existing issue"), JOptionPane.PLAIN_MESSAGE, null,
                issues.stream().map(Issue::title).toArray(), issues.get(0).title());
        if (pick != null) ctx.alert("proxy", I18n.t("Added {0} as evidence to \"{1}\"", e.url(), pick));
    }

    private void openInBrowser(LogEntry e) {
        if (!osertsuite.ui.WebLinks.launch(e.url())) { clip(e.url()); JOptionPane.showMessageDialog(table, I18n.t("Could not open a browser. The URL has been copied to the clipboard."), I18n.t("Open in browser"), JOptionPane.INFORMATION_MESSAGE); }
    }

    private void newHistoryWindow() {
        JFrame f = new JFrame(I18n.t("Proxy history"));
        JTable t = new JTable(model);
        Ui.styleTable(t);
        f.setContentPane(Ui.scroll(t));
        f.setSize(1000, 600);
        f.setLocationRelativeTo(table);
        f.setVisible(true);
    }

    /** The same command as the message editors' Copy as curl, so one escaping covers every menu. */
    static String curl(LogEntry e) {
        HttpMessage r = e.request();
        if (r == null) return "";
        return osertsuite.ui.MessageActions.curl(e.service(), r);
    }

    private static String links(LogEntry e) {
        String body = new String(e.response().body(), java.nio.charset.StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)(?:href|src|action)\\s*=\\s*[\"']([^\"'#]+)").matcher(body);
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        while (m.find()) out.add(m.group(1));
        return String.join("\n", out);
    }

    /** Every entry the table shows, in its order, for saving the whole history at once. */
    List<LogEntry> allRows() {
        List<LogEntry> out = new ArrayList<>(table.getRowCount());
        for (int r = 0; r < table.getRowCount(); r++) {
            LogEntry e = resolver.apply(table.convertRowIndexToModel(r));
            if (e != null) out.add(e);
        }
        return out;
    }

    /** One item is saved as several are: as an item file, with its address, its request and its response each in their own element. */
    private void saveItem(LogEntry e) {
        osertsuite.report.Export.saveItemsDialog(table, java.util.List.of(e));
    }

    // ---- helpers ----

    private static boolean isEngagement(String t) { return osertsuite.ui.Engagement.isEngagement(t); }
    private static String capitalise(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
    /** "Open response in browser" and "Request in browser". */
    private void browserRows(JPopupMenu menu, LogEntry first) {
        if (first.response() != null) addK(menu, "Open response in browser", null,
                () -> osertsuite.ui.MessageActions.openResponseInBrowser(
                        table, ctx, first.service(), first.request(), first.response()));
        JMenu inBrowser = sub("Request in browser");
        addK(inBrowser, "In original session", null, () -> openInBrowser(first));
        addK(inBrowser, "In current browser session", null, () -> openInBrowser(first));
        menu.add(inBrowser);
        if (first.service() != null && first.request() != null) {
            // Locate: what else in the project points at this address.
            JMenu locate = sub("Locate");
            String url = first.service().url() + first.request().path();
            addK(locate, "References", null, () -> osertsuite.locator.ReferencesWindow.open(table, ctx, url));
            menu.add(locate);
        }
    }

    private static void clip(String s) { osertsuite.ui.MessageActions.clip(s); }

    private static JMenu sub(String text) {
        JMenu m = new JMenu(I18n.t(text));
        m.setFont(Ui.PLAIN);
        return m;
    }

    private JMenuItem addK(JComponent menu, String label, String hotkey, Runnable action) {
        return addK(menu, label, hotkey, action, null);
    }

    /** A row with its mark in the left margin. */
    private JMenuItem addK(JComponent menu, String label, String hotkey, Runnable action, Icon mark) {
        return addK(menu, label, I18n.t(label), hotkey, action, mark);
    }

    private JMenuItem addK(JComponent menu, String label, String shown, String hotkey, Runnable action, Icon mark) {
        JMenuItem mi = mark == null ? new JMenuItem(shown) : new osertsuite.ui.GutterMenuItem(shown, mark);
        mi.setFont(Ui.PLAIN);
        // The key shown is the one the action is bound to now, which Settings > Hotkeys can change.
        String bound = osertsuite.ui.Hotkeys.bindingOf(ctx.settings(), label);
        KeyStroke stroke = osertsuite.ui.Hotkeys.keyStroke(bound.isEmpty() && hotkey != null
                && osertsuite.ui.Hotkeys.bound(ctx.settings(), hotkey) == null ? hotkey : bound);
        if (stroke != null) mi.setAccelerator(stroke);
        mi.addActionListener(e -> action.run());
        menu.add(mi);
        return mi;
    }
}
