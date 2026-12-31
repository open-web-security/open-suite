package osertsuite.locator;


import osertsuite.i18n.I18n;
import osertsuite.core.HttpMessage;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import osertsuite.locator.LocatorSearch.Hit;
import osertsuite.locator.LocatorSearch.Options;
import osertsuite.locator.LocatorSearch.Type;
import osertsuite.ui.MessageEditor;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;

/**
 * Locator: search the project's traffic for text, or for the comments, scripts, references and parameters
 * in it. The searches themselves are {@link LocatorSearch}; this is the page that asks for one and lists
 * what it found.
 */
public class LocatorTool implements ToolModule {

    private static final String FULL = "Full project", SUITE_SCOPE = "Suite scope";

    private SuiteContext ctx;
    private final JComboBox<Type> type = Ui.combo(Type.values());
    private final JTextField text = Ui.field("", 32);
    private final JButton go = Ui.primaryButton(I18n.t("Search"), I18n.t("Run the search"));
    private final JCheckBox live = Ui.check(I18n.t("Live"), false);
    private final JButton watchButton = Ui.button(I18n.t("Watch"), I18n.t("Keep this search running on new traffic, and keep what it finds"));
    private final JCheckBox regex = Ui.check(I18n.t("Regex"), false), matchCase = Ui.check(I18n.t("Match case"), false),
            invert = Ui.check(I18n.t("Invert"), false);
    private final JComboBox<String> scope = Ui.combo(new String[]{FULL, SUITE_SCOPE});
    private final JCheckBox reqHeaders = Ui.check(I18n.t("Request headers"), true), reqBody = Ui.check(I18n.t("Request body"), true),
            resHeaders = Ui.check(I18n.t("Response headers"), true), resBody = Ui.check(I18n.t("Response body"), true);
    private final JLabel status = Ui.label(I18n.t("Choose what to look for and search."));
    private final List<Hit> hits = new ArrayList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final MessageEditor reqView = new MessageEditor(null, MessageEditor.REQUEST, false);
    private final MessageEditor resView = new MessageEditor(null, MessageEditor.RESPONSE, false);
    private final JPanel root = new JPanel(new BorderLayout(0, 6));
    private volatile boolean stop;
    private boolean running;

    // Live and watches: searches that go on looking at traffic that arrives after they were made.
    private LocatorWatcher watcher;
    /** The search whose new matches are added to the results while Live is ticked; null when there is none. */
    private Watch liveWatch;
    /** The watch whose hits the table shows, or null when it shows the results of a search. */
    private Watch viewing;
    private final List<Watch> watchList = new ArrayList<>();
    private final WatchModel watchModel = new WatchModel();
    private final JTable watchTable = new JTable(watchModel);
    private final java.util.Map<LogEntry, Integer> rowOf = new java.util.IdentityHashMap<>();
    private boolean reselecting;
    private final JLabel behind = Ui.label(" ");

    /** The watches, for tests. */
    List<Watch> watches() { return new ArrayList<>(watchList); }

    @Override public String name() { return "locator"; }
    @Override public Tab[] tabs() { return new Tab[]{ new Tab("locator", root) }; }

    /** The Locator of this session, for the windows that hand it a search. */
    private static volatile LocatorTool current;

