package osertsuite.dashboard;


import osertsuite.i18n.I18n;
import osertsuite.engine.ClientCredentialsSource;
import osertsuite.engine.TokenSource;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;
import java.util.List;

/**
 * The OAuth2 client credentials entry of an API-only scan: where to ask for a
 * token, who is asking, and a button that asks once so a wrong secret shows
 * before the scan starts.
 */
final class OAuth2Dialog {

    /** What the user entered. The secret is held for the scan's life, since a scan started again needs it; it is never printed. */
    record Entry(String tokenUrl, String clientId, String secret, String scopes) {
        List<String> scopeList() { return Arrays.stream(scopes.trim().split("[\\s,]+")).filter(s -> !s.isEmpty()).toList(); }
        TokenSource source() { return new ClientCredentialsSource(tokenUrl, clientId, secret, scopeList()); }
        @Override public String toString() { return "Entry[" + tokenUrl + ", " + clientId + "]"; }   // never the secret
        boolean complete() { return !tokenUrl.isBlank() && !clientId.isBlank() && !secret.isEmpty(); }
    }

    private OAuth2Dialog() { }

    /** True for an http:// address, which would send the secret unencrypted. */
    static boolean plainHttp(String url) { return url.strip().regionMatches(true, 0, "http://", 0, 7); }

    /** Ask for the entry, starting from {@code current} (or the definition's own scheme). Null when cancelled. */
    static Entry show(Component parent, Entry current) {
        JTextField url = Ui.field(current.tokenUrl()), id = Ui.field(current.clientId()), scopes = Ui.field(current.scopes());
        JPasswordField secret = Ui.passwordField(current.secret());
        secret.setFont(Ui.PLAIN);
        JLabel result = Ui.label(" ");
        result.setForeground(Theme.MUTED);
        java.util.function.Supplier<Entry> typed = () -> new Entry(url.getText().strip(), id.getText().strip(), new String(secret.getPassword()), scopes.getText().strip());
        JButton test = Ui.button(I18n.t("Get token"), I18n.t("Ask the token URL for a token now, to check the credentials"));
        test.addActionListener(e -> {
            Entry entry = typed.get();
            if (!entry.complete()) { result.setText(I18n.t("Enter the token URL, the client id and the secret.")); return; }
            test.setEnabled(false);
            result.setText(I18n.t("Asking for a token ..."));
            new Thread(() -> {
                String said;
                try {
                    TokenSource.Token t = entry.source().fetch();
                    said = "Token received, valid for " + Math.max(0, (t.expiresAtMillis() - System.currentTimeMillis()) / 1000) + " s.";
                } catch (Exception ex) { said = "No token: " + ex.getMessage(); }
                String shown = said;
                SwingUtilities.invokeLater(() -> { result.setText(shown); test.setEnabled(true); });
            }, "oauth2-get-token").start();
        });
        JLabel plain = Ui.label(I18n.t("Warning: http sends the secret unencrypted. Use https."));
        plain.setForeground(Theme.MUTED);
        plain.setVisible(plainHttp(url.getText()));
        url.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void sync() { plain.setVisible(plainHttp(url.getText())); }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { sync(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { sync(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { sync(); }
        });
        JPanel form = Ui.form(I18n.t("Token URL:"), url, I18n.t("Client id:"), id, I18n.t("Client secret:"), secret, I18n.t("Scopes:"), scopes);
        JPanel body = new JPanel(new BorderLayout(0, 6));
        body.setOpaque(false);
        body.add(form, BorderLayout.CENTER);
        JPanel south = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        south.setOpaque(false);
        south.add(test);
        south.add(result);
        JPanel notes = new JPanel(new BorderLayout());
        notes.setOpaque(false);
        notes.add(plain, BorderLayout.NORTH);
        notes.add(south, BorderLayout.SOUTH);
        body.add(notes, BorderLayout.SOUTH);
        if (JOptionPane.showConfirmDialog(parent, body, I18n.t("OAuth2 client credentials"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
                != JOptionPane.OK_OPTION) return null;
        return typed.get();
    }
}
