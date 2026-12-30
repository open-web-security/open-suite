package opensuite.ui;

import opensuite.i18n.I18n;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import java.awt.*;

/**
 * The about box: the logo, the build, what it runs on, and where the project
 * lives. Links open in the desktop browser. The window does not hold the
 * application while it is open.
 */
public final class AboutDialog {

    private AboutDialog() {}

    private static final String REPO = "https://github.com/open-web-security/open-suite";
    private static final String SITE = "https://open-web-security.github.io/open-suite/";

    /** The About window that is open, so a second request brings it forward and does not open another. */
    private static JDialog open;

    /**
     * Show the About window. It does not hold the application: a window that must be answered before anything else
     * works leaves the application looking frozen whenever a desktop keeps it underneath the main one, and there is
     * nothing in About that must be answered.
     */
    public static void show(Component parent) {
        if (open != null && open.isDisplayable()) { open.toFront(); open.requestFocus(); return; }
        Window owner = parent instanceof Window w ? w : parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        open = build(owner);
        open.setVisible(true);
        open.toFront();
    }

    /** The About window, not yet shown: its content, a Close button, and Escape to close it. */
    static JDialog build(Window owner) {
        JPanel panel = new JPanel(new BorderLayout(18, 0));
        panel.setOpaque(false);
        panel.setBorder(Ui.pad(6, 6, 6, 10));

        JLabel logo = new JLabel(AppIcon.icon(96));
        logo.setVerticalAlignment(SwingConstants.TOP);
        panel.add(logo, BorderLayout.WEST);

        JEditorPane text = new JEditorPane("text/html", html());
        text.setEditable(false);
        text.setOpaque(false);
        text.setFont(Ui.PLAIN);
        text.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        text.addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) open(e.getURL().toString());
        });
        panel.add(text, BorderLayout.CENTER);

        JDialog d = new JDialog(owner, I18n.t("About Open Suite"), Dialog.ModalityType.MODELESS);
        d.setIconImages(AppIcon.images());
        JButton close = Ui.button(I18n.t("Close"));
        close.addActionListener(e -> d.dispose());
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        south.setOpaque(false);
        south.add(close);
        JPanel all = new JPanel(new BorderLayout(0, 10));
        all.setBackground(Theme.BG);
        all.setBorder(Ui.pad(14, 14, 12, 14));
        all.add(panel, BorderLayout.CENTER);
        all.add(south, BorderLayout.SOUTH);
        d.setContentPane(all);
        d.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        d.getRootPane().registerKeyboardAction(e -> d.dispose(), KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        d.getRootPane().setDefaultButton(close);
        d.setResizable(false);
        d.pack();
        d.setLocationRelativeTo(owner);
        return d;
    }

    private static String html() {
        String accent = String.format("#%06x", Theme.ACCENT.getRGB() & 0xFFFFFF);
        String muted = String.format("#%06x", Theme.MUTED.getRGB() & 0xFFFFFF);
        StringBuilder sb = new StringBuilder();
        sb.append("<html><body style='font-family:").append(Theme.uiFontFamily()).append(";font-size:12pt;width:380px'>");
        sb.append("<div style='font-size:16pt;font-weight:bold'>Open Suite</div>");
        sb.append("<p>").append(I18n.t("An open-source web security testing suite built around an intercepting proxy.")).append("</p>");
        sb.append("<table cellpadding='1' cellspacing='0'>");
        row(sb, I18n.t("Build"), Main.VERSION);
        row(sb, I18n.t("Scan engine"), engineVersion());
        row(sb, "Java", System.getProperty("java.vendor") + " " + System.getProperty("java.version"));
        row(sb, I18n.t("System"), System.getProperty("os.name") + " " + System.getProperty("os.version")
                + " (" + System.getProperty("os.arch") + ")");
        row(sb, I18n.t("Licence"), "GNU AGPL v3.0");
        sb.append("</table>");
        sb.append("<p>");
        link(sb, accent, REPO, I18n.t("Source and issues on GitHub"));
        link(sb, accent, REPO + "/releases/latest", I18n.t("Latest release"));
        link(sb, accent, SITE, I18n.t("Project site"));
        link(sb, accent, REPO + "/blob/main/CONTRIBUTING.md", I18n.t("How to contribute"));
        sb.append("</p>");
        sb.append("<div style='color:").append(muted).append("'>").append(I18n.t("Built by its community. Every contribution is credited.")).append("</div>");
        sb.append("</body></html>");
        return sb.toString();
    }

    private static void row(StringBuilder sb, String k, String v) {
        sb.append("<tr><td style='padding-right:14px'><b>").append(k).append("</b></td><td>")
          .append(v == null ? "-" : v).append("</td></tr>");
    }

    private static void link(StringBuilder sb, String colour, String url, String label) {
        sb.append("<a href='").append(url).append("' style='color:").append(colour)
          .append("'>").append(label).append("</a><br>");
    }

    private static String engineVersion() {
        try { return opensuite.engine.ZapEngine.describe(); }
        catch (Exception e) { return "ZAP"; }
    }

    /** Whether {@code url} is a web address, the only kind this hands to the system to open; see {@link WebLinks}. */
    public static boolean isWebAddress(String url) { return WebLinks.isWebAddress(url); }

    /** Open a web address in the system's browser; any other kind of address is not opened, and the user is told so. */
    public static void open(String url) { WebLinks.open(url); }
}
