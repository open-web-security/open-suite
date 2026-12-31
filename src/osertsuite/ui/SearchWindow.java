package osertsuite.ui;


import osertsuite.i18n.I18n;
import osertsuite.core.*;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Suite-wide search across recorded traffic. */
public class SearchWindow extends JFrame {

    private final SuiteContext ctx;
    private final JTextField term = Ui.field("", 32);
    private final JCheckBox caseSensitive = Ui.check(I18n.t("Case sensitive"), false);
    private final JCheckBox regex = Ui.check(I18n.t("Regex"), false);
    private final JCheckBox inScope = Ui.check(I18n.t("In-scope only"), false);
    private final JCheckBox negative = Ui.check(I18n.t("Negative search"), false);
    private final JCheckBox dynamic = Ui.check(I18n.t("Dynamic update"), false);
    private final JCheckBox reqHeaders = Ui.check(I18n.t("Request headers"), true);
    private final JCheckBox respHeaders = Ui.check(I18n.t("Response headers"), true);
    private final JCheckBox reqBody = Ui.check(I18n.t("Request body"), true);
    private final JCheckBox respBody = Ui.check(I18n.t("Response body"), true);
    private final JLabel count = Ui.label(I18n.t("0 results"));
    private final List<LogEntry> results = new ArrayList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final MessageEditor reqView;
    private final MessageEditor respView;

    public SearchWindow(SuiteContext ctx) {
        super("Search");
        this.ctx = ctx;
        this.reqView = new MessageEditor(ctx, MessageEditor.REQUEST, false);
        this.respView = new MessageEditor(ctx, MessageEditor.RESPONSE, false);

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 6));
        root.setBorder(Ui.pad(10, 10, 10, 10));

        // Two groups under bold captions, as every other page sets its groups out.
        JButton go = Ui.button(I18n.t("Go"));
        JPanel termRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        termRow.setOpaque(false);
        termRow.add(term); termRow.add(Box.createHorizontalStrut(5)); termRow.add(go);
        JPanel optionRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        optionRow.setOpaque(false);
        for (JCheckBox c : new JCheckBox[]{ caseSensitive, regex, inScope, negative, dynamic }) { optionRow.add(c); optionRow.add(Box.createHorizontalStrut(12)); }
        JPanel s = Sections.column(0, Sections.caption(I18n.t("Search")), termRow, optionRow);
        JPanel locRow = new JPanel(new GridLayout(2, 2, 12, 2));
        locRow.setOpaque(false);
        locRow.add(reqHeaders); locRow.add(respHeaders); locRow.add(reqBody); locRow.add(respBody);
        JPanel loc = Sections.column(0, Sections.caption(I18n.t("Locations")), locRow);
        JPanel north = new JPanel(new BorderLayout(30, 0));
        north.setOpaque(false);
        north.add(s, BorderLayout.WEST);
        north.add(loc, BorderLayout.CENTER);
        // "Dynamic update": the search is run again as new items arrive, while the window is open.
        javax.swing.Timer again = new javax.swing.Timer(2000, e -> { if (dynamic.isSelected() && isShowing() && ctx.store().all().size() != searched) run(); });
        again.start();
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) { again.stop(); }
        });
        root.add(north, BorderLayout.NORTH);

        Ui.styleTable(table);
        // The rows' right-click menu, as in the history: send to a tool, scan, copy, save the selected items.
        new osertsuite.proxy.HistoryContextMenu(ctx, table, r -> r >= 0 && r < results.size() ? results.get(r) : null, null).install();
        Ui.distributeWidths(table, 70, 200, 420, 60, 70);
        Ui.centerCells(table);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, Ui.scroll(table), detailPane());
        split.setDividerSize(1);
        Ui.balance(split, 0.45);
        root.add(split, BorderLayout.CENTER);
        root.add(count, BorderLayout.SOUTH);

        go.addActionListener(e -> run());
        term.addActionListener(e -> run());
        // Drawn again only when another result is chosen: the table fills while a search runs.
        RowSelection.watch(table, r -> r >= 0 && r < results.size() ? results.get(r) : null, this::showSelected);

        setContentPane(root);
        // The options and the locations sit side by side above the table; narrower than they need, a tick box loses its text.
        int needs = north.getPreferredSize().width + 20;
        setMinimumSize(new Dimension(needs, 400));
        setSize(Math.max(1000, needs), 700);
        setLocationRelativeTo(ctx.frame());
    }

    private JComponent detailPane() {
        JSplitPane sp = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, reqView, respView);
        sp.setDividerSize(1);
        Ui.balance(sp, 0.5);
        return sp;
    }

    private void run() {
        results.clear();
        String t = term.getText();
        if (!t.isEmpty()) {
            osertsuite.core.GuardedPattern p = null;
            if (regex.isSelected()) {
                p = osertsuite.core.GuardedPattern.forTerm(t, caseSensitive.isSelected());
                if (p == null) {
                    JOptionPane.showMessageDialog(this, I18n.t("Invalid regex: {0}", t), I18n.t("Search"), JOptionPane.ERROR_MESSAGE);
                    return;
                }
            }
            java.util.List<LogEntry> all = ctx.store().all();
            searched = all.size();
            for (LogEntry e : all) {
                if (inScope.isSelected() && !ctx.scope().isInScope(e)) continue;
                if (wanted(matches(e, t, p), negative.isSelected())) results.add(e);
            }
        }
        model.fireTableDataChanged();
        count.setText(results.size() + (results.size() == 1 ? " result" : " results"));
    }

    /** How many items the last search looked through, so a dynamic search knows when there is more. */
    private int searched;

    /** A negative search keeps the items the term is not in. */
    static boolean wanted(boolean found, boolean negative) { return found != negative; }

    private boolean matches(LogEntry e, String t, osertsuite.core.GuardedPattern p) {
        return hit(e.request() == null ? null : e.request().headerText(), reqHeaders.isSelected(), t, p)
            || hit(e.request() == null ? null : e.request().bodyText(), reqBody.isSelected(), t, p)
            || hit(e.response() == null ? null : e.response().headerText(), respHeaders.isSelected(), t, p)
            || hit(e.response() == null ? null : e.response().bodyText(), respBody.isSelected(), t, p);
    }

    private boolean hit(String hay, boolean enabled, String t, osertsuite.core.GuardedPattern p) {
        if (!enabled || hay == null) return false;
        if (p != null) return p.find(hay);
        return caseSensitive.isSelected() ? hay.contains(t)
                : hay.toLowerCase(java.util.Locale.ROOT).contains(t.toLowerCase(java.util.Locale.ROOT));
    }



    private void showSelected() {
        int i = table.getSelectedRow();
        if (i < 0 || i >= results.size()) return;
        LogEntry e = results.get(i);
        reqView.setMessage(e.service(), e.request() == null ? new HttpMessage(new byte[0]) : e.request().copy());
        respView.setMessage(e.service(), e.response() == null ? new HttpMessage(new byte[0]) : e.response().copy(),
                e.request());
    }

    private class Model extends AbstractTableModel {
        private final String[] cols = {"Source", "Host", "URL", "Status", "Length"};
        @Override public int getRowCount() { return results.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Object getValueAt(int r, int c) {
            LogEntry e = results.get(r);
            return switch (c) {
                case 0 -> e.tool();
                case 1 -> e.service().url();
                case 2 -> e.pathAndQuery();
                case 3 -> e.status() == 0 ? "" : String.valueOf(e.status());
                default -> e.responseLen() == 0 ? "" : String.valueOf(e.responseLen());
            };
        }
    }
}
