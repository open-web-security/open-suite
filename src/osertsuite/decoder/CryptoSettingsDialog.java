package osertsuite.decoder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Asks for the settings of a {@link CryptoOp}: a window built from the operation's own list of them. */
final class CryptoSettingsDialog {
    private CryptoSettingsDialog() {}

    /**
     * Show the settings, starting from {@code current} (or the operation's own start values for one it lacks).
     * Returns what the user entered, a value for every setting, or null when they cancelled.
     */
    static Map<String, String> ask(Component parent, CryptoOp op, Map<String, String> current) {
        List<Map<String, String>> chosen = new ArrayList<>(1);
        dialog(parent, op, current, chosen).setVisible(true);
        return chosen.isEmpty() ? null : chosen.get(0);
    }

    /** The window, laid out and placed but not shown; OK puts what was entered into {@code chosen}. */
    static JDialog dialog(Component parent, CryptoOp op, Map<String, String> current, List<Map<String, String>> chosen) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        final JDialog d = new JDialog(owner, op.label().strip(), Dialog.ModalityType.APPLICATION_MODAL);
        Map<String, Supplier<String>> read = new LinkedHashMap<>();
        List<Object> form = new ArrayList<>();
        for (CryptoOp.Setting s : op.settings()) {
            String now = current.getOrDefault(s.id(), s.initial());
            JComponent field;
            switch (s.kind()) {
                case CHOICE -> {
                    JComboBox<String> box = Ui.comboAsWritten(s.choices().toArray(new String[0]));
                    box.setSelectedItem(now);
                    field = box;
                    read.put(s.id(), () -> String.valueOf(box.getSelectedItem()));
                }
                case MULTILINE -> {
                    JTextArea area = new JTextArea(now, 6, 40);
                    area.setFont(Ui.PLAIN);
                    area.setLineWrap(true);
                    field = Ui.scroll(area);
                    read.put(s.id(), area::getText);
                }
                default -> {
                    JTextField text = Ui.field(now);
                    field = text;
                    read.put(s.id(), text::getText);
                }
            }
            form.add(s.label());
            form.add(field);
        }
        JPanel body = Ui.form(form.toArray());
        body.setBorder(Ui.pad(14, 18, 8, 18));

        JButton ok = Ui.primaryButton(I18n.t("OK"), I18n.t("Apply the operation with these settings"));
        JButton cancel = Ui.button(I18n.t("Cancel"));
        ok.addActionListener(e -> {
            Map<String, String> out = new LinkedHashMap<>();
            read.forEach((id, value) -> out.put(id, value.get()));
            chosen.clear();
            chosen.add(out);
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
