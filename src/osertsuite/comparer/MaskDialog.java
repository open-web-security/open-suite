package osertsuite.comparer;


import osertsuite.i18n.I18n;
import osertsuite.core.Settings;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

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
        boolean[] saved = {false};
        dialog(parent, settings, saved).setVisible(true);
        return saved[0];
    }

    /** The window, laid out and placed but not shown; {@code saved[0]} is set when OK keeps an answer. */
    static JDialog dialog(Component parent, Settings settings, boolean[] saved) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        final JDialog d = new JDialog(owner, I18n.t("Masks"), Dialog.ModalityType.APPLICATION_MODAL);

        Set<String> chosen = new HashSet<>(List.of(settings.get(CompareMask.PRESETS_KEY, "").split(",")));
        Map<String, JCheckBox> boxes = new LinkedHashMap<>();
        JPanel presets = new JPanel(new GridLayout(0, 1, 0, 2));
        presets.setOpaque(false);
        for (CompareMask.Preset p : CompareMask.PRESETS) {
            JCheckBox box = Ui.check(I18n.t(p.label()), chosen.contains(p.id()));
            boxes.put(p.id(), box);
            presets.add(box);
        }
        JTextArea custom = new JTextArea(settings.get(CompareMask.CUSTOM_KEY, ""), 5, 44);
        custom.setFont(Ui.PLAIN);
        custom.setBorder(Ui.pad(3, 5, 3, 5));
        JLabel problems = Ui.label(" ");
        problems.setForeground(Theme.MUTED);
        Runnable check = () -> {
            List<String> bad = CompareMask.problems(custom.getText());
            problems.setText(bad.isEmpty() ? " " : bad.get(0));
        };
        Ui.onEdit(custom, check);

        JTextArea note = Ui.note("Parts that match are replaced by " + CompareMask.PLACEHOLDER + " in both items before they are compared, "
                + "so a value that differs in every response, such as a time or an id, shows no difference.");
        Ui.sizeNote(note, 480);
        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBorder(Ui.pad(14, 18, 8, 18));
        JScrollPane customScroll = Ui.scroll(custom);
        for (JComponent c : new JComponent[] { note, Ui.label(I18n.t("Mask these kinds of value:")), presets,
                Ui.label(I18n.t("Mask what matches these regular expressions, one to a line:")), customScroll, problems }) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(c);
            body.add(Box.createVerticalStrut(8));
        }

        JButton ok = Ui.primaryButton(I18n.t("OK"), I18n.t("Keep these masks for the comparisons that follow"));
        JButton cancel = Ui.button(I18n.t("Cancel"));
        ok.addActionListener(e -> {
            // A pattern that is not one is said on the window, which stays open until it is put right.
            List<String> bad = CompareMask.problems(custom.getText());
            if (!bad.isEmpty()) { problems.setText(bad.get(0)); custom.requestFocusInWindow(); return; }
            Set<String> now = new HashSet<>();
            boxes.forEach((id, box) -> { if (box.isSelected()) now.add(id); });
            CompareMask.save(settings, now, custom.getText());
            saved[0] = true;
            d.dispose();
        });
        cancel.addActionListener(e -> d.dispose());
        JPanel okc = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        okc.add(ok); okc.add(cancel);
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(Ui.pad(4, 18, 10, 18));
        bar.add(okc, BorderLayout.EAST);

        JPanel root = new JPanel(new BorderLayout());
        root.add(body, BorderLayout.CENTER);
        root.add(bar, BorderLayout.SOUTH);
        d.setContentPane(root);
        d.getRootPane().setDefaultButton(ok);
        d.getRootPane().registerKeyboardAction(e -> d.dispose(), KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        d.pack();
        d.setLocationRelativeTo(parent);
        return d;
    }
}
