package opensuite.dashboard;

import opensuite.engine.OAuth2Scheme;
import opensuite.engine.ScanAuth;
import opensuite.spider.Cdp.JsonValue;
import opensuite.ui.Theme;
import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetDropEvent;
import java.io.File;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * API-only scan, step one: upload an API definition (OpenAPI / Swagger in JSON or YAML,
 * or a SOAP WSDL) from a URL, with optional auth, or from a file (drag and
 * drop or a chooser). The definition is parsed into endpoints the API details
 * step lists and the scan seeds from.
 */
public final class ApiDefinitionPanel extends JPanel {

    public record Endpoint(String method, String path, String summary) {}
    public record Auth(String type, String name, String value) {}

    private final JTextField url = Ui.field("");
    private final JLabel fileLabel = Ui.label("Drag and drop file");
    private final JLabel status = Ui.label("");
    private final List<Endpoint> endpoints = new ArrayList<>();
    private String source = "";
    private String baseUrl = "";
    private Auth auth;
    private OAuth2Dialog.Entry oauth2;
    private final JButton oauth2Button = Ui.button("OAuth2 client credentials...", "Log the scan in to the API with a token it keeps renewed");
    private Runnable onChange;

    public ApiDefinitionPanel() {
        super(new BorderLayout());
        setOpaque(false);
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setOpaque(false);

        add(col, Ui.note("Upload an API definition (OpenAPI or Swagger in JSON or YAML, or a SOAP WSDL) from a URL or file."));
        add(col, Box.createVerticalStrut(14));
        add(col, Ui.bold("Upload from URL"));
        JButton addAuth = Ui.button("Add Auth", "Credentials used to fetch the definition");
        JButton upload = Ui.primaryButton("Upload", "Fetch and parse the definition");
        addAuth.addActionListener(e -> {
            Auth a = AddAuthDialog.show(this, auth);
            if (a != null) { auth = a; addAuth.setText(a.type().equals("None") ? "Add Auth" : "Auth: " + a.type()); }
        });
        upload.addActionListener(e -> fetch());
        add(col, Ui.row(url, addAuth, upload));
        add(col, Box.createVerticalStrut(10));
        JLabel or = Ui.label("Or");
        or.setForeground(Theme.MUTED);
        add(col, or);
        add(col, Box.createVerticalStrut(10));
        add(col, Ui.bold("Upload from file"));

        JPanel drop = new JPanel(new GridBagLayout());
        drop.setBackground(Theme.SURFACE);
        drop.setBorder(BorderFactory.createDashedBorder(Theme.BORDER, 6, 4));
        drop.setPreferredSize(new Dimension(520, 120));
        drop.setMaximumSize(new Dimension(520, 120));
        fileLabel.setForeground(Theme.MUTED);
        drop.add(fileLabel, new GridBagConstraints());
        drop.setDropTarget(new DropTarget() {
            @Override public synchronized void drop(DropTargetDropEvent e) {
                try {
                    e.acceptDrop(DnDConstants.ACTION_COPY);
                    Object data = e.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (data instanceof List<?> files && !files.isEmpty() && files.get(0) instanceof File f) loadFile(f);
                } catch (Exception ex) { status.setText("Could not read the dropped file: " + ex.getMessage()); }
            }
        });
        add(col, drop);
        add(col, Box.createVerticalStrut(8));
        JButton pick = Ui.button("Upload file", "Choose a definition file");
        pick.addActionListener(e -> {
            JFileChooser fc = new opensuite.ui.FileChooser();
            if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) loadFile(fc.getSelectedFile());
        });
        add(col, pick);
        add(col, Box.createVerticalStrut(14));
        add(col, Ui.bold("Authorisation for the scan"));
        oauth2Button.addActionListener(e -> {
            OAuth2Dialog.Entry made = OAuth2Dialog.show(this, oauth2 != null ? oauth2 : new OAuth2Dialog.Entry("", "", "", ""));
            if (made != null) setOAuth2(made);
        });
        add(col, oauth2Button);
        add(col, Box.createVerticalStrut(10));
        status.setForeground(Theme.MUTED);
        add(col, status);
        add(col, BorderLayout.NORTH);
    }

    private static void add(JPanel col, Component c) {
        if (c instanceof JComponent jc) {
            jc.setAlignmentX(Component.LEFT_ALIGNMENT);
            if (jc instanceof JTextArea ta) Ui.sizeNote(ta, 560);
        }
        col.add(c);
    }

    public void onChange(Runnable r) { this.onChange = r; }
    public List<Endpoint> endpoints() { return new ArrayList<>(endpoints); }
    public String source() { return source; }
    public String baseUrl() { return baseUrl; }
    public Auth auth() { return auth; }

    /** What the scan logs in with: a token kept renewed from the OAuth2 entry, or null when none was entered. */
    public ScanAuth scanAuth() {
        if (oauth2 == null || !oauth2.complete()) return null;
        ScanAuth a = new ScanAuth();
        a.mode = ScanAuth.Mode.TOKEN;
        a.tokenSource = oauth2.source();
        return a;
    }

    void setOAuth2(OAuth2Dialog.Entry entry) {
        oauth2 = entry;
        oauth2Button.setText(entry.complete() ? "OAuth2: " + entry.clientId() : "OAuth2 client credentials...");
    }

    /** Seed URLs for the scan: one per endpoint, under the definition's base URL. */
    public List<String> seedUrls() {
        List<String> out = new ArrayList<>();
        String base = baseUrl.isEmpty() ? guessBase() : baseUrl;
        if (base.isEmpty()) return out;
        for (Endpoint e : endpoints) {
            String p = e.path().startsWith("/") ? e.path() : "/" + e.path();
            String u = base.endsWith("/") ? base.substring(0, base.length() - 1) + p : base + p;
            if (!out.contains(u)) out.add(u);
        }
        if (out.isEmpty()) out.add(base);
        return out;
    }

    private String guessBase() {
        try {
            URI u = URI.create(url.getText().strip());
            if (u.getHost() != null) return u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception ignore) { }
        return "";
    }

    /** The most of a definition that will be read, from a URL or a file alike. */
    static final int MAX_DEFINITION_BYTES = 16 << 20;

    private void fetch() {
        String u = url.getText().strip();
        if (u.isEmpty()) { status.setText("Enter the URL of the definition."); return; }
        status.setText("Fetching " + u + " ...");
        Thread t = new Thread(() -> {
            try {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(u))
                        .timeout(java.time.Duration.ofSeconds(30)).GET();
                if (auth != null) switch (auth.type()) {
                    case "Basic" -> b.header("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString((auth.name() + ":" + auth.value()).getBytes()));
                    case "Bearer" -> b.header("Authorization", "Bearer " + auth.value());
                    case "API key header" -> b.header(auth.name(), auth.value());
                    default -> { }
                }
                // Streamed and bounded as it arrives: a definition URL is
                // somebody else's server, and an endless or enormous body
                // must not be read whole into the heap (or held forever:
                // the request carries a timeout, and this thread is a daemon).
                HttpResponse<InputStream> r = HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
                byte[] bytes;
                try (InputStream in = r.body()) { bytes = in.readNBytes(MAX_DEFINITION_BYTES + 1); }
                if (bytes.length > MAX_DEFINITION_BYTES) {
                    SwingUtilities.invokeLater(() -> status.setText(
                            "Could not fetch the definition: it is larger than " + (MAX_DEFINITION_BYTES >> 20) + " MB"));
                    return;
                }
                String body = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                SwingUtilities.invokeLater(() -> parse(body, u));
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> status.setText("Could not fetch the definition: " + e.getMessage()));
            }
        }, "api-definition-fetch");
        t.setDaemon(true);
        t.start();
    }

    private void loadFile(File f) {
        fileLabel.setText(f.getName());
        long size;
        try {
            size = Files.size(f.toPath());
        } catch (Exception e) { status.setText("Could not read " + f.getName() + ": " + e.getMessage()); return; }
        if (size > MAX_DEFINITION_BYTES) {
            status.setText("Could not read " + f.getName() + ": it is larger than " + (MAX_DEFINITION_BYTES >> 20) + " MB");
            return;
        }
        // Read off the event thread, bounded as it streams (the size above
        // can lie by the time of the read): choosing a huge file must not
        // freeze the window before parsing even starts.
        status.setText("Reading " + f.getName() + " ...");
        Thread t = new Thread(() -> {
            try {
                byte[] bytes;
                try (InputStream in = Files.newInputStream(f.toPath())) { bytes = in.readNBytes(MAX_DEFINITION_BYTES + 1); }
                if (bytes.length > MAX_DEFINITION_BYTES) {
                    SwingUtilities.invokeLater(() -> status.setText(
                            "Could not read " + f.getName() + ": it is larger than " + (MAX_DEFINITION_BYTES >> 20) + " MB"));
                    return;
                }
                String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                SwingUtilities.invokeLater(() -> parse(text, f.getName()));
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> status.setText("Could not read " + f.getName() + ": " + e.getMessage()));
            }
        }, "api-definition-load");
        t.setDaemon(true);
        t.start();
    }

    /** OpenAPI 3 / Swagger 2 in JSON or YAML, or a WSDL: pull out the operations. */
    void parse(String text, String from) {
        endpoints.clear();
        baseUrl = "";
        String t = text.strip();
        try {
            if (t.startsWith("{")) {
                openApi(JsonValue.parse(t), from);
            } else if (looksLikeYaml(t)) {
                openApi(JsonValue.parse(opensuite.engine.YamlToJson.toJson(t)), from);
            } else if (t.contains("<definitions") || t.contains("wsdl:definitions") || t.contains("<description")) {
                Matcher loc = Pattern.compile("location=\"([^\"]+)\"").matcher(t);
                if (loc.find()) baseUrl = loc.group(1);
                Matcher op = Pattern.compile("<(?:wsdl:)?operation\\s+name=\"([^\"]+)\"").matcher(t);
                java.util.Set<String> seen = new java.util.LinkedHashSet<>();
                while (op.find()) seen.add(op.group(1));
                for (String n : seen) endpoints.add(new Endpoint("POST", "", n));
            } else {
                status.setText("Unrecognised definition: expected OpenAPI/Swagger (JSON or YAML) or a WSDL.");
                return;
            }
        } catch (Exception e) {
            status.setText("Could not parse the definition: " + e.getMessage());
            return;
        }
        source = from;
        status.setText(endpoints.size() + " endpoint(s) found in " + from + (baseUrl.isEmpty() ? "" : "  (base " + baseUrl + ")")
                + (oauth2 == null || oauth2.complete() ? "" : ". This API uses OAuth2 client credentials: enter them under Authorisation for the scan."));
        if (onChange != null) onChange.run();
    }

    /** A definition in YAML starts with its version key, which the format puts at the top: OpenAPI 3 and Swagger 2 both do. */
    static boolean looksLikeYaml(String text) {
        for (String line : text.split("\\R", 40)) {
            String l = line.strip();
            if (l.isEmpty() || l.startsWith("#") || l.equals("---")) continue;
            if (l.startsWith("openapi:") || l.startsWith("swagger:") || l.startsWith("\"openapi\":") || l.startsWith("'openapi':")) return true;
        }
        return false;
    }

    /** The operations, base address and OAuth2 scheme of an OpenAPI 3 or Swagger 2 definition, read as JSON. */
    private void openApi(JsonValue root, String from) {
            JsonValue servers = root.get("servers");
            if (servers != null && servers.isArray() && !servers.asArray().isEmpty()) {
                JsonValue s0 = servers.at(0).get("url");
                if (s0 != null && s0.isString()) baseUrl = s0.asString();
            }
            JsonValue host = root.get("host");
            if (baseUrl.isEmpty() && host != null && host.isString()) {
                JsonValue schemes = root.get("schemes");
                String scheme = schemes != null && schemes.isArray() && !schemes.asArray().isEmpty() ? schemes.at(0).asString() : "https";
                JsonValue bp = root.get("basePath");
                baseUrl = scheme + "://" + host.asString() + (bp != null && bp.isString() ? bp.asString() : "");
            }
            JsonValue paths = root.get("paths");
            if (paths != null && paths.isObject()) {
                for (String p : paths.keys()) {
                    JsonValue item = paths.get(p);
                    if (item == null || !item.isObject()) continue;
                    for (String m : item.keys()) {
                        String mu = m.toUpperCase();
                        if (!List.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS", "TRACE").contains(mu)) continue;
                        JsonValue op = item.get(m);
                        JsonValue sum = op == null ? null : op.get("summary");
                        endpoints.add(new Endpoint(mu, p, sum != null && sum.isString() ? sum.asString() : ""));
                    }
                }
            }
            if (baseUrl.isEmpty() && from.startsWith("http")) baseUrl = guessBase();
            // What the definition says seeds the entry, unless the user has typed a complete one.
            OAuth2Scheme found = OAuth2Scheme.find(root);
            if (found != null && (oauth2 == null || !oauth2.complete())) {
                found = found.resolvedAgainst(baseUrl);
                setOAuth2(new OAuth2Dialog.Entry(found.tokenUrl(), oauth2 == null ? "" : oauth2.clientId(), "", String.join(" ", found.scopes())));
            }
    }

    /** The "Add Auth" dialog: how to authenticate when fetching the definition. */
    static final class AddAuthDialog {
        static Auth show(Component parent, Auth current) {
            JComboBox<String> type = Ui.combo(new String[]{"None", "Basic", "Bearer", "API key header"});
            JTextField name = Ui.field(current == null ? "" : current.name());
            JPasswordField value = Ui.passwordField(current == null ? "" : current.value());
            value.setFont(Ui.PLAIN);
            JLabel nameLabel = Ui.label("Username:");
            JLabel valueLabel = Ui.label("Password:");
            if (current != null) type.setSelectedItem(current.type());
            Runnable sync = () -> {
                String ty = String.valueOf(type.getSelectedItem());
                nameLabel.setText(switch (ty) { case "API key header" -> "Header name:"; case "Basic" -> "Username:"; default -> ""; });
                valueLabel.setText(switch (ty) { case "Bearer" -> "Token:"; case "API key header" -> "Key:"; default -> "Password:"; });
                name.setEnabled(ty.equals("Basic") || ty.equals("API key header"));
                value.setEnabled(!ty.equals("None"));
            };
            type.addActionListener(e -> sync.run());
            sync.run();
            JPanel form = new JPanel(new GridBagLayout());
            form.setOpaque(false);
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(4, 4, 4, 4); c.anchor = GridBagConstraints.LINE_START;
            // The three inputs are one width and keep it: a grid falls back to an input's
            // smallest size, a few pixels, if the window is even slightly short of room.
            // The label column is as wide as its longest wording, so nothing moves with the type.
            Dimension box = new Dimension(Ui.em(260), Math.max(name.getPreferredSize().height, type.getPreferredSize().height));
            for (JComponent in : new JComponent[] {type, name, value}) { in.setPreferredSize(box); in.setMinimumSize(box); }
            JLabel typeLabel = Ui.label("Auth type:");
            int lw = new JLabel("Header name:").getFontMetrics(Ui.PLAIN).stringWidth("Header name:") + Ui.em(6);
            for (JLabel l : new JLabel[] {typeLabel, nameLabel, valueLabel}) {
                Dimension d = new Dimension(lw, box.height);
                l.setPreferredSize(d); l.setMinimumSize(d);
            }
            GridBagConstraints in = (GridBagConstraints) c.clone();
            in.gridx = 1; in.fill = GridBagConstraints.HORIZONTAL; in.weightx = 1;
            c.gridx = 0; c.gridy = 0; form.add(typeLabel, c); in.gridy = 0; form.add(type, in);
            c.gridx = 0; c.gridy = 1; form.add(nameLabel, c); in.gridy = 1; form.add(name, in);
            c.gridx = 0; c.gridy = 2; form.add(valueLabel, c); in.gridy = 2; form.add(value, in);
            int ok = JOptionPane.showConfirmDialog(parent, form, "Add Auth", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (ok != JOptionPane.OK_OPTION) return null;
            return new Auth(String.valueOf(type.getSelectedItem()), name.getText().strip(), new String(value.getPassword()));
        }
    }
}
