package osertsuite.proxy;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;

/**
 * Add or edit one proxy listener, over five tabs:
 * Binding, Request handling, Certificate, TLS Protocols and HTTP.
 *
 * <p>Returns the edited configuration, or null when the dialog is cancelled.
 * The listener handed in is never modified; a copy is returned, so a cancel
 * genuinely leaves the original alone.
 */
final class ListenerDialog {

    private ListenerDialog() {}

    /** The dialog's tabs, and what reads them back into a listener once the user has accepted. */
    static final class Form {
        final JTabbedPane tabs;
        private final java.util.function.Supplier<ProxyListener> reader;

        Form(JTabbedPane tabs, java.util.function.Supplier<ProxyListener> reader) {
            this.tabs = tabs;
            this.reader = reader;
        }

        /** The listener the controls now describe, or null when one of them cannot be read (and the user was told). */
        ProxyListener read() { return reader.get(); }
    }

    static ProxyListener show(Component parent, ProxyListener existing, String title) {
        Form form = form(parent, existing, title);
        int ok = JOptionPane.showConfirmDialog(parent, form.tabs, title,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        return ok == JOptionPane.OK_OPTION ? form.read() : null;
    }

    /** The controls for a listener, apart from the window they are shown in, so that they can be used and tested on their own. */
    static Form form(Component parent, ProxyListener existing, String title) {
        final ProxyListener l = existing == null ? new ProxyListener() : existing.copy();

        // ---- Binding -------------------------------------------------------
        JTextField port = Ui.shortField(String.valueOf(l.port));
        JRadioButton loopback = Ui.radio(I18n.t("Loopback only"), l.bind == ProxyListener.Bind.LOOPBACK);
        JRadioButton all = Ui.radio(I18n.t("All interfaces"), l.bind == ProxyListener.Bind.ALL);
        JRadioButton specific = Ui.radio(I18n.t("Specific address:"), l.bind == ProxyListener.Bind.SPECIFIC);
        ButtonGroup bindGroup = new ButtonGroup();
        bindGroup.add(loopback); bindGroup.add(all); bindGroup.add(specific);
        JComboBox<String> address = Ui.combo(LocalAddresses.all().toArray(new String[0]));
        if (l.bindAddress != null && !l.bindAddress.isBlank()) address.setSelectedItem(l.bindAddress);
        address.setEnabled(specific.isSelected());
        for (JRadioButton r : new JRadioButton[]{loopback, all, specific}) {
            r.addActionListener(e -> address.setEnabled(specific.isSelected()));
        }

        JPanel binding = tab(I18n.t("The address and port this proxy listener binds to."),
                Ui.form(I18n.t("Bind to port:"), Ui.natural(port),
                        I18n.t("Bind to address:"), Ui.natural(loopback),
                        "", Ui.natural(all),
                        "", Ui.natural(Ui.row(specific, address))));

        // ---- Request handling ---------------------------------------------
        JTextField redirectHost = Ui.field(l.redirectHost == null ? "" : l.redirectHost);
        JTextField redirectPort = Ui.shortField(l.redirectPort > 0 ? String.valueOf(l.redirectPort) : "");
        JCheckBox forceTls = Ui.check(I18n.t("Force use of TLS"), l.forceTls);
        JCheckBox invisible = Ui.check(I18n.t("Support invisible proxying (enable only if needed)"), l.invisible);
        JPanel handlingBody = new JPanel();
        handlingBody.setLayout(new BoxLayout(handlingBody, BoxLayout.Y_AXIS));
        handlingBody.setOpaque(false);
        addLeft(handlingBody, Ui.form(I18n.t("Redirect to host:"), redirectHost,
                                          I18n.t("Redirect to port:"), Ui.natural(redirectPort)));
        addLeft(handlingBody, Box.createVerticalStrut(8));
        addLeft(handlingBody, forceTls);
        addLeft(handlingBody, Box.createVerticalStrut(14));
        JTextArea note = Ui.note(I18n.t("Invisible proxying lets a client that knows nothing of proxies connect straight to the listener."));
        addLeft(handlingBody, note);
        addLeft(handlingBody, Box.createVerticalStrut(6));
        addLeft(handlingBody, invisible);
        JPanel handling = tab(I18n.t("Whether requests received by this listener are redirected elsewhere."), handlingBody);

        // ---- Certificate ---------------------------------------------------
        JRadioButton selfSigned = Ui.radio(I18n.t("Use a self-signed certificate"), l.cert == ProxyListener.Cert.SELF_SIGNED);
        JRadioButton perHost = Ui.radio(I18n.t("Generate CA-signed per-host certificates"), l.cert == ProxyListener.Cert.PER_HOST);
        JRadioButton named = Ui.radio(I18n.t("Generate a CA-signed certificate with a specific hostname:"),
                l.cert == ProxyListener.Cert.SPECIFIC_HOSTNAME);
        JRadioButton custom = Ui.radio(I18n.t("Use a custom certificate (PKCS#12):"), l.cert == ProxyListener.Cert.CUSTOM);
        ButtonGroup certGroup = new ButtonGroup();
        certGroup.add(selfSigned); certGroup.add(perHost); certGroup.add(named); certGroup.add(custom);
        JTextField certHost = Ui.field(l.certHostname == null ? "" : l.certHostname);
        JTextField certFile = Ui.field(l.certFile == null ? "" : l.certFile);
        JPasswordField certPass = Ui.passwordField(l.certPassword == null ? "" : l.certPassword);
        certPass.setFont(Ui.PLAIN);
        JButton pick = Ui.button(I18n.t("Select file ..."), I18n.t("Choose a PKCS#12 file"));
        pick.addActionListener(e -> {
            JFileChooser fc = new osertsuite.ui.FileChooser();
            if (fc.showOpenDialog(pick) == JFileChooser.APPROVE_OPTION) {
                certFile.setText(fc.getSelectedFile().getAbsolutePath());
            }
        });
        Runnable certEnable = () -> {
            certHost.setEnabled(named.isSelected());
            certFile.setEnabled(custom.isSelected());
            certPass.setEnabled(custom.isSelected());
            pick.setEnabled(custom.isSelected());
        };
        for (JRadioButton r : new JRadioButton[]{selfSigned, perHost, named, custom}) {
            r.addActionListener(e -> certEnable.run());
        }
        certEnable.run();
        // One form for the whole tab: the radios own their rows outright and
        // every field beneath them shares the one column, so all three start
        // and end in the same place.
        JPanel certBody = Ui.form(
                selfSigned, null,
                perHost, null,
                named, null,
                I18n.t("Hostname:"), certHost,
                custom, null,
                I18n.t("File:"), Ui.fieldWith(certFile, pick),
                I18n.t("Password:"), certPass);
        JPanel certificate = tab(I18n.t("The server TLS certificate shown to TLS clients."), certBody);

        // ---- TLS Protocols -------------------------------------------------
        boolean customProtocols = l.tlsProtocols != null && !l.tlsProtocols.isBlank();
        JRadioButton defaultProtocols = Ui.radio(I18n.t("Use the default protocols of your Java installation"), !customProtocols);
        JRadioButton pickProtocols = Ui.radio(I18n.t("Use custom protocols"), customProtocols);
        ButtonGroup tlsGroup = new ButtonGroup();
        tlsGroup.add(defaultProtocols); tlsGroup.add(pickProtocols);
        JTextField protocols = Ui.field(customProtocols ? l.tlsProtocols : "TLSv1.2, TLSv1.3");
        protocols.setEnabled(customProtocols);
        for (JRadioButton r : new JRadioButton[]{defaultProtocols, pickProtocols}) {
            r.addActionListener(e -> protocols.setEnabled(pickProtocols.isSelected()));
        }
        JPanel tlsBody = new JPanel();
        tlsBody.setLayout(new BoxLayout(tlsBody, BoxLayout.Y_AXIS));
        tlsBody.setOpaque(false);
        addLeft(tlsBody, defaultProtocols);
        addLeft(tlsBody, pickProtocols);
        addLeft(tlsBody, indent(Ui.form(I18n.t("Protocols:"), protocols)));
        JPanel tlsTab = tab(I18n.t("The TLS protocols this listener offers when it negotiates TLS with the browser. If TLS negotiation is failing, ask for particular protocols here."), tlsBody);

        // ---- HTTP ----------------------------------------------------------
        JCheckBox http2 = Ui.check(I18n.t("Support HTTP/2"), l.http2);
        http2.setToolTipText(I18n.t("Offer h2 in the TLS handshake. Requests then arrive in the history as HTTP/1.1, with their pseudo-header fields as the request line and the Host header."));
        JPanel httpBody = new JPanel();
        httpBody.setLayout(new BoxLayout(httpBody, BoxLayout.Y_AXIS));
        httpBody.setOpaque(false);
        addLeft(httpBody, http2);
        JPanel httpTab = tab(I18n.t("Lets this listener speak HTTP/2 to a browser that asks for it. With it off, every browser connection is HTTP/1.1."), httpBody);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(Ui.PLAIN);
        tabs.addTab(I18n.t("Binding"), binding);
        tabs.addTab(I18n.t("Request handling"), handling);
        tabs.addTab(I18n.t("Certificate"), certificate);
        tabs.addTab(I18n.t("TLS Protocols"), tlsTab);
        tabs.addTab("HTTP", httpTab);
        tabs.setPreferredSize(new Dimension(700, 430));

        return new Form(tabs, () -> {
            try { l.port = Integer.parseInt(port.getText().trim()); }
            catch (NumberFormatException e) {
                JOptionPane.showMessageDialog(parent, I18n.t("The port must be a number."), title,
                        JOptionPane.WARNING_MESSAGE);
                return null;
            }
            l.bind = loopback.isSelected() ? ProxyListener.Bind.LOOPBACK
                   : all.isSelected() ? ProxyListener.Bind.ALL : ProxyListener.Bind.SPECIFIC;
            l.bindAddress = String.valueOf(address.getSelectedItem());
            l.redirectHost = redirectHost.getText().trim();
            try { l.redirectPort = Integer.parseInt(redirectPort.getText().trim()); }
            catch (NumberFormatException e) { l.redirectPort = 0; }
            l.forceTls = forceTls.isSelected();
            l.invisible = invisible.isSelected();
            l.cert = selfSigned.isSelected() ? ProxyListener.Cert.SELF_SIGNED
                   : named.isSelected() ? ProxyListener.Cert.SPECIFIC_HOSTNAME
                   : custom.isSelected() ? ProxyListener.Cert.CUSTOM : ProxyListener.Cert.PER_HOST;
            l.certHostname = certHost.getText().trim();
            l.certFile = certFile.getText().trim();
            l.certPassword = new String(certPass.getPassword());
            l.tlsProtocols = pickProtocols.isSelected() ? protocols.getText().trim() : "";
            l.http2 = http2.isSelected();
            return l;
        });
    }

    /** One tab: a help mark and its sentence, then the controls. */
    private static JPanel tab(String description, JComponent body) {
        JPanel p = new JPanel(new BorderLayout(0, 12));
        p.setOpaque(false);
        p.setBorder(Ui.pad(14, 16, 14, 16));
        JPanel head = new JPanel(new BorderLayout(10, 0));
        head.setOpaque(false);
        head.add(new JLabel(osertsuite.ui.Glyphs.help(18, osertsuite.ui.Theme.ICON)), BorderLayout.WEST);
        JTextArea d = Ui.note(description);
        Ui.sizeNote(d, 560);
        head.add(d, BorderLayout.CENTER);
        p.add(head, BorderLayout.NORTH);
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.setBorder(Ui.pad(0, 28, 0, 0));
        wrap.add(body, BorderLayout.NORTH);
        p.add(wrap, BorderLayout.CENTER);
        return p;
    }

    private static void addLeft(JPanel column, Component c) {
        if (c instanceof JComponent jc) jc.setAlignmentX(Component.LEFT_ALIGNMENT);
        column.add(c);
    }

    /** A control that belongs to the radio button above it. */
    private static JComponent indent(JComponent c) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
        p.setOpaque(false);
        p.setBorder(Ui.pad(0, 22, 0, 0));
        p.add(c);
        return p;
    }
}
