package opensuite.locator;

import opensuite.core.HttpMessage;
import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;
import opensuite.core.ToolModule;
import opensuite.locator.LocatorSearch.Hit;
import opensuite.locator.LocatorSearch.Options;
import opensuite.locator.LocatorSearch.Type;
import opensuite.ui.MessageEditor;
import opensuite.ui.Ui;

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
    private final JButton go = Ui.primaryButton("Search", "Run the search");
    private final JCheckBox regex = Ui.check("Regex", false), matchCase = Ui.check("Match case", false),
            invert = Ui.check("Invert", false);
    private final JComboBox<String> scope = Ui.combo(new String[]{FULL, SUITE_SCOPE});
    private final JCheckBox reqHeaders = Ui.check("Request headers", true), reqBody = Ui.check("Request body", true),
            resHeaders = Ui.check("Response headers", true), resBody = Ui.check("Response body", true);
    private final JLabel status = Ui.label("Choose what to look for and search.");
    private final List<Hit> hits = new ArrayList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final MessageEditor reqView = new MessageEditor(null, MessageEditor.REQUEST, false);
    private final MessageEditor resView = new MessageEditor(null, MessageEditor.RESPONSE, false);
    private final JPanel root = new JPanel(new BorderLayout(0, 6));
    private volatile boolean stop;
    private boolean running;

    @Override public String name() { return "locator"; }
    @Override public Tab[] tabs() { return new Tab[]{ new Tab("locator", root) }; }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        build();
    }

    private void build() {
        root.setBorder(Ui.pad(10, 10, 10, 10));
        text.putClientProperty("JTextField.placeholderText", "What to look for");

        JPanel search = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        search.setOpaque(false);
        search.add(Ui.label("Search for:"));
        search.add(type);
        search.add(text);
        search.add(go);
        JPanel options = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        options.setOpaque(false);
        options.add(regex); options.add(matchCase); options.add(invert);
        options.add(Ui.label("Scope:")); options.add(scope);
        JPanel parts = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        parts.setOpaque(false);
        parts.add(Ui.label("Look in:"));
        parts.add(reqHeaders); parts.add(reqBody); parts.add(resHeaders); parts.add(resBody);
        JPanel north = opensuite.ui.Sections.column(4, search, options, parts);
        root.add(north, BorderLayout.NORTH);

        Ui.styleTable(table);
        Ui.distributeWidths(table, 70, 170, 330, 60, 70, 70, 330);
        Ui.centerCells(table);
        JSplitPane views = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, reqView, resView);
        views.setDividerSize(1);
        Ui.balance(views, 0.5);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, Ui.scroll(table), views);
        split.setDividerSize(1);
        Ui.balance(split, 0.45);
        root.add(split, BorderLayout.CENTER);
        status.setForeground(opensuite.ui.Theme.MUTED);
        root.add(status, BorderLayout.SOUTH);

        type.addActionListener(e -> applyType());
        go.addActionListener(e -> { if (running) stop = true; else start(); });
        text.addActionListener(e -> { if (!running) start(); });
        table.getSelectionModel().addListSelectionListener(e -> showSelected());
        applyType();
    }

    /** Only a text search has parts to choose and an invert; the other types list what they find. */
    private void applyType() {
        boolean plain = type.getSelectedItem() == Type.TEXT;
        invert.setEnabled(plain);
        if (!plain) invert.setSelected(false);
        for (JCheckBox c : new JCheckBox[]{reqHeaders, reqBody, resHeaders, resBody}) c.setEnabled(plain);
        text.putClientProperty("JTextField.placeholderText", switch ((Type) type.getSelectedItem()) {
            case TEXT -> "What to look for";
            case REFERENCES -> "A URL: finds links to it and anything beneath it";
            default -> "Optional: only what holds this text";
        });
        text.repaint();
    }

    private void start() {
        Type t = (Type) type.getSelectedItem();
        if (t == Type.TEXT && text.getText().isEmpty()) { status.setText("Enter the text to look for."); return; }
        Options o = new Options(t, text.getText(), regex.isSelected(), matchCase.isSelected(), invert.isSelected(),
                new LocatorSearch.Parts(reqHeaders.isSelected(), reqBody.isSelected(), resHeaders.isSelected(), resBody.isSelected()));
        String bad = LocatorSearch.problem(o);
        if (bad != null) { status.setText(bad); return; }
        boolean suite = SUITE_SCOPE.equals(scope.getSelectedItem());
        if (suite && ctx.scope().isEmpty()) { status.setText("The suite scope is empty: set one in Target, or search the full project."); return; }
        running = true;
        stop = false;
        go.setText("Stop");
        status.setText("Searching...");
        hits.clear();
        model.fireTableDataChanged();
        List<LogEntry> items = ctx.store().all();
        Thread worker = new Thread(() -> {
            List<Hit> found = LocatorSearch.search(items, o, e -> !suite || ctx.scope().isInScope(e), () -> stop);
            boolean stopped = stop;
            SwingUtilities.invokeLater(() -> {
                hits.addAll(found);
                running = false;
                go.setText("Search");
                model.fireTableDataChanged();
                status.setText(found.size() + (found.size() == 1 ? " item" : " items") + " of " + items.size() + " searched"
                        + (stopped ? " (stopped)" : found.size() >= LocatorSearch.MAX_HITS ? " (stopped at " + LocatorSearch.MAX_HITS + ")" : ""));
            });
        }, "locator-search");
        worker.setDaemon(true);
        worker.start();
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
