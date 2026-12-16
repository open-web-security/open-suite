package opensuite.proxy;

import opensuite.ui.Theme;
import opensuite.ui.Ui;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.function.Supplier;

/**
 * The box behind "Try this rule" in the rule editor: a sample on the left that can be typed over, what the rule makes of it on
 * the right, and a line saying what happened. It follows the sample as it is typed. The rule is read from the editor each time,
 * so it can be changed and tried again without leaving.
 */
final class RuleTrialDialog {
    private RuleTrialDialog() {}

    /** The sample last used for a kind of rule, so that reopening the box does not lose it. */
    private static final java.util.Map<String, String> LAST = new java.util.concurrent.ConcurrentHashMap<>();

    static void show(Component parent, Supplier<MatchReplaceRule> current) {
        MatchReplaceRule first = current.get();
        String kind = first.type;
        JTextArea sample = area(true);
        sample.setText(LAST.getOrDefault(kind, RuleTrial.sampleFor(kind)));
        sample.setCaretPosition(0);
        JTextArea output = area(false);
        JLabel note = new JLabel(" ");
        note.setFont(Ui.PLAIN);

        int[] latest = {0};
        Runnable refresh = () -> {
            int mine = ++latest[0];
            String text = sample.getText();
            MatchReplaceRule rule = current.get();
            LAST.put(kind, text);
            note.setText("Trying...");
            new SwingWorker<RuleTrial.Outcome, Void>() {
                @Override protected RuleTrial.Outcome doInBackground() { return RuleTrial.run(rule, text); }
                @Override protected void done() {
                    if (mine != latest[0]) return;   // typed over since: a newer answer is on its way
                    try {
                        RuleTrial.Outcome o = get();
                        output.setText(o.output());
                        output.setCaretPosition(0);
                        note.setText("<html>" + o.note().replace("&", "&amp;").replace("<", "&lt;") + "</html>");
                        note.setForeground(o.changed() ? Theme.OK : Theme.MUTED);
                    } catch (Exception e) {
                        note.setText("The rule could not be tried.");
                    }
                }
            }.execute();
        };
        sample.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refresh.run(); }
            @Override public void removeUpdate(DocumentEvent e) { refresh.run(); }
            @Override public void changedUpdate(DocumentEvent e) { refresh.run(); }
        });

        JPanel panes = new JPanel(new GridLayout(1, 2, 12, 0));
        panes.setOpaque(false);
        panes.add(titled("Sample (type over it)", sample));
        panes.add(titled("After the rule", output));
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setOpaque(false);
        body.add(panes, BorderLayout.CENTER);
        body.add(note, BorderLayout.SOUTH);
        body.setPreferredSize(new Dimension(820, 380));
        refresh.run();
        JOptionPane.showMessageDialog(parent, body, "Try this rule", JOptionPane.PLAIN_MESSAGE);
        latest[0]++;   // answers still on their way go nowhere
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
