package osertsuite.ui.settings;


import osertsuite.i18n.I18n;
import osertsuite.ui.SystemClipboard;
import osertsuite.core.Digests;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.ui.OptionsPage;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Dimension;

/** Settings > Network pages: Connections, DNS, TLS, HTTP. */
public final class NetworkPages {
    private NetworkPages() {}

    public static SettingsPage connections(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        p.block(I18n.t("Platform authentication"), SettingsPage.Kind.BOTH,
                I18n.t("Credentials for web servers that ask for platform authentication (Basic, NTLM or Digest). Add an entry for each destination host and OSERT Suite signs in to that host by itself."),
                () -> { s.setBool("auth.platform", true); s.set("auth.platform.rows", ""); s.setBool("auth.prompt", false); },
                SettingsPage.overrideRow(s, "auth.overrideProject"),
                SettingsPage.check(s, "auth.platform", true, I18n.t("Do platform authentication")),
                osertsuite.ui.Sections.gap(5),
                new KeyedTable(s, "auth.platform.rows", new String[]{"Enabled", "Destination host", "Type", "Username", "Password", "Domain", "Domain hostname"}, 150)
                        .hide("Password").choices("Type", "Basic", "NTLMv2", "Digest").size(510, 150).buttons(87, 32, 10).widths(60, 149, 72, 60, 60, 109),
                osertsuite.ui.Sections.gap(5),
                SettingsPage.check(s, "auth.prompt", false, I18n.t("Prompt for credentials on platform authentication failure")));
        p.block(I18n.t("Timeouts"), SettingsPage.Kind.PROJECT,
                I18n.t("How long OSERT Suite waits during each kind of network task, in seconds. Zero, or an empty box, means that task has no time limit."),
                () -> { s.setInt("timeout.connect", 120); s.setInt("timeout.read", 120); s.setInt("timeout.openEnded", 10); s.setInt("timeout.dns", 300); s.setInt("timeout.dnsFailed", 60); },
                OptionsPage.fieldRow("Connect:", SettingsPage.number(s, "timeout.connect", 120, 6), ""),
                OptionsPage.fieldRow("Normal:", SettingsPage.number(s, "timeout.read", 120, 6), ""),
                OptionsPage.fieldRow("Open-ended responses:", SettingsPage.number(s, "timeout.openEnded", 10, 6), ""),
                OptionsPage.fieldRow("Domain name resolution:", SettingsPage.number(s, "timeout.dns", 300, 6), ""),
                OptionsPage.fieldRow("Failed domain name resolution:", SettingsPage.number(s, "timeout.dnsFailed", 60, 6), ""));
        p.block(I18n.t("Upstream proxy servers"), SettingsPage.Kind.BOTH,
                I18n.t("Rules that decide whether a request goes straight to its web server or through another proxy first. "
              + "For each destination host the first matching rule applies. A rule with * as its destination host sends everything through one proxy."),
                null,
                SettingsPage.overrideRow(s, "upstream.overrideProject"),
                new osertsuite.proxy.UpstreamProxyPanel(ctx));
        // A small switch with its label for this one option.
        osertsuite.ui.SmallSwitch socksSwitch = new osertsuite.ui.SmallSwitch(s.getBool("socks.enabled", false));
        socksSwitch.setOnToggle(() -> s.setBool("socks.enabled", socksSwitch.isOn()));
        s.addListener(k -> { if (k.equals("socks.enabled")) SwingUtilities.invokeLater(() -> socksSwitch.setOn(s.getBool("socks.enabled", false))); });
        JLabel socksLabel = osertsuite.ui.Sections.caption(I18n.t("Use SOCKS proxy"));
        socksLabel.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { socksSwitch.dispatchEvent(SwingUtilities.convertMouseEvent(socksLabel, e, socksSwitch)); }
        });
        JPanel useSocks = SettingsPage.line(20, 2, socksSwitch, 6, socksLabel);
        JLabel socksStatus = Ui.label(s.get("socks.host", "").isEmpty() ? I18n.t("No proxy configured.") : I18n.t("SOCKS proxy: {0}:{1}", s.get("socks.host", ""), s.get("socks.port", "1080")));
        JButton configure = Ui.button(I18n.t("Configure"), I18n.t("set the SOCKS proxy host, port and credentials"));
        configure.addActionListener(e -> {
            JTextField host = Ui.field(s.get("socks.host", "")), port = Ui.shortField(s.get("socks.port", "1080")), user = Ui.field(s.get("socks.user", ""));
            JPasswordField pass = Ui.passwordField(s.get("socks.password", ""));
            pass.setFont(Ui.PLAIN);
            JCheckBox dns = Ui.check(I18n.t("Do DNS lookups over SOCKS proxy"), s.getBool("socks.dns", true));
            JPanel form = Ui.vbox(Ui.form(I18n.t("Host:"), host, I18n.t("Port:"), port, I18n.t("Username:"), user, I18n.t("Password:"), pass), dns);
            form.setBorder(Ui.pad(10, 10, 10, 10));
            if (JOptionPane.showConfirmDialog(configure, form, I18n.t("SOCKS proxy"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
            s.set("socks.host", host.getText().strip()); s.set("socks.port", port.getText().strip()); s.set("socks.user", user.getText().strip());
            s.set("socks.password", new String(pass.getPassword())); s.setBool("socks.dns", dns.isSelected());
            socksStatus.setText(host.getText().isBlank() ? I18n.t("No proxy configured.") : I18n.t("SOCKS proxy: {0}:{1}", host.getText().strip(), port.getText().strip()));
        });
        Ui.sized(configure, 98);
        int in = 22 + 3 * Ui.fontGrowth();   // what belongs to the switch stands in from it
        p.block(I18n.t("SOCKS proxy"), SettingsPage.Kind.BOTH,
                I18n.t("Send every outgoing connection through a SOCKS proxy. It works at the TCP level, so the requests of every tool go through it."),
                () -> SettingsPage.clearPrefix(s, "socks."),
                SettingsPage.overrideRow(s, "socks.overrideProject"),
                useSocks, osertsuite.ui.Sections.gap(0),
                OptionsPage.indent(socksStatus, in), osertsuite.ui.Sections.gap(2),
                OptionsPage.indent(configure, in), osertsuite.ui.Sections.gap(3),
                OptionsPage.indent(osertsuite.ui.Sections.caption(I18n.t("Hosts listed here are reached directly, without the SOCKS proxy.")), in),
                osertsuite.ui.Sections.fill(hostList(s, "socks.bypass", in)));
        return p;
    }

    /**
     * A plain list of hosts kept one to a line under {@code key}: Paste, Load, Remove
     * and Clear beside a box without a header, and Add with its field beneath.
     */
    private static JPanel hostList(Settings s, String key, int indent) {
        DefaultListModel<String> model = new DefaultListModel<>();
        for (String line : s.get(key, "").split("\n")) {
            String h = line.split("\t", -1)[0].strip();
            if (!h.isEmpty()) model.addElement(h);
        }
        Runnable store = () -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < model.size(); i++) sb.append(model.get(i)).append('\n');
            s.set(key, sb.toString());
        };
        java.util.function.Consumer<String> addAll = text -> {
            for (String line : text.split("\\R")) {
                String h = line.strip();
                if (!h.isEmpty() && !model.contains(h)) model.addElement(h);
            }
            store.run();
        };
        JList<String> list = new JList<>(model);
        list.setFont(Ui.PLAIN);
        JTextField entry = Ui.field("");
        entry.putClientProperty("JTextField.placeholderText", I18n.t("Enter a new item"));
        entry.putClientProperty(Ui.ITALIC_PLACEHOLDER, Boolean.TRUE);
        JButton paste = Ui.button(I18n.t("Paste")), load = Ui.button(I18n.t("Load...")), remove = Ui.button(I18n.t("Remove")), clear = Ui.button(I18n.t("Clear")), add = Ui.button(I18n.t("Add"));
        paste.addActionListener(e -> {
            String text = SystemClipboard.text();
            if (text != null) addAll.accept(text);
        });
        load.addActionListener(e -> {
            JFileChooser fc = new osertsuite.ui.FileChooser();
            if (fc.showOpenDialog(list) != JFileChooser.APPROVE_OPTION) return;
            try { addAll.accept(java.nio.file.Files.readString(fc.getSelectedFile().toPath())); }
            catch (Exception ex) { JOptionPane.showMessageDialog(list, I18n.t("The file could not be read: {0}", ex.getMessage()), I18n.t("Load"), JOptionPane.ERROR_MESSAGE); }
        });
        remove.addActionListener(e -> {
            int[] sel = list.getSelectedIndices();
            for (int i = sel.length - 1; i >= 0; i--) model.remove(sel[i]);
            store.run();
        });
        clear.addActionListener(e -> { model.clear(); store.run(); });
        java.awt.event.ActionListener addEntry = e -> { addAll.accept(entry.getText()); entry.setText(""); };
        add.addActionListener(addEntry);
        entry.addActionListener(addEntry);

        Dimension button = new Dimension(Ui.buttonBlock(1).width, Ui.tall(22));
        for (JButton b : new JButton[] { paste, load, remove, clear, add }) b.setPreferredSize(button);
        Ui.wholeWords(paste, load, remove, clear, add);
        JScrollPane box = Ui.scroll(list);
        box.setPreferredSize(new Dimension(200, 150));
        JPanel top = new JPanel(new BorderLayout(5, 0));
        top.setOpaque(false);
        top.add(Ui.buttonColumn(paste, load, remove, clear), BorderLayout.WEST);
        top.add(box, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(5, 0));
        bottom.setOpaque(false);
        bottom.add(add, BorderLayout.WEST);
        bottom.add(entry, BorderLayout.CENTER);
        JPanel all = new JPanel(new BorderLayout(0, 5));
        all.setOpaque(false);
        all.setBorder(Ui.pad(0, indent, 0, 0));
        all.add(top, BorderLayout.CENTER);
        all.add(bottom, BorderLayout.SOUTH);
        return all;
    }

    /** The button that forgets every address looked up, and a line beside it saying how many names that was. */
    private static JComponent clearDnsCache() {
        JButton clear = Ui.button(I18n.t("Clear DNS cache"), I18n.t("Forget every address looked up, so the next request to each hostname asks the name server again"));
        JLabel said = Ui.label(" ");
        clear.addActionListener(e -> {
            int n = osertsuite.core.NetworkConfig.clearDnsCache();
            said.setText(n == 1 ? I18n.t("Cleared 1 name.") : I18n.t("Cleared {0} names.", n));
        });
        JPanel row = Ui.row(clear, said);
        row.setOpaque(false);
        return row;
    }

    public static SettingsPage dns(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JRadioButton[] r = SettingsPage.radios(s, "dns.mode", "system", new String[]{"system", "ipv4", "ipv6"},
                I18n.t("Use system's default behavior"), I18n.t("Prefer IPv4"), I18n.t("Prefer IPv6"));
        p.block(I18n.t("DNS resolution"), SettingsPage.Kind.PROJECT,
                I18n.t("Which kind of IP address OSERT Suite tries first when a hostname has both IPv4 and IPv6 addresses."),
                () -> { s.set("dns.mode", "system"); r[0].setSelected(true); }, r[0], r[1], r[2], clearDnsCache());
        p.block(I18n.t("Hostname resolution overrides"), SettingsPage.Kind.PROJECT,
                I18n.t("IP addresses to use for the hostnames listed here, in place of a DNS lookup."),
                null, new KeyedTable(s, "dns.overrides", new String[]{"Enabled", "Hostname", "IP address"}, 150)
                        .size(360, 150).widths(60, 149, 150));
        return p;
    }

    public static SettingsPage tls(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JRadioButton[] r = SettingsPage.radios(s, "tls.protocols", "all", new String[]{"all", "default", "custom"},
                I18n.t("Use all supported protocols and ciphers of your Java installation"),
                I18n.t("Use the default protocols and ciphers of your Java installation"),
                I18n.t("Use custom protocols and ciphers"));
        // The custom lists show only while they are the ones in use.
        JPanel custom = customTls(s);
        // The holder is always there and has no height while they are hidden, so the rows below keep their place.
        JPanel customHolder = new JPanel(new BorderLayout()) {
            @Override public Dimension getPreferredSize() {
                return custom.isVisible() ? super.getPreferredSize() : new Dimension(0, 0);
            }
        };
        customHolder.setOpaque(false);
        customHolder.add(custom, BorderLayout.CENTER);
        Runnable showCustom = () -> { custom.setVisible(r[2].isSelected()); customHolder.revalidate(); };
        for (JRadioButton b : r) b.addItemListener(e -> showCustom.run());
        showCustom.run();
        p.block(I18n.t("TLS negotiation"), SettingsPage.Kind.PROJECT,
                I18n.t("The TLS protocols and ciphers OSERT Suite offers when it connects to a server. Change them with care: a wrong choice can stop outgoing TLS connections from working."),
                () -> { SettingsPage.clearPrefix(s, "tls."); r[0].setSelected(true); },
                osertsuite.ui.Sections.caption(I18n.t("TLS trust")),
                SettingsPage.check(s, "tls.verifyUpstream", false, I18n.t("Verify upstream TLS")),
                osertsuite.ui.Sections.gap(5),
                r[0], r[1], r[2],
                customHolder,
                osertsuite.ui.Sections.gap(5),
                osertsuite.ui.Sections.caption(I18n.t("TLS negotiation workarounds")),
                SettingsPage.check(s, "tls.unsafeRenegotiation", false, I18n.t("Allow unsafe renegotiation (required for some client certificates)")),
                SettingsPage.check(s, "tls.noSessionResume", false, I18n.t("Disable TLS session resume")));
        KeyedTable clientCerts = new KeyedTable(s, "tls.client.rows",
                new String[]{"Enabled", "Host", "Type", "Alias", "Subject", "Issuer", "Intermediate CA", "Key", "File", "Password"}, 150, "Add", "Remove", "Up", "Down")
                .hide("File").hide("Password").size(672, 150).widths(48, 96, 36, 72, 119, 120, 119, 61);
        clientCerts.adder(() -> addClientCertificate(clientCerts));
        p.block(I18n.t("Client TLS certificates"), SettingsPage.Kind.BOTH,
                I18n.t("Certificates OSERT Suite presents when a server asks for a client certificate. Each is tied to the hosts it is meant for. When a server asks, the first certificate in the list whose hosts match that server's name is used."),
                null,
                SettingsPage.overrideRow(s, "tls.client.overrideProject"),
                clientCerts);
        KeyedTable serverCerts = new KeyedTable(s, "tls.server.rows", new String[]{"Host", "Name", "Issuer", "Certificate"}, 150)
                .hide("Certificate").size(540, 150).widths(150, 190, 198);
        serverCerts.onOpen(row -> showCertificate(serverCerts, row.length > 3 ? row[3] : ""));
        p.restoreMark().block(I18n.t("Server TLS certificates"), SettingsPage.Kind.PROJECT,
                I18n.t("Each distinct TLS certificate that a web server has presented. Double-click one to see it in full."),
                () -> { s.remove("tls.server.rows"); serverCerts.reload(); },
                serverCerts);
        KeyedTable caCerts = new KeyedTable(s, "tls.ca.rows", new String[]{"Name", "File"}, 150, "Add", "Remove").hide("File").size(360, 150);
        caCerts.adder(() -> {
            JFileChooser fc = new osertsuite.ui.FileChooser();
            fc.setDialogTitle("CA certificate (PEM or DER)");
            if (fc.showOpenDialog(caCerts) != JFileChooser.APPROVE_OPTION) return null;
            java.io.File f = fc.getSelectedFile();
            try (java.io.InputStream in = new java.io.FileInputStream(f)) {
                java.security.cert.X509Certificate x = (java.security.cert.X509Certificate)
                        java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(in);
                return new String[] { osertsuite.core.NetworkConfig.commonName(x.getSubjectX500Principal().getName()), f.getAbsolutePath() };
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(caCerts, I18n.t("The file is not a certificate: {0}", ex.getMessage()), I18n.t("Custom CA certificates"), JOptionPane.ERROR_MESSAGE);
                return null;
            }
        });
        p.block(I18n.t("Custom CA certificates"), SettingsPage.Kind.USER,
                I18n.t("Additional certificate authorities to trust when verifying upstream TLS."),
                null, caCerts);
        p.block(I18n.t("Java TLS settings"), SettingsPage.Kind.USER,
                I18n.t("Low-level settings for the Java runtime TLS stack. Both require a restart to take effect."),
                () -> { s.setBool("tls.java.unblockAlgorithms", true); s.setBool("tls.java.disableSni", false); },
                SettingsPage.check(s, "tls.java.unblockAlgorithms", true, I18n.t("Enable algorithms blocked by Java security policy (requires restart)")),
                SettingsPage.check(s, "tls.java.disableSni", false, I18n.t("Disable Java SNI extension (requires restart)")));
        return p;
    }

    /** The protocol and cipher lists of "Use custom protocols and ciphers": a tick for each one in use. */
    private static JPanel customTls(Settings s) {
        String[][] supported = osertsuite.core.NetworkConfig.supported();
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.X_AXIS));
        p.setOpaque(false);
        p.setBorder(Ui.pad(4, 22, 0, 0));
        String[] keys = { "tls.custom.protocols", "tls.custom.ciphers" }, heads = { "Protocol", "Cipher" };
        int[] widths = { 200, 430 };
        for (int k = 0; k < 2; k++) {
            final String key = keys[k];
            final String[] names = supported[k];
            // Nothing chosen yet means everything: the list starts from what "all" would use.
            java.util.Set<String> chosen = new java.util.LinkedHashSet<>();
            String saved = s.get(key, "");
            if (saved.isBlank()) chosen.addAll(java.util.Arrays.asList(names));
            else for (String n : saved.split(",")) chosen.add(n.trim());
            final boolean[] on = new boolean[names.length];
            for (int i = 0; i < names.length; i++) on[i] = chosen.contains(names[i]);
            final String head = heads[k];
            javax.swing.table.AbstractTableModel m = new javax.swing.table.AbstractTableModel() {
                public int getRowCount() { return names.length; }
                public int getColumnCount() { return 2; }
                public String getColumnName(int c) { return c == 0 ? "Enabled" : head; }
                public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
                public boolean isCellEditable(int r, int c) { return c == 0; }
                public Object getValueAt(int r, int c) { return c == 0 ? (Object) on[r] : names[r]; }
                public void setValueAt(Object v, int r, int c) {
                    on[r] = Boolean.TRUE.equals(v);
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < names.length; i++) if (on[i]) sb.append(sb.length() > 0 ? "," : "").append(names[i]);
                    s.set(key, sb.toString());
                }
            };
            JTable t = new JTable(m);
            Ui.styleTable(t);
            Ui.exactWidths(t, 60, widths[k] - 62);
            JScrollPane sp = Ui.scroll(t);
            sp.setPreferredSize(new Dimension(widths[k], 150));
            sp.setMaximumSize(new Dimension(widths[k], 150));
            p.add(sp);
            if (k == 0) p.add(Box.createHorizontalStrut(10));
        }
        p.add(Box.createHorizontalGlue());
        return p;
    }

    /** Ask for a PKCS#12 file, its password and the host it is for, and read the certificate out of it. */
    private static String[] addClientCertificate(JComponent parent) {
        JTextField host = Ui.field("", 24), file = Ui.field("", 24);
        JPasswordField password = Ui.passwordField("");
        password.setFont(Ui.PLAIN);
        JButton pick = Ui.button(I18n.t("Select file ..."));
        pick.addActionListener(e -> {
            JFileChooser fc = new osertsuite.ui.FileChooser();
            fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("PKCS#12 (*.p12, *.pfx)", "p12", "pfx"));
            if (fc.showOpenDialog(pick) == JFileChooser.APPROVE_OPTION) file.setText(fc.getSelectedFile().getAbsolutePath());
        });
        JPanel form = Ui.vbox(Ui.label(I18n.t("Destination host (leave blank for any host; * matches any sequence of characters):")), host,
                Box.createVerticalStrut(8), Ui.label(I18n.t("Certificate file (PKCS#12):")), Ui.row(file, pick),
                Box.createVerticalStrut(8), Ui.label(I18n.t("Password:")), password);
        form.setBorder(Ui.pad(10, 10, 10, 10));
        while (true) {
            if (JOptionPane.showConfirmDialog(parent, form, I18n.t("Client TLS certificate"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return null;
            String pw = new String(password.getPassword());
            try {
                String[] d = osertsuite.core.NetworkConfig.describeClientCertificate(file.getText().strip(), pw);
                return new String[] { "true", host.getText().strip(), "PKCS12", d[0], d[1], d[2], d[3], d[4], file.getText().strip(), pw };
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(parent, I18n.t("The certificate could not be read: {0}", ex.getMessage()), I18n.t("Client TLS certificate"), JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    /** The full details of a server certificate, from its stored encoding. */
    private static void showCertificate(JComponent parent, String base64) {
        String text;
        try {
            java.security.cert.X509Certificate x = (java.security.cert.X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509")
                    .generateCertificate(new java.io.ByteArrayInputStream(java.util.Base64.getDecoder().decode(base64)));
            StringBuilder sb = new StringBuilder();
            sb.append("Subject:      ").append(x.getSubjectX500Principal().getName()).append('\n');
            sb.append("Issuer:       ").append(x.getIssuerX500Principal().getName()).append('\n');
            sb.append("Serial:       ").append(x.getSerialNumber().toString(16)).append('\n');
            sb.append("Valid from:   ").append(x.getNotBefore()).append('\n');
            sb.append("Valid to:     ").append(x.getNotAfter()).append('\n');
            sb.append("Signature:    ").append(x.getSigAlgName()).append('\n');
            sb.append("Public key:   ").append(x.getPublicKey().getAlgorithm()).append('\n');
            if (x.getSubjectAlternativeNames() != null) sb.append("Alt names:    ").append(x.getSubjectAlternativeNames()).append('\n');
            byte[] sha = Digests.sha256(x.getEncoded());
            StringBuilder fp = new StringBuilder();
            for (byte b : sha) fp.append(fp.length() > 0 ? ":" : "").append(String.format("%02X", b));
            sb.append("SHA-256:      ").append(fp).append('\n');
            text = sb.toString();
        } catch (Exception e) {
            text = "The certificate could not be read: " + e.getMessage();
        }
        JTextArea area = new JTextArea(text, 12, 80);
        area.setEditable(false);
        area.setFont(Ui.MONO);
        JOptionPane.showMessageDialog(parent, Ui.scroll(area), I18n.t("Server TLS certificate"), JOptionPane.PLAIN_MESSAGE);
    }

    public static SettingsPage http(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        p.block(I18n.t("Allowed redirect types"), SettingsPage.Kind.PROJECT,
                I18n.t("The kinds of redirection OSERT Suite follows, wherever it is set to follow redirections."),
                () -> SettingsPage.clearPrefix(s, "http.redirect."),
                osertsuite.ui.Sections.text(I18n.t("When following redirections, understand the following types:")),
                osertsuite.ui.Sections.gap(5),
                SettingsPage.check(s, "http.redirect.3xx", true, I18n.t("3xx status code with Location header")),
                SettingsPage.check(s, "http.redirect.refreshHeader", true, I18n.t("Refresh header")),
                SettingsPage.check(s, "http.redirect.metaRefresh", true, I18n.t("Meta refresh tag")),
                SettingsPage.check(s, "http.redirect.javascript", false, I18n.t("JavaScript-driven")),
                SettingsPage.check(s, "http.redirect.anyLocation", false, I18n.t("Any status code with Location header")));
        // The same tables as the target scope, over the URLs whose responses do not end.
        osertsuite.ui.ScopeEditor streaming = new osertsuite.ui.ScopeEditor(ctx, ctx.streamingScope(), "http.streaming.advanced", true);
        ctx.addScopeListener(ctx::saveDropScope);
        p.block(I18n.t("Streaming responses"), SettingsPage.Kind.PROJECT,
                I18n.t("URLs whose responses are \"streaming\": they keep arriving and never end."),
                () -> { SettingsPage.clearPrefix(s, "http.streaming."); streaming.refresh(); },
                osertsuite.ui.Sections.text(I18n.t("How a streaming response is treated depends on the tool:\n"
                        + "\u2022 Proxy hands the data on to the client as it arrives.\n"
                        + "\u2022 Repeater shows the response growing as the data arrives. Its time limit is under Tools > Repeater > Streaming responses timeout.\n"
                        + "\u2022 The other tools do not read streaming responses and close the connection."), 1),
                osertsuite.ui.Sections.gap(5),
                streaming,
                osertsuite.ui.Sections.gap(10),
                SettingsPage.check(s, "http.streaming.store", true, I18n.t("Store streaming responses (may result in large temp files)")),
                SettingsPage.check(s, "http.streaming.stripChunked", true, I18n.t("Strip chunked encoding metadata in streaming responses")),
                SettingsPage.check(s, "http.streaming.eventStream", true, I18n.t("<html>Treat responses with the <code>text/event-stream</code> MIME type as streaming</html>")));
        p.block(I18n.t("Status 100 response handling"), SettingsPage.Kind.PROJECT,
                I18n.t("Controls how interim 100 Continue responses are handled."),
                () -> { s.setBool("http.100.understand", true); s.setBool("http.100.remove", false); },
                SettingsPage.check(s, "http.100.understand", true, I18n.t("Understand 100 Continue responses")),
                SettingsPage.check(s, "http.100.remove", false, I18n.t("Remove 100 Continue headers")));
        p.block("HTTP/1", SettingsPage.Kind.PROJECT, I18n.t("Connection reuse for HTTP/1."),
                () -> s.setBool("http.keepAlive", false),
                SettingsPage.check(s, "http.keepAlive", false, I18n.t("Use keep-alive for HTTP/1 if the server supports it")));
        p.block("HTTP/2", SettingsPage.Kind.PROJECT, I18n.t("Controls whether the tools use HTTP/2 with servers that offer it over TLS."),
                () -> s.setBool("http.http2", true),
                SettingsPage.check(s, "http.http2", true, I18n.t("Default to HTTP/2 if the server supports it")));
        p.block(I18n.t("Response handling"), SettingsPage.Kind.PROJECT, I18n.t("Controls how the tools handle response bodies and rendered pages."),
                () -> { s.setBool("http.unpackGzip", true); s.setBool("render.allowHttp", false); },
                SettingsPage.check(s, "http.unpackGzip", true, I18n.t("Unpack gzip / deflate in responses")),
                SettingsPage.check(s, "render.allowHttp", false, I18n.t("Allow the renderer to make HTTP requests (for images, etc.)")));
        return p;
    }
}
