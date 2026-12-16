package opensuite.proxy;

import opensuite.ui.Theme;
import opensuite.ui.Ui;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.util.List;
import java.util.function.Supplier;

/**
 * The box behind "Try this rule" in the rule editor: a sample on the left that can be typed over, what the rule makes of it on
 * the right, and a line saying what happened. It stays open beside the rule editor and follows both: type in the sample, or change
 * the rule's fields (the ones given as {@code watched}), and the result is made again a moment later.
 */
final class RuleTrialDialog {
    private RuleTrialDialog() {}

    /** The sample last used for a kind of rule, so that reopening the box does not lose it. */
    private static final java.util.Map<String, String> LAST = new java.util.concurrent.ConcurrentHashMap<>();
    /** The box that is open, if any: one at a time. */
    private static JDialog open;
    /** How long after the last change the result is made again, so that typing does not start a trial for every key. */
    static final int PAUSE_MILLIS = 300;

    /**
     * @param parent  the window the box belongs to (the rule editor, which is itself a dialog: the box is owned by it, so both can be used)
     * @param current the rule as the editor holds it now
     * @param watched the editor's fields; a change in any of them makes the result again
     * @return the box, shown
     */
    static JDialog show(Component parent, Supplier<MatchReplaceRule> current, List<? extends JComponent> watched) {
        if (open != null && open.isDisplayable()) { open.toFront(); return open; }
        MatchReplaceRule first = current.get();
        String kind = first.type;
        JTextArea sample = area(true);
        sample.setText(LAST.getOrDefault(kind, RuleTrial.sampleFor(kind)));
        sample.setCaretPosition(0);
        JTextArea output = area(false);
        JTextArea note = new JTextArea(2, 40);
        note.setEditable(false);
        note.setLineWrap(true);
        note.setWrapStyleWord(true);
        note.setOpaque(false);
        note.setFont(Ui.PLAIN);
        note.setBorder(null);

        int[] latest = {0};
        Runnable now = () -> {
            int mine = ++latest[0];
            String text = sample.getText();
            MatchReplaceRule rule = current.get();
            LAST.put(kind, text);
            note.setForeground(Theme.MUTED);
            note.setText("Trying...");
            new SwingWorker<RuleTrial.Outcome, Void>() {
                @Override protected RuleTrial.Outcome doInBackground() { return RuleTrial.run(rule, text); }
                @Override protected void done() {
                    if (mine != latest[0]) return;   // changed since: a newer answer is on its way
                    try {
                        RuleTrial.Outcome o = get();
                        output.setText(o.output());
                        output.setCaretPosition(0);
                        note.setText(o.note());
                        note.setForeground(o.changed() ? Theme.OK : Theme.TEXT);
                    } catch (Exception e) {
                        note.setForeground(Theme.TEXT);
                        note.setText("The rule could not be tried.");
                    }
                }
            }.execute();
        };
        Timer pause = new Timer(PAUSE_MILLIS, e -> now.run());
        pause.setRepeats(false);
        Runnable changed = pause::restart;
        sample.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { changed.run(); }
            @Override public void removeUpdate(DocumentEvent e) { changed.run(); }
            @Override public void changedUpdate(DocumentEvent e) { changed.run(); }
        });
        for (JComponent w : watched) {
            if (w instanceof JTextComponent t) t.getDocument().addDocumentListener(new DocumentListener() {
                @Override public void insertUpdate(DocumentEvent e) { changed.run(); }
                @Override public void removeUpdate(DocumentEvent e) { changed.run(); }
                @Override public void changedUpdate(DocumentEvent e) { changed.run(); }
            });
            else if (w instanceof AbstractButton b) b.addActionListener(e -> changed.run());
            else if (w instanceof JComboBox<?> c) c.addActionListener(e -> changed.run());
        }

        JPanel panes = new JPanel(new GridLayout(1, 2, 12, 0));
        panes.setOpaque(false);
        panes.add(titled("Sample (type over it)", sample));
        panes.add(titled("After the rule", output));
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setBorder(Ui.pad(10, 10, 10, 10));
        body.add(panes, BorderLayout.CENTER);
        body.add(note, BorderLayout.SOUTH);

        Window owner = parent == null ? null : parent instanceof Window w ? w : SwingUtilities.getWindowAncestor(parent);
        JDialog d = new JDialog(owner, "Try this rule", Dialog.ModalityType.MODELESS);
        d.setContentPane(body);
        d.setSize(860, 420);
        d.setLocationRelativeTo(owner);
        d.getRootPane().registerKeyboardAction(e -> d.dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        d.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) { latest[0]++; pause.stop(); open = null; }
            @Override public void windowOpened(java.awt.event.WindowEvent e) { sample.requestFocusInWindow(); }
        });
        open = d;
        now.run();
        d.setVisible(true);
        return d;
    }

    private static JTextArea area(boolean editable) {
        JTextArea a = new JTextArea();
        a.setFont(new Font(Font.MONOSPACED, Font.PLAIN, Ui.PLAIN.getSize()));
        a.setEditable(editable);
        a.setLineWrap(true);
        a.setWrapStyleWord(false);
        return a;
    }

    private static JComponent titled(String title, JTextArea area) {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setOpaque(false);
        p.add(Ui.bold(title), BorderLayout.NORTH);
        p.add(Ui.scroll(area), BorderLayout.CENTER);
        return p;
    }
}
