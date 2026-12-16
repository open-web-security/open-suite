package opensuite.proxy;

import opensuite.core.HttpService;
import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.*;

/**
 * The "Edit target" box of a held request: host, port and whether the connection uses TLS. A target that cannot be used is
 * answered in the box itself, with the reason, and the box opens again with what was typed; only Cancel leaves without one.
 */
final class TargetDialog {
    private TargetDialog() {}

    private static String escape(String s) {
        String t = s.length() > 80 ? s.substring(0, 80) + "..." : s;
        return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * @param parent  the component the box opens over
     * @param current where the request goes now
     * @param request what is held, for the box to name (the request line)
     * @return the target chosen, or null when the person cancelled
     */
    static HttpService show(Component parent, HttpService current, String request) {
        JTextField host = Ui.field(current.host().indexOf(':') >= 0 ? "[" + current.host() + "]" : current.host(), 28);
        JTextField port = Ui.field(Integer.toString(current.port()), 6);
        JCheckBox tls = Ui.check("Use HTTPS", current.secure());
        host.setToolTipText("A host name or an IP address; an IPv6 address goes in brackets, like [::1]");
        port.setToolTipText("1 to 65535; leave empty for 443 with HTTPS and 80 without");
        tls.setToolTipText("Connect with TLS. While the port is 80 or 443, ticking this switches it to the other");
        tls.addActionListener(e -> {
            String typed = port.getText().strip();
            if (tls.isSelected() && typed.equals("80")) port.setText("443");
            else if (!tls.isSelected() && typed.equals("443")) port.setText("80");
        });
        JLabel problem = new JLabel(" ");
        problem.setForeground(new Color(0xB0, 0x2A, 0x2A));
        problem.setFont(Ui.PLAIN);
        JPanel form = new JPanel(new BorderLayout(0, 6));
        form.setOpaque(false);
        form.add(Ui.label("<html>Send <b>" + escape(request) + "</b> to another server.<br>The Host header stays as it is.</html>"), BorderLayout.NORTH);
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
