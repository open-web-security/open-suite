package osertsuite.locator;


import osertsuite.i18n.I18n;
import osertsuite.core.HttpMessage;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.ui.MessageEditor;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Locate > References: a window of its own that lists every response in the project linking to an address, or to anything
 * beneath it, with the link found and the request and response behind each. It reads what is already recorded and sends
 * nothing.
 */
public final class ReferencesWindow extends JFrame {

    private static final String FULL = "Full project", SUITE_SCOPE = "Suite scope";

    private final SuiteContext ctx;
    private final JTextField address = Ui.field("", 48);
    private final JComboBox<String> scope = Ui.combo(new String[]{FULL, SUITE_SCOPE});
    private final JButton search = Ui.primaryButton(I18n.t("Search"), I18n.t("List the responses that link to this address or beneath it"));
    private final JButton inLocator = Ui.button(I18n.t("Open in Locator"), I18n.t("Run this search in the Locator tool"));
    private final JButton watch = Ui.button(I18n.t("Watch"), I18n.t("Keep this search running in the Locator on new traffic"));
    private final JComboBox<String> tools = Ui.combo(new String[]{"All", "Proxy", "Repeater", "Intruder", "Scanner", "Extensions"});
    private final JLabel count = Ui.label(" ");
    private final List<LocatorSearch.Hit> hits = new ArrayList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final MessageEditor reqView = new MessageEditor(null, MessageEditor.REQUEST, false);
    private final MessageEditor resView = new MessageEditor(null, MessageEditor.RESPONSE, false);
    private volatile boolean closed;
    private int runs;

    /** Open the window for {@code url} and search at once. */
    public static ReferencesWindow open(Component near, SuiteContext ctx, String url) {
        ReferencesWindow w = new ReferencesWindow(ctx, url);
        w.setLocationRelativeTo(near == null ? null : SwingUtilities.getWindowAncestor(near));
        w.setVisible(true);
        w.run();
        return w;
    }

