package osertsuite.extensions;


import osertsuite.i18n.I18n;
import osertsuite.script.EnabledScripts;
import osertsuite.script.Samples;
import osertsuite.script.ScanChecks;
import osertsuite.script.ScriptKind;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What the Custom scan checks tab adds to the script library: a tick that
 * switches a check on, what the check has done lately, trying it on the history
 * and removing what it found. The library panel offers it the script that is
 * open; everything about scan checks is here.
 */
final class ScanCheckControls implements LibraryExtras {

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    static final String REMOVE_DEFAULT = "Cancel";

    private final ScanChecks checks;
    private final EnabledScripts enabled;
    private Host host;

    private final JTextArea status = Ui.note("");
    private final JLabel liveLine = Ui.label("");
    private final JButton runHistory = Ui.button(I18n.t("run on history")), removeFindings = Ui.button(I18n.t("remove 0 findings"));
    private AtomicBoolean historyStop;                                  // the run on history under way, or null
    private final Timer refresher = new Timer(1000, e -> tick());       // what the checks have done lately
    private final Timer typing = new Timer(150, e -> update());         // a burst of keystrokes is one update
    /** Asks whether to remove a check's findings; the dialog unless a test has put its own here. */
    java.util.function.BiPredicate<String, Integer> confirmRemove = this::askToRemove;

    ScanCheckControls(ScanChecks checks) {
        this.checks = checks;
        this.enabled = checks.enabled();
        typing.setRepeats(false);
        runHistory.addActionListener(e -> runOrStop());
        removeFindings.addActionListener(e -> removeSelected());
    }

    @Override public void attach(Host host) { this.host = host; }

    // ---- the tick

    @Override public boolean ticks() { return true; }

    @Override public String tickTip() { return "off until you tick it; changes saved outside this editor switch it off"; }

    @Override public boolean isOn(String name, String text) { return enabled.isEnabled(name, text); }

    @Override public void setOn(String name, String text, boolean on) {
        if (on) enabled.enable(name, text); else enabled.disable(name);
        checks.libraryChanged(name);   // the next message sees it, and a check that switched itself off is given another chance
        update();
    }

    @Override public String label(String name, String text) {
        return checks.status(name).switchedOff() && !enabled.isEnabled(name, text) ? name + "  off" : name;
    }

    @Override public void saved(String name, String text, boolean known) {
        // Saved from here, so a check that was on stays on as this text; a new name is a new script, and off,
        // also where it takes the place of one that was on.
        if (known) enabled.repin(name, text); else enabled.disable(name);
        checks.libraryChanged(name);
    }

    @Override public void listed(Set<String> names) {
        // A script that is gone, or was renamed, is no longer switched on.
        enabled.prune(names);
        checks.libraryChanged(null);
    }

    // ---- under the editor

    @Override public JComponent footer() {
        status.setForeground(Theme.MUTED);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        buttons.setOpaque(false);
        buttons.add(runHistory);
        buttons.add(removeFindings);
        return Ui.vbox(liveLine, status, buttons);
    }

    @Override public String starter() { return Samples.SCAN_CHECKS.values().iterator().next(); }

    @Override public List<JComponent> emptyButtons() {
        JButton samples = Ui.primaryButton(I18n.t("Add sample"), I18n.t("add the sample check to the library"));
        samples.addActionListener(e -> addSamples());
        return List.of(samples);
    }

    @Override public void opened() { update(); }

    @Override public void editorChanged() {
        updateRunButton();      // cheap, and the button must be right at once
        typing.restart();       // the rest waits for a pause in the typing
    }

    @Override public void showing(boolean on) {
        if (on) refresher.start(); else refresher.stop();
    }

    /** Once a second while the tab is up: the ticks and names of the rows, and the box under the editor. */
    private void tick() {
        if (host == null || !host.component().isShowing()) return;
        host.refreshRows();
        update();
    }

    private boolean changed(ScriptLibraryPanel.Script s) { return !host.editorText().equals(host.savedText(s)); }

    /** Bring the box under the editor, and the two buttons, up to date. */
    void update() {
        if (host == null) return;
        liveLine.setText(checks.isLive() ? "" : "live audit is off: proxied traffic is not checked");
        liveLine.setForeground(Theme.MUTED);
        ScriptLibraryPanel.Script s = host.editing();
        boolean running = historyStop != null;
        if (s == null) {
            status.setText(I18n.t("save the script to try it on the history"));
            runHistory.setEnabled(false);
            runHistory.setToolTipText(I18n.t("save first: checks run the saved script"));
            removeFindings.setText(I18n.t("remove 0 findings"));
            removeFindings.setEnabled(false);
            return;
        }
        ScanChecks.Status st = checks.status(s.name());
        boolean on = enabled.isEnabled(s.name(), host.savedText(s));
        boolean held = checks.paused();
        status.setForeground(held || st.switchedOff() && !on ? Ui.ERROR_RED : Theme.MUTED);
        status.setText((held ? "scripts that could not be stopped are still running: checking is paused\n" : "") + describe(st, on));
        status.setToolTipText("not checked: " + checks.dropped() + " dropped (the queue was full or checking was paused), "
                + checks.skipped() + " too large (over 2 MB decoded)");
        int n = checks.findingCount(s.name());
        removeFindings.setText("remove " + n + (n == 1 ? " finding" : " findings"));
        removeFindings.setEnabled(n > 0 && !running);
        updateRunButton();
    }

