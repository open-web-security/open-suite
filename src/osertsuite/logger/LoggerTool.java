package osertsuite.logger;


import osertsuite.i18n.I18n;
import osertsuite.core.*;
import osertsuite.ui.*;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.List;

/**
 * Central logger: every request/response the suite performs, from any tool
 * (proxy, browser, spider, scanner, intruder, repeater), in one combined view.
 * Reads the shared message store, which every tool records to.
 */
public class LoggerTool implements ToolModule {

    private SuiteContext ctx;
    private final Model model = new Model();
    private JTable table;
    private MessageEditor reqView, respView;
    private osertsuite.ui.MessagePair pair;
    private String filter = "";
    /** The view filter: what of the log is shown. Nothing is hidden until the user says so. */
    private final osertsuite.proxy.HistoryFilter viewFilter = osertsuite.proxy.HistoryFilter.everything();

    @Override public String name() { return "logger"; }

    private volatile boolean loggingOn = true;
    private final JLabel viewFilterLabel = Ui.label(I18n.t("View filter: showing all items"));

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        ctx.store().addListener(new MessageStore.Listener() {
            // A scan sends thousands of requests a minute, and as many old ones leave the record: each is queued and the
            // table takes them a few times a second, in one go, rather than one row at a time on the window's thread.
            @Override public void entryAdded(LogEntry e) {
                if (loggingOn) { changes.add(new Change(Change.ADD, e, null)); flush.request(); }
            }
            @Override public void entryUpdated(LogEntry e) { changes.add(new Change(Change.UPDATE, e, null)); flush.request(); }
            @Override public void joined(List<LogEntry> more) { for (LogEntry e : more) changes.add(new Change(Change.ADD, e, null)); flush.request(); }
            @Override public void entryRemoved(LogEntry e) { changes.add(new Change(Change.REMOVE, e, null)); flush.request(); }
            @Override public void reloaded(List<LogEntry> all) { changes.add(new Change(Change.RELOAD, null, all)); flush.request(); }
        });
    }

    @Override public Tab[] tabs() {
        table = new JTable(model);
        Ui.styleTable(table);
        // The rows' right-click menu, as in the history: send to a tool, scan, copy, save the selected items.
        new osertsuite.proxy.HistoryContextMenu(ctx, table, model::at, null).install();
        // #, time, tool, method, host, path, query, params, status, length, timer, comment
        Ui.proportionalWidths(table, 92, 222, 111, 87, 222, 223, 222, 155, 133, 88, 222, 167);
        Ui.centerCells(table);
        TableRowSorter<Model> sorter = new osertsuite.ui.NumberSorter<>(model);
        table.setRowSorter(sorter);
        // Newest first, so the most recent entry stays at the top of the table.
        sorter.setSortKeys(java.util.List.of(new RowSorter.SortKey(0, SortOrder.DESCENDING)));

        reqView = new MessageEditor(ctx, MessageEditor.REQUEST, false);
        respView = new MessageEditor(ctx, MessageEditor.RESPONSE, false);
        respView.setInspectorOnly();   // the Logger keeps no notes; its side panel is the Inspector alone
        osertsuite.ui.RowSelection.watch(table, model::at, this::showSelected);

        // Two bars: the capture filter with the logging switch,
        // then the view filter with the search box and the table menu.
        int capMb = ctx.settings().getInt(osertsuite.core.ProjectOptions.AUDIT_MEMORY_MB, osertsuite.core.ProjectOptions.DEFAULT_AUDIT_MEMORY_MB);
        JButton capture = Ui.filterButton();
        capture.setText(I18n.t("Capture filter: Logger memory limit set to {0}MB | Capturing requests up to 1MB; capturing responses up to 1MB", capMb));
        capture.addActionListener(e -> osertsuite.ui.SettingsDialog.open(ctx.frame(), ctx, "Suite > Performance"));
        JCheckBox logging = Ui.switchBox(I18n.t("Logging on"), true);
        logging.setToolTipText(I18n.t("Pause or resume logging of new traffic"));
        logging.addActionListener(e -> loggingOn = logging.isSelected());
        JButton help = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.help(), I18n.t("About the Logger"), () -> JOptionPane.showMessageDialog(ctx.frame(),
                I18n.t("All requests made by any tool, in real time. The capture filter limits what is stored; the view filter limits what is shown."),
                I18n.t("Logger"), JOptionPane.INFORMATION_MESSAGE));
        // The bars are 22px tall, the first 10px under the tab strip.
        logging.setBorder(Ui.pad(0, 2, 0, 6));
        help.setPreferredSize(new Dimension(help.getPreferredSize().width, Ui.tall(22)));
        logging.setPreferredSize(new Dimension(logging.getPreferredSize().width, Ui.tall(22)));
        JPanel captureBar = Ui.filterBar(capture, logging, help);
        captureBar.setBorder(Ui.pad(10, 10, 5, 3));

        viewFilterLabel.setText(I18n.t("View filter: {0}", I18n.t("Showing all items")));
        JButton view = Ui.filterButton();
        view.setText(viewFilterLabel.getText());
        viewFilterLabel.addPropertyChangeListener("text", e -> view.setText(viewFilterLabel.getText()));
        view.addActionListener(e -> new osertsuite.proxy.FilterDialog(SwingUtilities.getWindowAncestor(view), I18n.t("Logger view filter"),
                viewFilter, false, () -> model.reapply()).setVisible(true));
        JTextField search = Ui.searchField(22);
        search.setToolTipText(I18n.t("Show only entries containing this text"));
        search.getDocument().addDocumentListener(new SimpleDoc(() -> { filter = search.getText(); model.reapply(); }));
        JButton kebab = osertsuite.ui.Glyphs.menuButton(I18n.t("More"), () -> {
            JPopupMenu m = osertsuite.ui.TableLayoutMenu.build(table, rows());
            m.addSeparator();
            JMenuItem export = new JMenuItem(I18n.t("Export log"));
            export.setFont(Ui.PLAIN);
            export.addActionListener(e -> exportTraffic());
            JMenuItem clear = new JMenuItem(I18n.t("Clear log"));
            clear.setFont(Ui.PLAIN);
            clear.addActionListener(e -> { applyChanges(); model.clear(); });
            m.add(export);
            m.add(clear);
            return m;
        });
        kebab.setBorder(Ui.pad(3, 10, 3, 5));
        JPanel viewBar = Ui.filterBar(view, search, kebab);
        viewBar.setBorder(Ui.pad(5, 10, 20, 3));   // the table starts 20px under the view filter
        JPanel bar = Ui.vbox(captureBar, viewBar);

        osertsuite.ui.MessagePair detail = new osertsuite.ui.MessagePair(reqView, respView);
        this.pair = detail;
        JScrollPane tableScroll = Ui.scrollPlain(table);
        tableScroll.setBorder(BorderFactory.createMatteBorder(1, 1, 1, 0, Theme.BORDER));   // a hairline down the left edge as well
        // The table ends on a hairline 2px above the divider, and the panes start 2px under it.
        JPanel tableWrap = new JPanel(new BorderLayout());
        tableWrap.setBackground(Theme.BG);
        tableWrap.setBorder(Ui.pad(0, 0, 2, 0));
        tableWrap.add(tableScroll, BorderLayout.CENTER);
        detail.setBorder(BorderFactory.createMatteBorder(2, 0, 0, 0, Theme.BG));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tableWrap, detail);
        split.setDividerSize(1);
        // The table has three tenths of the height, and the pane beneath is plain until a row is chosen.
        Ui.balance(split, 0.3006);
        detail.setBlankBackground(Theme.BG);

        JPanel root = new JPanel(new BorderLayout());
        root.add(bar, BorderLayout.NORTH);
        root.add(split, BorderLayout.CENTER);
        return new Tab[]{ new Tab("logger", root) };
    }

    private void exportTraffic() {
        List<LogEntry> entries = new ArrayList<>(model.shown);
        if (entries.isEmpty()) {
            JOptionPane.showMessageDialog(ctx.frame(), I18n.t("There is no traffic to export."),
                    I18n.t("export"), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        Object[] options = {"CSV", "HAR", "Cancel"};
        int choice = JOptionPane.showOptionDialog(ctx.frame(), "Export " + entries.size()
                        + " logged requests as:", I18n.t("export traffic"), JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (choice == 0) osertsuite.report.Export.save(ctx.frame(), "osertsuite-traffic.csv", osertsuite.report.Export.trafficCsv(entries));
        else if (choice == 1) osertsuite.report.Export.save(ctx.frame(), "osertsuite-traffic.har", osertsuite.report.Export.trafficHar(entries));
    }

    private void showSelected() {
        if (keepingChoice) return;
        int row = table.getSelectedRow();
        shownEntry = row < 0 ? null : model.at(table.convertRowIndexToModel(row));
        pair.show(shownEntry);
    }

    /** True while the rows are put back after many were dropped, when a passing change of selection is not shown. */
    private boolean keepingChoice;

    /** The entry the request and response viewer shows. */
    private LogEntry shownEntry;

    private boolean matches(LogEntry e) {
        if (!viewFilter.test(e)) return false;
        if (filter == null || filter.isBlank()) return true;
        String f = filter.toLowerCase(java.util.Locale.ROOT);
        return e.url().toLowerCase(java.util.Locale.ROOT).contains(f)
            || e.tool().toLowerCase(java.util.Locale.ROOT).contains(f)
            || (e.request() != null && e.request().method().toLowerCase(java.util.Locale.ROOT).contains(f))
            || String.valueOf(e.status()).contains(f);
    }

    /** How a custom column gets the message behind one row. */
    private osertsuite.ui.ColumnRows rows() {
        return new osertsuite.ui.ColumnRows() {
            @Override public Object key(int row) { return model.at(row); }
            @Override public osertsuite.script.api.HttpRequestResponse message(int row) {
                LogEntry e = model.at(row);
                if (e == null || e.request() == null) return null;
                return new osertsuite.script.api.HttpRequestResponse(
                        osertsuite.script.api.HttpRequest.of(e.service(), e.request()),
                        e.response() == null ? null : osertsuite.script.api.HttpResponse.of(e.response()));
            }
        };
    }

    /** The custom columns travel with the project. */
    @Override public java.io.Serializable saveState() {
        return table == null ? null : osertsuite.ui.TableLayoutMenu.save(table, ctx.settings());
    }

    @Override public void restoreState(java.io.Serializable state) {
        if (table == null) return;
        osertsuite.ui.CustomColumnState saved = state instanceof osertsuite.ui.CustomColumnState c ? c : null;
        SwingUtilities.invokeLater(() -> {
            String note = osertsuite.ui.TableLayoutMenu.heldNote(
                    osertsuite.ui.TableLayoutMenu.restore(table, rows(), saved, ctx.settings()));
            if (note != null) ctx.alert("logger", note);
        });
    }

    /** A change to the record, in the order it happened, waiting for the table. */
    private record Change(int kind, LogEntry entry, List<LogEntry> all) {
        static final int ADD = 0, UPDATE = 1, REMOVE = 2, RELOAD = 3;
    }

    private final java.util.concurrent.ConcurrentLinkedQueue<Change> changes = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final Coalescer flush = new Coalescer(200, this::applyChanges);

    /** Hands the table every queued change at once (on the event thread). */
    private void applyChanges() {
        java.util.List<LogEntry> adds = new ArrayList<>();
        java.util.Set<LogEntry> added = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.Set<LogEntry> removed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.Set<LogEntry> updated = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Change c; (c = changes.poll()) != null; ) {
            switch (c.kind()) {
                case Change.ADD -> { adds.add(c.entry()); added.add(c.entry()); }
                case Change.UPDATE -> updated.add(c.entry());
                case Change.REMOVE -> {
                    // Gone before the table saw it: it is simply not added.
                    if (added.remove(c.entry())) adds.remove(c.entry());
                    else removed.add(c.entry());
                }
                default -> {
                    // A restored history replaces everything before it.
                    adds.clear(); added.clear(); removed.clear(); updated.clear();
                    model.reload(c.all());
                }
            }
        }
        model.apply(removed, adds, updated);
    }

    private final class Model extends AbstractTableModel {
        private final String[] cols = {"#", "Time", "Tool", "Method", "Host", "Path", "Query",
                "Param count", "Status code", "Length", "Start response timer", "Comment"};
        private final List<LogEntry> all = new ArrayList<>();
        private final List<LogEntry> shown = new ArrayList<>();
        private final DateFormat fmt = new java.text.SimpleDateFormat("HH:mm:ss d MMM yyyy");

        /** Rows gone from the record, rows added and rows changed, in one pass each and few table events. */
        void apply(java.util.Set<LogEntry> removed, List<LogEntry> adds, java.util.Set<LogEntry> updated) {
            if (removed.isEmpty() && adds.isEmpty() && updated.isEmpty()) return;
            if (!removed.isEmpty()) {
                all.removeIf(removed::contains);
                // The rows that go, as runs of neighbours: each run is taken out and told to the table from the last one
                // back, so the rows before it keep their places and the table keeps its selection. The oldest audit
                // requests go, so they are usually a few runs among the traffic of other tools.
                List<int[]> runs = new ArrayList<>();
                for (int i = 0; i < shown.size(); i++) {
                    if (!removed.contains(shown.get(i))) continue;
                    int[] last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
                    if (last != null && last[1] == i - 1) last[1] = i;
                    else runs.add(new int[]{i, i});
                }
                if (runs.size() <= 64) {
                    for (int r = runs.size() - 1; r >= 0; r--) {
                        int[] run = runs.get(r);
                        shown.subList(run[0], run[1] + 1).clear();
                        fireTableRowsDeleted(run[0], run[1]);
                    }
                } else {
                    LogEntry chosen = chosen();
                    shown.removeIf(removed::contains);
                    keepingChoice = true;   // the table clears its selection and has it made again: not a new choice
                    try { fireTableDataChanged(); choose(chosen); } finally { keepingChoice = false; }
                    if (chosen() != shownEntry) showSelected();
                }
            }
            if (!adds.isEmpty()) {
                all.addAll(adds);
                int from = shown.size();
                for (LogEntry e : adds) if (matches(e)) shown.add(e);
                if (shown.size() > from) fireTableRowsInserted(from, shown.size() - 1);
            }
            if (!updated.isEmpty()) {
                java.util.Map<LogEntry, Integer> at = new java.util.IdentityHashMap<>();
                for (int i = 0; i < shown.size(); i++) at.put(shown.get(i), i);
                boolean again = false;
                int low = Integer.MAX_VALUE, high = -1;
                for (LogEntry e : updated) {
                    Integer i = at.get(e);
                    if (i != null) { low = Math.min(low, i); high = Math.max(high, i); }
                    else if (matches(e) && !removed.contains(e)) again = true;   // now passes the filter
                }
                if (again) reapply();
                else if (high >= 0) fireTableRowsUpdated(low, high);
            }
            refreshFilterLabel();
        }

        private LogEntry chosen() {
            int r = table == null ? -1 : table.getSelectedRow();
            return r < 0 ? null : at(table.convertRowIndexToModel(r));
        }

        private void choose(LogEntry e) {
            if (e == null || table == null) return;
            int m = shown.indexOf(e);
            if (m < 0) return;
            int v = table.convertRowIndexToView(m);
            if (v >= 0) table.setRowSelectionInterval(v, v);
        }
        void reapply() {
            shown.clear();
            for (LogEntry e : all) if (matches(e)) shown.add(e);
            fireTableDataChanged();
            refreshFilterLabel();
        }
        void clear() { all.clear(); shown.clear(); fireTableDataChanged(); refreshFilterLabel(); }
        /** Replace the contents from a restored history in one go. */
        void reload(List<LogEntry> entries) { all.clear(); all.addAll(entries); reapply(); }
        private void refreshFilterLabel() {
            viewFilterLabel.setText(filter.isEmpty() && viewFilter.isEverything()
                    ? I18n.t("View filter: {0}", I18n.t("Showing all items"))
                    : filter.isEmpty() ? I18n.t("View filter: {0}", viewFilter.displaySummary())
                    : I18n.t("View filter: Showing {0} of {1} items", shown.size(), all.size()));
        }
        LogEntry at(int r) { return (r >= 0 && r < shown.size()) ? shown.get(r) : null; }

        @Override public int getRowCount() { return shown.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Integer.class : String.class; }
        @Override public Object getValueAt(int r, int c) {
            LogEntry e = shown.get(r);
            return switch (c) {
                case 0 -> e.number();
                case 1 -> fmt.format(e.time());
                case 2 -> e.tool() == null || e.tool().isEmpty() ? "" : Character.toUpperCase(e.tool().charAt(0)) + e.tool().substring(1);
                case 3 -> e.request() == null ? "" : e.request().method();
                case 4 -> e.service() == null ? "" : e.service().host();
                case 5 -> e.request() == null ? "" : e.request().path();
                case 6 -> e.request() == null ? "" : e.request().query();
                case 7 -> e.request() == null ? "" : String.valueOf(e.request().parameters().size());
                case 8 -> e.status() == 0 ? "" : String.valueOf(e.status());
                case 9 -> e.responseLen() == 0 ? "" : String.valueOf(e.responseLen());
                case 10 -> e.durationMillis() < 0 ? "" : String.valueOf(e.durationMillis());
                case 11 -> e.notes() == null ? "" : e.notes();
                default -> "";
            };
        }
    }

    private static final class SimpleDoc implements javax.swing.event.DocumentListener {
        private final Runnable r;
        SimpleDoc(Runnable r) { this.r = r; }
        public void insertUpdate(javax.swing.event.DocumentEvent e)  { r.run(); }
        public void removeUpdate(javax.swing.event.DocumentEvent e)  { r.run(); }
        public void changedUpdate(javax.swing.event.DocumentEvent e) { r.run(); }
    }
}
