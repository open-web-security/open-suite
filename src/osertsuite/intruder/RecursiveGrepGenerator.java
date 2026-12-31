package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.util.List;

/** Each payload after the first is taken from the response to the one before. The panel for {@link RecursiveGrepChain}. */
class RecursiveGrepGenerator extends AbstractGenerator {

    private final JTextField initial = Ui.field("");
    private final JTextField startAfter = Ui.field("");
    private final JTextField endAt = Ui.field("");
    private final JTextField regex = Ui.field("");
    private final JTextField max = Ui.shortField(String.valueOf(RecursiveGrepChain.DEFAULT_LIMIT));
    private final JCheckBox stopOnDuplicate = Ui.check(I18n.t("Stop if the same payload comes twice in a row"), true);
    private final JCheckBox excludeHeaders = Ui.check(I18n.t("Exclude HTTP headers"), false);
    private final JPanel panel;

    RecursiveGrepGenerator() {
        DocumentListener dl = new DocumentListener() {
            public void insertUpdate(DocumentEvent e)  { fire(); }
            public void removeUpdate(DocumentEvent e)  { fire(); }
            public void changedUpdate(DocumentEvent e) { fire(); }
        };
        for (JTextField f : new JTextField[] {initial, startAfter, endAt, regex, max}) f.getDocument().addDocumentListener(dl);
        stopOnDuplicate.addActionListener(e -> fire());
        excludeHeaders.addActionListener(e -> fire());
        regex.putClientProperty("JTextField.placeholderText", I18n.t("Instead of the two above: the first group is the payload"));
        panel = Ui.vbox(
                Ui.form(I18n.t("Initial payload:"), initial,
                        I18n.t("Next payload starts after:"), startAfter,
                        I18n.t("and ends at:"), endAt,
                        I18n.t("Regular expression:"), regex,
                        I18n.t("Maximum requests:"), max),
                stopOnDuplicate,
                excludeHeaders,
                Ui.note(I18n.t("Each request's response is searched for the next payload. Requests are sent one at a time, "
                        + "whatever the resource pool allows. In a Sniper attack each position starts again from the initial "
                        + "payload, and the maximum is for each position. In a Pitchfork attack the other positions move on one payload for "
                        + "every request, and the attack ends when any of them runs out. In a Cluster bomb attack the chain runs "
                        + "to its end for each combination of the other positions' payloads; only one position may use it. Without an end, the payload runs to the end of the line.")));
    }

    /** The panel's fields as settings. */
    RecursiveGrepChain.Settings settings() {
        int limit;
        try { limit = Integer.parseInt(max.getText().trim()); } catch (NumberFormatException e) { limit = 0; }
        return new RecursiveGrepChain.Settings(initial.getText(), startAfter.getText(), endAt.getText(), regex.getText(),
                limit, stopOnDuplicate.isSelected(), excludeHeaders.isSelected());
    }

    @Override public String label() { return " recursive grep"; }
    @Override public String description() { return "Each payload after the first is taken from the response to the request before it."; }
    @Override public JComponent config() { return panel; }
    @Override public int count() { return settings().limit(); }
    @Override public List<String> generate() { return List.of(initial.getText()); }
    @Override public PayloadChain chain(String base) { return new RecursiveGrepChain(settings()); }

    @Override public String problem(AttackType type) { return settings().problem(); }
}
