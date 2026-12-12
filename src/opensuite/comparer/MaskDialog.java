package opensuite.comparer;

import opensuite.core.Settings;
import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.*;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The window where the user chooses what a comparison leaves out: ready-made kinds of value, and patterns of their own. */
final class MaskDialog {
    private MaskDialog() {}

    /** Ask what to mask and keep the answer in the settings; false when the user cancelled. */
    static boolean ask(Component parent, Settings settings) {
        Set<String> chosen = new HashSet<>(List.of(settings.get(CompareMask.PRESETS_KEY, "").split(",")));
        Map<String, JCheckBox> boxes = new LinkedHashMap<>();
        JPanel presets = new JPanel(new GridLayout(0, 1, 0, 2));
        presets.setOpaque(false);
        for (CompareMask.Preset p : CompareMask.PRESETS) {
            JCheckBox box = Ui.check(p.label(), chosen.contains(p.id()));
            boxes.put(p.id(), box);
            presets.add(box);
        }
        JTextArea custom = new JTextArea(settings.get(CompareMask.CUSTOM_KEY, ""), 5, 44);
        custom.setFont(Ui.PLAIN);
        custom.setBorder(Ui.pad(3, 5, 3, 5));
        JLabel problems = Ui.label(" ");
        problems.setForeground(opensuite.ui.Theme.MUTED);
        Runnable check = () -> {
            List<String> bad = CompareMask.problems(custom.getText());
            problems.setText(bad.isEmpty() ? " " : bad.get(0));
        };
        custom.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { check.run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { check.run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { check.run(); }
        });
        JTextArea note = Ui.note("Parts that match are replaced by " + CompareMask.PLACEHOLDER + " in both items before they are compared, "
                + "so a value that differs in every response, such as a time or an id, shows no difference.");
        JPanel form = Ui.vbox(note, Ui.label("Mask these kinds of value:"), presets,
                Ui.label("Mask what matches these regular expressions, one to a line:"), Ui.scroll(custom), problems);

        while (true) {
            int ok = JOptionPane.showConfirmDialog(parent, form, "Masks", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) return false;
            List<String> bad = CompareMask.problems(custom.getText());
            if (bad.isEmpty()) break;
            JOptionPane.showMessageDialog(parent, String.join("\n", bad), "Masks", JOptionPane.WARNING_MESSAGE);
        }
        Set<String> now = new HashSet<>();
        boxes.forEach((id, box) -> { if (box.isSelected()) now.add(id); });
        CompareMask.save(settings, now, custom.getText());
        return true;
    }
}
