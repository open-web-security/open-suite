package osertsuite.ui;


import osertsuite.i18n.I18n;
import javax.swing.*;
import java.awt.*;

/**
 * The "Configure target details" window: the host, port and HTTPS of the server a request goes to, with an SNI override where
 * the caller offers one. Repeater opens it from the pencil beside its target, and Intercept from the pencil beside a held request.
 */
public final class TargetDetails {
    private TargetDetails() {}

    /** What was chosen; {@code sni} is null when the window did not offer the SNI override. */
    public record Choice(String host, String port, boolean https, Boolean sni) {}

    /** The fields of one window, so a test can build, paint and press them without showing a window. */
    public static final class Form {
        public final JPanel panel;
        public final JTextField host, port;
        public final JCheckBox https;
        /** Null when the window does not offer the SNI override. */
        public final JCheckBox sni;
        public final JTextArea about;

        Form(JPanel panel, JTextField host, JTextField port, JCheckBox https, JCheckBox sni, JTextArea about) {
            this.panel = panel; this.host = host; this.port = port; this.https = https; this.sni = sni; this.about = about;
        }

        public Choice choice() {
            return new Choice(host.getText().trim(), port.getText().trim(), https.isSelected(), sni == null ? null : sni.isSelected());
        }
    }

    /** The usual line above the fields. */
    public static final String ABOUT = "The server this request is sent to.";

    /**
     * Build the fields.
     *
     * @param sni     the SNI override's state, or null to leave it out
     * @param problem said above the fields in place of the usual line, after an earlier choice could not be used; null for none
     */
    public static Form form(String host, String port, boolean https, Boolean sni, String problem) {
        JTextField hostField = Ui.field(host == null ? "" : host);
        hostField.addAncestorListener(new javax.swing.event.AncestorListener() {
            @Override public void ancestorAdded(javax.swing.event.AncestorEvent e) {
                // After the window has given the focus to its default button.
                Timer focus = new Timer(120, t -> { hostField.requestFocusInWindow(); hostField.selectAll(); });
                focus.setRepeats(false);
                focus.start();
            }
            @Override public void ancestorRemoved(javax.swing.event.AncestorEvent e) {}
            @Override public void ancestorMoved(javax.swing.event.AncestorEvent e) {}
        });
        JCheckBox sniBox = sni == null ? null : Ui.check(I18n.t("Override SNI"), sni);
        JTextField portField = Ui.field(port == null ? "" : port);
        JCheckBox httpsBox = Ui.check(I18n.t("Use HTTPS"), https);
        httpsBox.addActionListener(e -> {
            String p = portField.getText().trim();
            if (p.equals("80") && httpsBox.isSelected()) portField.setText("443");
            else if (p.equals("443") && !httpsBox.isSelected()) portField.setText("80");
        });
        // Laid out as: the note, a gap, the two inputs at one width with their tick boxes set in under them, and room above
        // the buttons.
        JTextArea about = Ui.note(problem == null ? ABOUT : problem);
        if (problem != null) about.setForeground(Theme.TEXT);
        Ui.sizeNote(about, 290);
        for (JCheckBox box : sniBox == null ? new JCheckBox[]{ httpsBox } : new JCheckBox[]{ sniBox, httpsBox }) {
            box.setBorder(BorderFactory.createCompoundBorder(Ui.pad(0, 8, 0, 0), box.getBorder()));
        }
        JPanel panel = sniBox == null
                ? Ui.vbox(about, Box.createVerticalStrut(16), Ui.form(I18n.t("Host:"), hostField), Box.createVerticalStrut(8),
                        Ui.form(I18n.t("Port:"), portField), httpsBox)
                : Ui.vbox(about, Box.createVerticalStrut(16), Ui.form(I18n.t("Host:"), hostField), sniBox, Box.createVerticalStrut(8),
                        Ui.form(I18n.t("Port:"), portField), httpsBox);
        panel.setBorder(Ui.pad(0, 0, 22, 0));
        panel.setPreferredSize(new Dimension(291, panel.getPreferredSize().height));
        return new Form(panel, hostField, portField, httpsBox, sniBox, about);
    }

    /**
     * Open the window and wait for it.
     *
     * @return the choice, or null when the window was cancelled or closed
     */
    public static Choice ask(Component parent, String host, String port, boolean https, Boolean sni, String problem) {
        Form f = form(host, port, https, sni, problem);
        // OK comes first and Cancel after it here. Option windows lay their buttons out last to first, so the choices are
        // given in that order.
        String[] choices = { "Cancel", "OK" };
        int chosen = JOptionPane.showOptionDialog(parent, f.panel, I18n.t("Configure target details"), JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, choices, choices[1]);
        return chosen == 1 ? f.choice() : null;
    }
}
