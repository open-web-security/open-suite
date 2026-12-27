package opensuite.session;

import opensuite.core.HttpMessage;
import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;
import opensuite.proxy.HistoryFilter;
import opensuite.proxy.HistoryModel;
import opensuite.ui.MessageEditor;
import opensuite.ui.Theme;
import opensuite.ui.Ui;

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
    private final JButton filterBar = Ui.button("");
    private final JTextField search = Ui.field("", 18);
    private final JButton intercept = Ui.button("Intercept is off");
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
        super(owner, "Macro Recorder - " + macroName, ModalityType.APPLICATION_MODAL);
        this.ctx = ctx;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JLabel heading = Ui.heading("Macro recorder");
        JTextArea what = Ui.note("Choose the requests in the Proxy history that the macro sends, then click OK. They are sent in the "
                + "order the history holds them. To make new ones with the browser now, interception must be off.");
        Ui.sizeNote(what, 640);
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
        filterBar.setHorizontalAlignment(SwingConstants.LEFT);
        filterBar.addActionListener(e -> opensuite.proxy.FilterDialog.forProxyHistory(this, filter, this::refilter).setVisible(true));
        search.putClientProperty("JTextField.placeholderText", "Search");
        Ui.onEdit(search, this::refilter);
        JPanel bar = new JPanel(new BorderLayout(10, 0));
        bar.setOpaque(false);
        bar.add(filterBar, BorderLayout.CENTER);
        bar.add(search, BorderLayout.EAST);

        Ui.styleTable(table);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setRowSorter(new opensuite.ui.NumberSorter<>(model));
        model.reload(ctx.store().all());
        refilter();
        opensuite.ui.RowSelection.watch(table, r -> model.at(r), this::showChosen);

        JTabbedPane message = new JTabbedPane();
        message.addTab("Request", request);
        message.addTab("Response", response);

        JPanel top = opensuite.ui.Sections.column(12, head, bar);
        top.setBorder(Ui.pad(14, 16, 8, 16));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, Ui.scroll(table), message);
        split.setDividerSize(1);
        Ui.balance(split, 0.5);

        JButton ok = Ui.primaryButton("OK", "Use the chosen requests as the macro's items");
        JButton cancel = Ui.button("Cancel");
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
        intercept.setText(Boolean.TRUE.equals(on) ? "Intercept is on" : "Intercept is off");
        intercept.setEnabled(on != null);
    }

    private void refilter() {
        filter.urlSearch = search.getText().strip();
        model.setFilter(filter::test);
        filterBar.setText("Filter settings: " + filter.summary());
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
