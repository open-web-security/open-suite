package opensuite.repeater;

import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.Component;

/** The small question window the Repeater uses: a form, Cancel and one coloured button; Enter confirms, Escape cancels. */
final class Ask {
    private Ask() { }

    /** True when the user pressed the primary button. */
    static boolean confirm(Component owner, String title, JComponent form, String primaryLabel, JComponent focus) {
        JButton cancel = Ui.button("Cancel"), ok = Ui.primaryButton(primaryLabel, null);
        return confirm(owner, title, form, cancel, ok, focus);
    }

    /** As above with the primary button given, so the caller can enable and disable it while the window is open. */
    static boolean confirm(Component owner, String title, JComponent form, JButton cancel, JButton ok, JComponent focus) {
        Object[] options = { cancel, ok };
        for (int k = 0; k < options.length; k++) {
            int value = k;
            ((JButton) options[k]).addActionListener(e -> {
                JOptionPane pane = (JOptionPane) SwingUtilities.getAncestorOfClass(JOptionPane.class, (Component) e.getSource());
                if (pane != null) pane.setValue(options[value]);
            });
        }
        if (focus != null) SwingUtilities.invokeLater(focus::requestFocusInWindow);
        int chosen = JOptionPane.showOptionDialog(owner, form, title,
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, ok);
        return chosen == 1;
    }
}