    private void updateRunButton() {
        ScriptLibraryPanel.Script s = host == null ? null : host.editing();
        boolean unsaved = s == null || changed(s);
        boolean running = historyStop != null;
        runHistory.setEnabled(running || !unsaved);
        runHistory.setToolTipText(running ? "stop the run" : unsaved ? "save first: checks run the saved script"
                : "run this check on the in-scope proxy and crawl history");
    }

    static String describe(ScanChecks.Status st, boolean on) {
        boolean off = st.switchedOff() && !on;
        StringBuilder b = new StringBuilder();
        if (off) b.append("switched off at ").append(CLOCK.format(Instant.ofEpochMilli(st.offAt()))).append(": ").append(st.offReason()).append(".\n");
        if (st.lastRunAt() == 0) b.append("not run yet");
        else {
            b.append("last run ").append(CLOCK.format(Instant.ofEpochMilli(st.lastRunAt()))).append(" on ").append(st.lastScope())
                    .append(": ").append(st.checked()).append(" checked, ").append(st.findings()).append(st.findings() == 1 ? " finding, " : " findings, ")
                    .append(st.failed()).append(" failed");
        }
        if (!st.lastError().isEmpty() && !off) b.append("\nlast error: ").append(st.lastError());
        if (off) b.append("\ntick Enabled to switch it on again");
        return b.toString();
    }

    // ---- trying it, and taking back what it found

    /** Run the open check on the history, or stop the run under way. Runs on the event thread. */
    void runOrStop() {
        if (historyStop != null) { historyStop.set(true); return; }
        ScriptLibraryPanel.Script s = host.editing();
        if (s == null || changed(s)) return;
        AtomicBoolean stop = new AtomicBoolean();
        historyStop = stop;
        runHistory.setText(I18n.t("stop"));
        update();
        Thread t = new Thread(() -> {
            try {
                checks.runOnHistory(s.name(), stop::get);
            } finally {
                // Whatever the run did, the button must not stay on "stop".
                SwingUtilities.invokeLater(() -> {
                    historyStop = null;
                    runHistory.setText(I18n.t("run on history"));
                    update();
                });
            }
        }, "osertsuite-run-on-history");
        t.setDaemon(true);
        t.start();
    }

    /** True while a run on the history is under way. */
    boolean running() { return historyStop != null; }

    private void removeSelected() {
        ScriptLibraryPanel.Script s = host.editing();
        if (s == null) return;
        int n = checks.findingCount(s.name());
        if (n == 0 || !confirmRemove.test(s.name(), n)) return;
        checks.removeFindings(s.name());
        update();
    }

    static String removeQuestion(String name, int count) {
        return "Remove the " + count + (count == 1 ? " finding" : " findings") + " raised by \"" + name + "\"? This cannot be undone.";
    }

    private boolean askToRemove(String name, int count) {
        String[] options = {"Remove", REMOVE_DEFAULT};
        return JOptionPane.showOptionDialog(host.component(), removeQuestion(name, count), I18n.t("Remove findings"), JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, REMOVE_DEFAULT) == 0;
    }

    private void addSamples() {
        Path dir = ScriptKind.SCAN_CHECK.dir(ScriptKind.root());
        try {
            Files.createDirectories(dir);
            for (var e : Samples.SCAN_CHECKS.entrySet()) {
                Path f = dir.resolve(e.getKey() + ".java");
                if (!Files.exists(f)) Files.writeString(f, e.getValue());
            }
        } catch (IOException e) {
            JOptionPane.showMessageDialog(host.component(), I18n.t("Could not write the sample: {0}", e.getMessage()), I18n.t("Add sample"), JOptionPane.ERROR_MESSAGE);
        }
        host.reload();
    }

    // What the tests look at.
    JButton runButton() { return runHistory; }
    JButton removeButton() { return removeFindings; }
    String statusText() { return status.getText(); }
    String liveText() { return liveLine.getText(); }
    String statusTip() { return status.getToolTipText() == null ? "" : status.getToolTipText(); }
}
