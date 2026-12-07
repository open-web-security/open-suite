package opensuite.repeater;

import opensuite.race.Outcome;
import opensuite.race.RaceAnalysis;
import opensuite.race.Round;
import opensuite.race.Signature;
import opensuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * What a group send produced, as it arrives: a summary of the answers that were the same, and a table
 * of every request of every round. Choosing a summary line shows only its rows; choosing a row shows
 * that tab. The window only displays; the controller owns the run.
 */
final class RaceResultsWindow extends JDialog {

    private static final String[] COLUMNS = {"Round", "Tab", "Order", "Status", "Length", "Time (ms)", "Note"};

    /** One line of the summary: a group of identical answers (its key is set) or a plain line. */
    private record Entry(String text, int round, String key) {
        @Override public String toString() { return text; }
    }

    private final List<Outcome> all = new ArrayList<>();
    private final List<Outcome> shown = new ArrayList<>();
    private final DefaultListModel<Entry> summary = new DefaultListModel<>();
    private final JList<Entry> summaryList = new JList<>(summary);
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JLabel progress = Ui.label(" ");
    private final JLabel footnote = Ui.label(" ");
    private final JButton again = Ui.button("Send again");
    private final JButton stop = Ui.button("Cancel");
    private final JButton showAll = Ui.button("Show all");
    private final Signature signature = Signature.statusLengthBody();
    private final Consumer<Outcome> onSelect;
    private boolean running = true;

    RaceResultsWindow(Frame owner, int perRound, int rounds, Consumer<Outcome> onSelect, Runnable onCancel, Runnable onAgain) {
        super(owner, "Group send results", false);
        this.onSelect = onSelect;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { stop.doClick(); }
        });
        stop.addActionListener(e -> {
            if (running) onCancel.run();
            else dispose();
        });
        again.setEnabled(false);
        again.addActionListener(e -> onAgain.run());
        showAll.addActionListener(e -> summaryList.clearSelection());

        summaryList.setFont(Ui.PLAIN);
        summaryList.setVisibleRowCount(5);
        summaryList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        summaryList.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) refilter(); });
        table.setFont(Ui.PLAIN);
        table.setAutoCreateRowSorter(false);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setDefaultRenderer(Object.class, new Cells());
        int[] widths = {55, 90, 55, 70, 70, 80, 300};
        for (int c = 0; c < widths.length; c++) table.getColumnModel().getColumn(c).setPreferredWidth(widths[c]);
        table.getSelectionModel().addListSelectionListener(e -> {
            int row = table.getSelectedRow();
            if (!e.getValueIsAdjusting() && row >= 0 && row < shown.size()) onSelect.accept(shown.get(row));
        });

        JPanel top = new JPanel(new BorderLayout(6, 0));
        top.add(new JScrollPane(summaryList), BorderLayout.CENTER);
        JPanel side = new JPanel(new BorderLayout());
        side.add(showAll, BorderLayout.NORTH);
        top.add(side, BorderLayout.EAST);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(again);
        buttons.add(stop);
        JPanel foot = new JPanel(new BorderLayout());
        foot.add(Ui.vbox(progress, footnote), BorderLayout.CENTER);
        foot.add(buttons, BorderLayout.EAST);
        JPanel root = new JPanel(new BorderLayout(0, 6));
        root.setBorder(Ui.pad(8, 8, 8, 8));
        root.add(top, BorderLayout.NORTH);
        root.add(new JScrollPane(table), BorderLayout.CENTER);
        root.add(foot, BorderLayout.SOUTH);
        setContentPane(root);
        getRootPane().registerKeyboardAction(e -> stop.doClick(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        progress.setText("Round 0 of " + rounds + ", sending " + perRound + " requests...");
        setSize(720, 460);
        setLocationRelativeTo(owner);
    }

    /** Add a finished round to the summary and the table. */
    void addRound(Round round) {
        List<Outcome> sorted = new ArrayList<>(round.outcomes());
        sorted.sort((a, b) -> Integer.compare(a.order() == 0 ? Integer.MAX_VALUE : a.order(), b.order() == 0 ? Integer.MAX_VALUE : b.order()));
        all.addAll(sorted);
        for (RaceAnalysis.Group g : RaceAnalysis.groups(round, signature)) {
            summary.addElement(new Entry("Round " + round.number() + ":  " + g.count() + " x " + g.label(), round.number(), g.key()));
        }
        String spread = round.spreadMillis() < 0 ? "release spread not measured for this method"
                : String.format("released within %.1f ms", round.spreadMillis());
        summary.addElement(new Entry("Round " + round.number() + ":  " + spread + (round.timedOut() ? " (some requests were not ready in time)" : ""), round.number(), null));
        refilter();
    }

    void progress(String text) { progress.setText(text); }

    void footnote(String text) { footnote.setText(text.isBlank() ? " " : text); }

    /** The run is over: the cancel button becomes Close and the run can be repeated. */
    void finished(String text) {
        running = false;
        stop.setText("Close");
        again.setEnabled(true);
        progress.setText(text);
    }

    /** A new run begins in the same window. */
    void restart(String text) {
        running = true;
        stop.setText("Cancel");
        again.setEnabled(false);
        all.clear();
        summary.clear();
        refilter();
        progress.setText(text);
    }

    int rowCount() { return shown.size(); }
    int totalRows() { return all.size(); }
    List<String> summaryLines() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < summary.size(); i++) out.add(summary.get(i).text());
        return out;
    }
    JButton stopButton() { return stop; }
    JButton againButton() { return again; }
    void chooseSummary(int index) { summaryList.setSelectedIndex(index); }
    Outcome outcomeAt(int row) { return shown.get(row); }
    void chooseRow(int index) { table.setRowSelectionInterval(index, index); }

    private void refilter() {
        Entry pick = summaryList.getSelectedValue();
        shown.clear();
        for (Outcome o : all) {
            if (pick == null || pick.key() == null && pick.round() == o.round()
                    || pick.key() != null && pick.round() == o.round() && pick.key().equals(signature.key(o.result() != null ? o.result() : failed(o)))) {
                shown.add(o);
            }
        }
        model.fireTableDataChanged();
    }

    private static opensuite.core.HttpClient.Result failed(Outcome o) {
        opensuite.core.HttpClient.Result r = new opensuite.core.HttpClient.Result();
        r.error = o.error() == null ? "" : o.error();
        return r;
    }

    private final class Model extends AbstractTableModel {
        @Override public int getRowCount() { return shown.size(); }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int c) { return COLUMNS[c]; }
        @Override public Object getValueAt(int row, int col) {
            Outcome o = shown.get(row);
            return switch (col) {
                case 0 -> o.round();
                case 1 -> o.label();
                case 2 -> o.order() == 0 ? "" : String.valueOf(o.order());
                case 3 -> o.answered() ? String.valueOf(o.result().response.statusCode()) : "failed";
                case 4 -> o.answered() ? String.valueOf(o.result().response.length()) : "";
                case 5 -> String.valueOf(o.millis());
                default -> o.answered() ? "" : o.error() == null ? "" : o.error();
            };
        }
    }

    /** Failed rows in red, as text as well as colour. */
    private final class Cells extends DefaultTableCellRenderer {
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int row, int col) {
            Component c = super.getTableCellRendererComponent(t, v, sel, focus, row, col);
            boolean failed = row < shown.size() && !shown.get(row).answered();
            if (!sel) c.setForeground(failed ? Ui.ERROR_RED : t.getForeground());
            return c;
        }
    }
}
