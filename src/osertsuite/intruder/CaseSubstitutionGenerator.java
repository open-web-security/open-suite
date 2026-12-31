package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Generates case variants of each base item from a set of modifications. */
class CaseSubstitutionGenerator extends AbstractGenerator {

    private final JCheckBox noChange = Ui.check(I18n.t("no change"), true);
    private final JCheckBox lower    = Ui.check(I18n.t("to lower case"), false);
    private final JCheckBox upper    = Ui.check(I18n.t("to upper case"), false);
    private final JCheckBox proper1  = Ui.check(I18n.t("to Propername"), false);
    private final JCheckBox proper2  = Ui.check(I18n.t("to ProperName"), false);
    private final JPanel panel;

    CaseSubstitutionGenerator() {
        for (JCheckBox c : new JCheckBox[]{noChange, lower, upper, proper1, proper2}) {
            c.addActionListener(e -> fire());
        }
        panel = Ui.vbox(noChange, lower, upper, proper1, proper2);
    }

    /** Selected case modes, mapped to {@link PayloadProcessor} indices. */
    private List<Integer> modes() {
        List<Integer> m = new ArrayList<>();
        if (noChange.isSelected()) m.add(0);
        if (lower.isSelected())    m.add(1);
        if (upper.isSelected())    m.add(2);
        if (proper1.isSelected())  m.add(3);
        if (proper2.isSelected())  m.add(4);
        return m;
    }

    @Override public String label() { return " case modification"; }
    @Override public String description() { return "Variants of the original values in the payload positions, in each of the cases ticked below."; }
    @Override public JComponent config() { return panel; }

    @Override public int count() {
        // The distinct outputs, as generate() dedups them: modes collapse
        // onto each other for an item already in that case ("abc" to lower
        // case is "abc"). Every mode only changes case, so outputs can only
        // collide between base items that are the same letters in any case;
        // grouping by the lower-cased item makes the count exact while
        // applying each mode at most once per item.
        Map<String, Set<String>> byLower = new LinkedHashMap<>();
        for (String item : base) {
            Set<String> outs = byLower.computeIfAbsent(item.toLowerCase(java.util.Locale.ROOT), k -> new LinkedHashSet<>());
            for (int mode : modes()) outs.add(PayloadProcessor.applyCase(item, mode));
        }
        long total = 0;
        for (Set<String> outs : byLower.values()) {
            total += outs.size();
            if (total >= CAP) return CAP;
        }
        return (int) total;
    }

    @Override public List<String> generate() {
        List<Integer> modes = modes();
        Set<String> out = new LinkedHashSet<>();
        for (String item : base) {
            for (int mode : modes) {
                out.add(PayloadProcessor.applyCase(item, mode));
                if (out.size() >= CAP) return new ArrayList<>(out);
            }
        }
        return new ArrayList<>(out);
    }
}