    ReferencesWindow(SuiteContext ctx, String url) {
        super("References | " + pathOf(url));
        this.ctx = ctx;
        setIconImages(osertsuite.ui.AppIcon.images());
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        address.setText(url == null ? "" : url);

        JLabel heading = new JLabel(I18n.t("References"));
        heading.setFont(Ui.BOLD);
        JLabel what = Ui.label(I18n.t("Responses that link to this address, or to anything beneath it."));
        JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        line.setOpaque(false);
        line.add(heading);
        line.add(what);
        JPanel field = new JPanel(new BorderLayout(8, 0));
        field.setOpaque(false);
        field.add(address, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.setOpaque(false);
        actions.add(inLocator);
        actions.add(watch);
        actions.add(search);
        field.add(actions, BorderLayout.EAST);
        JPanel options = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        options.setOpaque(false);
        options.add(Ui.label(I18n.t("Tools:")));
        options.add(tools);
        options.add(Box.createHorizontalStrut(8));
        options.add(Ui.label(I18n.t("Scope:")));
        options.add(scope);
        JLabel results = new JLabel(I18n.t("Results"));
        results.setFont(Ui.BOLD);
        JPanel resultsLine = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        resultsLine.setOpaque(false);
        resultsLine.add(results);
        resultsLine.add(count);
        JPanel north = osertsuite.ui.Sections.column(6, line, field, options, resultsLine);
        north.setBorder(Ui.pad(10, 10, 4, 10));

        Ui.styleTable(table);
        new osertsuite.proxy.HistoryContextMenu(ctx, table, r -> r >= 0 && r < hits.size() ? hits.get(r).entry() : null, null).install();
        Ui.distributeWidths(table, 90, 170, 240, 80, 70, 50, 330, 150);
        osertsuite.ui.RowSelection.watch(table, r -> r >= 0 && r < hits.size() ? hits.get(r).entry() : null, this::showChosen);
        JSplitPane views = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, reqView, resView);
        views.setDividerSize(1);
        Ui.balance(views, 0.5);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, Ui.scroll(table), views);
        split.setDividerSize(1);
        Ui.balance(split, 0.45);

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG);
        root.add(north, BorderLayout.NORTH);
        root.add(split, BorderLayout.CENTER);
        setContentPane(root);
        search.addActionListener(e -> run());
        address.addActionListener(e -> run());
        scope.addActionListener(e -> run());
        tools.addActionListener(e -> run());
        inLocator.addActionListener(e -> toLocator(false));
        watch.addActionListener(e -> toLocator(true));
        getRootPane().setDefaultButton(search);
        setSize(Ui.em(1080), Ui.em(610));
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) { closed = true; }
        });
    }

    /** The path of an address, for the window's title. */
    static String pathOf(String url) {
        if (url == null) return "";
        int s = url.indexOf("://");
        int slash = s < 0 ? -1 : url.indexOf('/', s + 3);
        return slash < 0 ? "/" : url.substring(slash);
    }

    /** Search the project's items, away from the event thread, and list what was found. */
    void run() {
        String url = address.getText().strip();
        boolean inScope = SUITE_SCOPE.equals(scope.getSelectedItem());
        String tool = String.valueOf(tools.getSelectedItem());
        int run = ++runs;
        count.setText(I18n.t("Searching..."));
        LocatorSearch.Options o = new LocatorSearch.Options(LocatorSearch.Type.REFERENCES, url, false, false, false, LocatorSearch.Parts.ALL);
        Thread t = new Thread(() -> {
            List<LogEntry> items = ctx.store().all();
            List<LocatorSearch.Hit> found = LocatorSearch.search(items, o,
                    e -> e != null && (!inScope || ctx.scope().isInScope(e)) && fromTool(e, tool), () -> closed);
            SwingUtilities.invokeLater(() -> {
                if (run != runs || closed) return;
                hits.clear();
                hits.addAll(found);
                model.fireTableDataChanged();
                count.setText(found.size() + (found.size() == 1 ? " result" : " results") + " from " + items.size() + " items");
                if (found.isEmpty()) showChosen();
            });
        }, "locate-references");
        t.setDaemon(true);
        t.start();
    }

    /** Whether an item came from the tool chosen; "Scanner" is the scan's crawl and audit. */
    static boolean fromTool(LogEntry e, String tool) {
        if (tool == null || "All".equals(tool)) return true;
        String t = e.tool() == null ? "" : e.tool().toLowerCase(Locale.ROOT);
        return "Scanner".equals(tool) ? t.equals("crawl") || t.equals("audit") || t.equals("scanner") : t.equals(tool.toLowerCase(Locale.ROOT));
    }

    /** Hand the search to the Locator, to run there or to keep as a watch, and bring the Locator forward. */
    private void toLocator(boolean asWatch) {
        boolean inScope = SUITE_SCOPE.equals(scope.getSelectedItem());
        if (!LocatorTool.take(LocatorSearch.Type.REFERENCES, address.getText().strip(), inScope, asWatch)) return;
        if (ctx.frame() instanceof osertsuite.ui.SuiteFrame f) { f.selectTool("locator"); f.toFront(); }
        count.setText(asWatch ? "Kept as a watch in the Locator." : count.getText());
    }

    /** The rows found, for tests. */
    List<LocatorSearch.Hit> hits() { return new ArrayList<>(hits); }

    private void showChosen() {
        int r = table.getSelectedRow();
        LocatorSearch.Hit h = r < 0 ? null : hits.get(table.convertRowIndexToModel(r));
        if (h == null) {
            reqView.setMessage(null, new HttpMessage(new byte[0]));
            resView.setMessage(null, new HttpMessage(new byte[0]));
            return;
        }
        LogEntry e = h.entry();
        reqView.setMessage(e.service(), e.request() == null ? new HttpMessage(new byte[0]) : e.request().copy());
        resView.setMessage(e.service(), e.response() == null ? new HttpMessage(new byte[0]) : e.response().copy(), e.request());
    }

    private final class Model extends AbstractTableModel {
        private final String[] cols = {"Source", "Host", "URL", "Status code", "Length", "Links", "Link", "Time requested"};
        private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss d MMM yyyy");
        @Override public int getRowCount() { return hits.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Object getValueAt(int r, int c) {
            LocatorSearch.Hit h = hits.get(r);
            LogEntry e = h.entry();
            String tool = e.tool() == null ? "" : e.tool();
            return switch (c) {
                case 0 -> tool.isEmpty() ? "" : tool.substring(0, 1).toUpperCase(Locale.ROOT) + tool.substring(1);
                case 1 -> e.service().url();
                case 2 -> e.pathAndQuery();
                case 3 -> e.status() == 0 ? "" : String.valueOf(e.status());
                case 4 -> e.responseLen() == 0 ? "" : String.valueOf(e.responseLen());
                case 5 -> String.valueOf(h.count());
                case 6 -> h.preview();
                default -> e.time() == null ? "" : clock.format(e.time());
            };
        }
    }
}
