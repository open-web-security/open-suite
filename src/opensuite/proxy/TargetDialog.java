package opensuite.proxy;

import opensuite.core.HttpService;
import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.*;

/**
 * The "Edit target" box of a held request: host, port and whether the connection uses TLS. A target that cannot be used is
 * answered in the box itself, with the reason, and the box stays open with what was typed; only Cancel leaves without one.
 */
final class TargetDialog {
    private TargetDialog() {}

    /**
     * @param parent  the component the box opens over
     * @param current where the request goes now
     * @return the target chosen, or null when the person cancelled
     */
    static HttpService show(Component parent, HttpService current) {
        JTextField host = Ui.field(current.host(), 28);
        JTextField port = Ui.field(Integer.toString(current.port()), 6);
        JCheckBox tls = Ui.check("Use HTTPS", current.secure());
        host.setToolTipText("A host name or an IP address; an IPv6 address goes in brackets, like [::1]");
        port.setToolTipText("1 to 65535; leave empty for 443 with HTTPS and 80 without");
        tls.setToolTipText("Connect with TLS. The port is not changed for you: set it here as well");
        JLabel problem = new JLabel(" ");
        problem.setForeground(new Color(0xB0, 0x2A, 0x2A));
        problem.setFont(Ui.PLAIN);
        JPanel form = new JPanel(new BorderLayout(0, 6));
        form.setOpaque(false);
        form.add(Ui.label("Send this request to another server. The Host header stays as it is."), BorderLayout.NORTH);
        form.add(Ui.form("Host:", host, "Port:", port, "", tls), BorderLayout.CENTER);
        form.add(problem, BorderLayout.SOUTH);
        while (true) {
            JOptionPane pane = new JOptionPane(form, JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION);
            JDialog dialog = pane.createDialog(parent, "Edit target");
            dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override public void windowOpened(java.awt.event.WindowEvent e) { host.requestFocusInWindow(); host.selectAll(); }
            });
            dialog.setVisible(true);
            dialog.dispose();
            if (!Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue())) return null;
            try {
                return TargetEdit.parse(host.getText(), port.getText(), tls.isSelected());
            } catch (IllegalArgumentException e) {
                problem.setText(e.getMessage());
            }
        }
    }
}