    /**
     * Put a search into the Locator from elsewhere (Locate > References) and run it, or keep it as a watch. False when there is
     * no Locator to take it.
     */
    public static boolean take(LocatorSearch.Type kind, String what, boolean inSuiteScope, boolean asWatch) {
        LocatorTool l = current;
        if (l == null) return false;
        l.type.setSelectedItem(kind);
        l.text.setText(what == null ? "" : what);
        l.regex.setSelected(false); l.matchCase.setSelected(false); l.invert.setSelected(false);
        l.scope.setSelectedItem(inSuiteScope ? SUITE_SCOPE : FULL);
        if (asWatch) l.watchThis(); else if (!l.running) l.start();
        return true;
    }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        current = this;
        watcher = new LocatorWatcher(e -> ctx.scope().isInScope(e), (w, h) -> SwingUtilities.invokeLater(() -> found(w, h)),
                e -> SwingUtilities.invokeLater(() -> forgotten(e)));
        for (Watch w : watchList) watcher.add(w);                    // restored before the tool was started
        watcher.start(ctx.store());
        build();
    }

    @Override public void shutdown() {
        if (watcher != null) watcher.stop(ctx.store());
    }

    @Override public java.io.Serializable saveState() {
        java.util.ArrayList<WatchState> out = new java.util.ArrayList<>();
        for (Watch w : watchList) out.add(WatchState.of(w));
        return out.isEmpty() ? null : out;
    }

    @Override public void restoreState(java.io.Serializable state) {
        if (!(state instanceof java.util.List<?> list)) return;
        for (Watch old : watchList) if (watcher != null) watcher.remove(old);     // a project opened over another: its watches replace these
        watchList.clear();
        for (Object o : list) {
            Watch w = o instanceof WatchState s ? s.toWatch() : null;
            if (w == null) continue;
            watchList.add(w);
            if (watcher != null) watcher.add(w);
        }
        watchModel.fireTableDataChanged();
        showUnread();
    }

    private void build() {
        root.setBorder(Ui.pad(10, 10, 10, 10));
        text.putClientProperty("JTextField.placeholderText", I18n.t("What to look for"));

        JPanel search = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        search.setOpaque(false);
        search.add(Ui.label(I18n.t("Search for:")));
        search.add(type);
        search.add(text);
        search.add(go);
        search.add(live);
        search.add(watchButton);
        JPanel options = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        options.setOpaque(false);
        options.add(regex); options.add(matchCase); options.add(invert);
        options.add(Ui.label(I18n.t("Scope:"))); options.add(scope);
        JPanel parts = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        parts.setOpaque(false);
        parts.add(Ui.label(I18n.t("Look in:")));
        parts.add(reqHeaders); parts.add(reqBody); parts.add(resHeaders); parts.add(resBody);
        JPanel north = osertsuite.ui.Sections.column(4, search, options, parts);
        root.add(north, BorderLayout.NORTH);

        Ui.styleTable(table);
        // The rows' right-click menu, as in the history: send to a tool, scan, copy, save the selected items.
        new osertsuite.proxy.HistoryContextMenu(ctx, table, r -> r >= 0 && r < hits.size() ? hits.get(r).entry() : null, null).install();
        Ui.distributeWidths(table, 70, 170, 330, 60, 70, 70, 330);
        Ui.centerCells(table);
        JSplitPane views = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, reqView, resView);
        views.setDividerSize(1);
        Ui.balance(views, 0.5);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, Ui.scroll(table), views);
        split.setDividerSize(1);
        Ui.balance(split, 0.45);
        JSplitPane withWatches = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, watchesPanel(), split);
        withWatches.setDividerSize(1);
        withWatches.setResizeWeight(0);
        withWatches.setDividerLocation(Ui.em(300));                 // a width that grows with the font, as the text in it does
        root.add(withWatches, BorderLayout.CENTER);
        status.setForeground(osertsuite.ui.Theme.MUTED);
        root.add(status, BorderLayout.SOUTH);

        type.addActionListener(e -> applyType());
        go.addActionListener(e -> { if (running) stop = true; else start(); });
        live.addActionListener(e -> { if (!live.isSelected()) dropLive(); });
        watchButton.addActionListener(e -> watchThis());
        text.addActionListener(e -> { if (!running) start(); });
        // Drawn again only when another result is chosen: the table fills while a search runs.
        osertsuite.ui.RowSelection.watch(table, r -> r >= 0 && r < hits.size() ? hits.get(r).entry() : null, this::showSelected);
        applyType();
    }

    /** Only a text search has parts to choose and an invert; the other types list what they find. */
    private void applyType() {
        boolean plain = type.getSelectedItem() == Type.TEXT;
        invert.setEnabled(plain);
        if (!plain) invert.setSelected(false);
        for (JCheckBox c : new JCheckBox[]{reqHeaders, reqBody, resHeaders, resBody}) c.setEnabled(plain);
        text.putClientProperty("JTextField.placeholderText", switch ((Type) type.getSelectedItem()) {
            case TEXT -> I18n.t("What to look for");
            case REFERENCES -> I18n.t("A URL: finds links to it and anything beneath it");
            default -> I18n.t("Optional: only what holds this text");
        });
        text.repaint();
    }

    /** The search the page is set up for, or null (and the reason in the status line) when it cannot be run. */
    private Options options() {
        Type t = (Type) type.getSelectedItem();
        if (t == Type.TEXT && text.getText().isEmpty()) { status.setText(I18n.t("Enter the text to look for.")); return null; }
        Options o = new Options(t, text.getText(), regex.isSelected(), matchCase.isSelected(), invert.isSelected(),
                new LocatorSearch.Parts(reqHeaders.isSelected(), reqBody.isSelected(), resHeaders.isSelected(), resBody.isSelected()));
        String bad = LocatorSearch.problem(o);
        if (bad != null) { status.setText(bad); return null; }
        if (suiteScope() && ctx.scope().isEmpty()) {
            status.setText(I18n.t("The suite scope is empty: set one in Target, or search the full project."));
            return null;
        }
        return o;
    }

    private boolean suiteScope() { return SUITE_SCOPE.equals(scope.getSelectedItem()); }

    private void start() {
        Options o = options();
        if (o == null) return;
        boolean suite = suiteScope();
        running = true;
        stop = false;
        go.setText(I18n.t("Stop"));
        status.setText(I18n.t("Searching..."));
        viewing = null;
        watchTable.clearSelection();
        dropLive();
        // Before the items are taken, so what arrives while the search runs is not missed; one that is in both is shown once.
        if (live.isSelected()) {
            liveWatch = new Watch("live", o, suite, false);
            watcher.add(liveWatch);
        }
        hits.clear();
        rowOf.clear();
        model.fireTableDataChanged();
        List<LogEntry> items = ctx.store().all();
        Thread worker = new Thread(() -> {
            List<Hit> found = LocatorSearch.search(items, o, e -> !suite || ctx.scope().isInScope(e), () -> stop);
            boolean stopped = stop;
            SwingUtilities.invokeLater(() -> {
                for (Hit h : found) if (!rowOf.containsKey(h.entry())) addOrReplace(h);     // a live hit that came while it ran is newer
                running = false;
                go.setText(I18n.t("Search"));
                status.setText(hits.size() + (hits.size() == 1 ? " item" : " items") + " of " + items.size() + " searched"
                        + (stopped ? " (stopped)" : found.size() >= LocatorSearch.MAX_HITS ? " (stopped at " + LocatorSearch.MAX_HITS + ")" : "")
                        + (liveWatch != null ? ", live" : ""));
            });
        }, "locator-search");
        worker.setDaemon(true);
        worker.start();
    }

    /** Stop adding the matches of new traffic to the results. */
    private void dropLive() {
        if (liveWatch != null) watcher.remove(liveWatch);
        liveWatch = null;
    }

    /** A hit of the live search or of a watch, on the event thread. */
    private void found(Watch w, Hit h) {
        if (w == liveWatch) {
            if (viewing == null) { addOrReplace(h); if (!running) status.setText(hits.size() + " items, live"); }
            return;
        }
        if (w == viewing) { w.markRead(); show(w); }
        watchesChanged();
        showUnread();
    }

    /** Put the hit in the table: a new row, or in place of the row the same item already has. */
    private void addOrReplace(Hit h) {
        Integer row = rowOf.get(h.entry());
        if (row != null) { hits.set(row, h); model.fireTableRowsUpdated(row, row); return; }
        if (hits.size() >= LocatorSearch.MAX_HITS) return;
        rowOf.put(h.entry(), hits.size());
        hits.add(h);
        model.fireTableRowsInserted(hits.size() - 1, hits.size() - 1);
    }

    // ---- watches

    /** At most this many watches: each looks at every item that arrives. */
    static final int MAX_WATCHES = 50;

    private void watchThis() {
        Options o = options();
        if (o == null) return;
        if (watchList.size() >= MAX_WATCHES) { status.setText("There are " + MAX_WATCHES + " watches already: remove one first."); return; }
        Watch w = new Watch(describe(o, suiteScope()), o, suiteScope());
        watchList.add(w);
        watcher.add(w);
        structureChanged();
        status.setText("Watching " + w.name() + ": new traffic that matches is kept under Watches.");
    }

    /** The search in a few words, for the name of a watch. */
    static String describe(Options o, boolean suiteScope) {
        String what = o.text().isEmpty() ? "" : ": " + (o.text().length() > 40 ? o.text().substring(0, 40) + "..." : o.text());
        return o.type() + what + (o.regex() ? " (regex)" : "") + (o.invert() ? " (not)" : "") + (suiteScope ? ", in scope" : "");
    }

    private JComponent watchesPanel() {
        JButton pause = Ui.button(I18n.t("Pause"), I18n.t("Stop looking at new traffic, and start again"));
        JButton remove = Ui.button(I18n.t("Remove"), I18n.t("Stop watching, and forget what it found"));
        pause.addActionListener(e -> {
            Watch w = selectedWatch();
            if (w == null) return;
            w.setEnabled(!w.enabled());
            watchesChanged();
        });
        remove.addActionListener(e -> {
            Watch w = selectedWatch();
            if (w == null) return;
            watcher.remove(w);
            watchList.remove(w);
            if (viewing == w) { viewing = null; hits.clear(); rowOf.clear(); model.fireTableDataChanged(); status.setText(I18n.t("The watch was removed.")); }
            structureChanged();
            showUnread();
        });
        Ui.styleTable(watchTable);
        Ui.distributeWidths(watchTable, 125, 80, 125);               // room for "12 (3 new)" and "Paused: too slow"
        watchTable.getSelectionModel().addListSelectionListener(e -> {
            Watch w = e.getValueIsAdjusting() || reselecting ? null : selectedWatch();
            if (w == null) return;
            viewing = w;
            w.markRead();
            show(w);
            watchesChanged();
            showUnread();
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.setOpaque(false);
        buttons.add(pause);
        buttons.add(remove);
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setOpaque(false);
        JPanel head = new JPanel(new BorderLayout(0, 2));
        head.setOpaque(false);
        head.add(Ui.label(I18n.t("Watches")), BorderLayout.NORTH);
        JTextArea note = Ui.note(I18n.t("A watch keeps a search running on new traffic and keeps what it finds. Set up a search, then press Watch."));
        Ui.sizeNote(note, Ui.em(290));                               // all its lines, at the width the panel opens at
        head.add(note, BorderLayout.CENTER);
        p.add(head, BorderLayout.NORTH);
        p.add(Ui.scroll(watchTable), BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(0, 2));
        south.setOpaque(false);
        behind.setForeground(osertsuite.ui.Theme.MUTED);
        south.add(behind, BorderLayout.NORTH);
        south.add(buttons, BorderLayout.CENTER);
        p.add(south, BorderLayout.SOUTH);
        return p;
    }

    /** The counts and states of the watches changed; the selection stays where it is. */
    private void watchesChanged() {
        if (!watchList.isEmpty()) watchModel.fireTableRowsUpdated(0, watchList.size() - 1);
        long skipped = watcher == null ? 0 : watcher.skipped();
        behind.setText(skipped == 0 ? " " : skipped + " items were not looked at because the watches were behind.");
    }

    /** Watches were added or removed: the list is drawn again, and the one the table shows stays selected. */
    private void structureChanged() {
        reselecting = true;
        try {
            watchModel.fireTableDataChanged();
            int at = viewing == null ? -1 : watchList.indexOf(viewing);
            if (at >= 0) watchTable.setRowSelectionInterval(at, at);
        } finally { reselecting = false; }
        watchesChanged();
    }

    private Watch selectedWatch() {
        int view = watchTable.getSelectedRow();
        int row = view < 0 ? -1 : watchTable.convertRowIndexToModel(view);
        return row < 0 || row >= watchList.size() ? null : watchList.get(row);
    }

    /** The history let an item go (or was replaced, for null): what the page holds of it goes too. */
    private void forgotten(LogEntry e) {
        if (e == null) {
            hits.clear();
            rowOf.clear();
            model.fireTableDataChanged();
            if (viewing != null) show(viewing);
        } else if (viewing != null) {
            show(viewing);
        } else if (rowOf.containsKey(e)) {
            hits.removeIf(h -> h.entry() == e);
            rowOf.clear();
            for (int i = 0; i < hits.size(); i++) rowOf.put(hits.get(i).entry(), i);
            model.fireTableDataChanged();
        }
        watchesChanged();
        showUnread();
    }

    /** The table shows what the watch found. */
    private void show(Watch w) {
        hits.clear();
        rowOf.clear();
        for (Hit h : w.hits()) { rowOf.put(h.entry(), hits.size()); hits.add(h); }
        model.fireTableDataChanged();
        status.setText("Watch " + w.name() + ": " + hits.size() + (hits.size() == 1 ? " item" : " items")
                + (w.full() ? " (stopped at " + LocatorSearch.MAX_HITS + ")" : "") + (w.enabled() ? "" : " (paused)")
                + (watcher.skipped() > 0 ? ". " + watcher.skipped() + " items were not looked at because the watches were behind." : ""));
    }

    /** The number on the tab: hits that have come to the watches since they were looked at. */
    private void showUnread() {
        int unread = 0;
        for (Watch w : watchList) if (w != viewing) unread += w.unread();
        if (ctx != null) ctx.setToolCount(name(), unread);
    }

    private final class WatchModel extends AbstractTableModel {
        private final String[] cols = {"Watch", "Hits", "State"};
        @Override public int getRowCount() { return watchList.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Object getValueAt(int r, int c) {
            Watch w = watchList.get(r);
            return switch (c) {
                case 0 -> w.name();
                case 1 -> w.count() + (w.unread() > 0 ? " (" + w.unread() + " new)" : "");
                default -> w.enabled() ? "Watching" : w.pausedForSpeed() ? "Paused: too slow" : "Paused";
            };
        }
    }

    private void showSelected() {
        int row = table.getSelectedRow();
        if (row < 0 || row >= hits.size()) return;
        LogEntry e = hits.get(table.convertRowIndexToModel(row)).entry();
        reqView.setMessage(e.service(), e.request() == null ? new HttpMessage(new byte[0]) : e.request().copy());
        resView.setMessage(e.service(), e.response() == null ? new HttpMessage(new byte[0]) : e.response().copy(), e.request());
    }

    private final class Model extends AbstractTableModel {
        private final String[] cols = {"Source", "Host", "URL", "Status", "Length", "Matches", "Match", "Time"};
        private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss d MMM");
        @Override public int getRowCount() { return hits.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Object getValueAt(int r, int c) {
            Hit h = hits.get(r);
            LogEntry e = h.entry();
            return switch (c) {
                case 0 -> e.tool();
                case 1 -> e.service().url();
                case 2 -> e.pathAndQuery();
                case 3 -> e.status() == 0 ? "" : String.valueOf(e.status());
                case 4 -> e.responseLen() == 0 ? "" : String.valueOf(e.responseLen());
                case 5 -> h.count() == 0 ? "" : String.valueOf(h.count());
                case 6 -> h.preview();
                default -> e.time() == null ? "" : clock.format(e.time());
            };
        }
    }
}
