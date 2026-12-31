package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.util.List;

/**
 * Has no payloads of its own: each request gets the payload of another payload set, put through this set's
 * processing rules. For a value that must appear twice in a request in two forms, such as a password and
 * its hash, or a name and the same name encoded. Used with the pitchfork or cluster bomb attack.
 */
class CopyOtherPayloadGenerator extends AbstractGenerator {

    /** What {@link #copiesFrom} answers for a number that is not a set number (not a whole number, or below 1); no set has it, so the attack is refused with a reason. */
    static final int NOT_A_SET = Integer.MAX_VALUE;

    private final JTextField setNumber = Ui.shortField("1");
    private final JPanel panel;

    CopyOtherPayloadGenerator() {
        fireOnEdit(setNumber);
        panel = new JPanel(new java.awt.BorderLayout());            // at the top, whatever the height
        panel.setOpaque(false);
        panel.add(Ui.vbox(Ui.row(Ui.label(I18n.t("payload set to copy:")), Ui.natural(setNumber))), java.awt.BorderLayout.NORTH);
    }

    @Override public String label() { return " copy other payload"; }
    @Override public String description() { return "Each request gets the payload another set has in it, put through this set's processing rules."; }
    @Override public JComponent config() { return panel; }

    /** It makes none: the payloads come from the other set when the attack starts. */
    @Override public List<String> generate() { return List.of(); }
    @Override public int count() { return 0; }

    @Override public int copiesFrom() {
        try {
            int number = Integer.parseInt(setNumber.getText().trim());
            return number < 1 ? NOT_A_SET : number - 1;               // 0 and below are no set; -1 must not read as "copies nothing"
        } catch (NumberFormatException e) { return NOT_A_SET; }
    }
}
