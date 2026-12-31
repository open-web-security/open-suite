package osertsuite.session;


import osertsuite.i18n.I18n;
import osertsuite.core.HttpMessage;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.proxy.HistoryFilter;
import osertsuite.proxy.HistoryModel;
import osertsuite.ui.MessageEditor;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * The macro recorder: the Proxy history, to choose the requests a macro sends. The rows chosen become the macro's items in the
 * order the history holds them. It reads the history and sends nothing.
 */
public final class MacroRecorder extends JDialog {

    private final SuiteContext ctx;
    private final HistoryModel model = new HistoryModel("proxy");
    private final JTable table = new JTable(model);
    private final HistoryFilter filter = HistoryFilter.proxyDefaults();
    private final JButton filterBar = Ui.filterButton();
    private final JTextField search = Ui.searchField(18);
    private final JButton intercept = Ui.button(I18n.t("Intercept is off"));
    private final MessageEditor request = new MessageEditor(null, MessageEditor.REQUEST, false);
    private final MessageEditor response = new MessageEditor(null, MessageEditor.RESPONSE, false);
    private List<LogEntry> chosen;

    /** Show the recorder over {@code owner}; the requests chosen, in history order, or null when it was cancelled. */
    public static List<LogEntry> choose(Window owner, SuiteContext ctx, String macroName) {
        MacroRecorder r = new MacroRecorder(owner, ctx, macroName);
        r.setVisible(true);
        return r.chosen;
    }

    MacroRecorder(Window owner, SuiteContext ctx, String macroName) {
        super(owner, osertsuite.i18n.I18n.t("Macro Recorder - {0}", macroName), ModalityType.APPLICATION_MODAL);
        this.ctx = ctx;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JLabel heading = Ui.heading(I18n.t("Macro recorder"));
        JTextArea what = Ui.note(I18n.t("Choose the requests the macro sends from the Proxy history, then click OK. "
                + "To make new ones with the browser now, interception must be off."));
        Ui.sizeNote(what, Ui.em(560));
        intercept.addActionListener(e -> {
            Boolean on = ctx.interceptOn();
            if (on != null) ctx.switchIntercept(!on);
            showIntercept();
        });
        showIntercept();
        JPanel head = new JPanel(new BorderLayout(16, 6));
        head.setOpaque(false);
        head.add(heading, BorderLayout.NORTH);
        head.add(what, BorderLayout.CENTER);
        JPanel side = new JPanel(new BorderLayout());
        side.setOpaque(false);
        side.add(intercept, BorderLayout.NORTH);
        head.add(side, BorderLayout.EAST);

        filter.scope = ctx.scope();
        filterBar.addActionListener(e -> osertsuite.proxy.FilterDialog.forProxyHistory(this, filter, this::refilter).setVisible(true));
        Ui.onEdit(search, this::refilter);
        JPanel bar = Ui.filterBar(filterBar, search);

        Ui.styleTable(table);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setRowSorter(new osertsuite.ui.NumberSorter<>(model));
        // The columns that tell requests apart get the room; the rest stay narrow, as the table fits the window.
        int[] widths = {40, 170, 60, 240, 50, 50, 80, 60, 70, 60, 120, 60, 40, 60, 60, 60, 60, 60};
        for (int i = 0; i < widths.length && i < table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        model.reload(ctx.store().all());
        refilter();
        osertsuite.ui.RowSelection.watch(table, r -> model.at(r), this::showChosen);

        // The chosen row's request and response side by side.
        JSplitPane message = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, request, response);
        message.setDividerSize(1);
        Ui.balance(message, 0.5);

        JPanel top = new JPanel(new BorderLayout(0, 10));
        top.setOpaque(false);
        top.add(head, BorderLayout.NORTH);
        top.add(bar, BorderLayout.CENTER);
        top.setBorder(Ui.pad(14, 16, 4, 16));
        JScrollPane rows = Ui.scrollPlain(table);
        rows.setBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, Theme.BORDER));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, rows, message);
        split.setDividerSize(1);
        Ui.balance(split, 0.5);

        JButton ok = Ui.primaryButton(I18n.t("OK"), I18n.t("Use the chosen requests as the macro's items"));
        JButton cancel = Ui.button(I18n.t("Cancel"));
        ok.addActionListener(e -> { chosen = chosenRows(); dispose(); });
        cancel.addActionListener(e -> dispose());
        getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        Ui.sameSize(ok, cancel);
        JPanel foot = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 10));
        foot.setOpaque(false);
        foot.add(ok);
        foot.add(cancel);

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG);
        root.add(top, BorderLayout.NORTH);
        root.add(split, BorderLayout.CENTER);
        root.add(foot, BorderLayout.SOUTH);
        setContentPane(root);
        setSize(Ui.em(800), Ui.em(690));
        setLocationRelativeTo(owner);
    }

    private void showIntercept() {
        Boolean on = ctx.interceptOn();
        intercept.setText(Boolean.TRUE.equals(on) ? I18n.t("Intercept is on") : I18n.t("Intercept is off"));
        intercept.setEnabled(on != null);
    }

    private void refilter() {
        filter.urlSearch = search.getText().strip();
        model.setFilter(filter::test);
        filterBar.setText(I18n.t("Filter settings: {0}", filter.displaySummary()));
    }

    private void showChosen() {
        int r = table.getSelectedRow();
        LogEntry e = r < 0 ? null : model.at(table.convertRowIndexToModel(r));
        request.setMessage(e == null ? null : e.service(), e == null || e.request() == null ? new HttpMessage(new byte[0]) : e.request().copy());
        response.setMessage(e == null ? null : e.service(), e == null || e.response() == null ? new HttpMessage(new byte[0]) : e.response().copy(),
                e == null ? null : e.request());
    }

    /** The chosen rows' items, in the order the history holds them. */
    List<LogEntry> chosenRows() {
        List<LogEntry> out = new ArrayList<>();
        for (int v : table.getSelectedRows()) {
            LogEntry e = model.at(table.convertRowIndexToModel(v));
            if (e != null) out.add(e);
        }
        out.sort(java.util.Comparator.comparingInt(LogEntry::number));
        return out;
    }

    /** For tests: the table, to choose rows in. */
    JTable table() { return table; }
}
