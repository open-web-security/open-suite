package opensuite.decoder;

import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.Component;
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
        int ok = JOptionPane.showConfirmDialog(parent, Ui.form(form.toArray()), op.label().strip(), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return null;
        Map<String, String> out = new LinkedHashMap<>();
        read.forEach((id, value) -> out.put(id, value.get()));
        return out;
    }
}
