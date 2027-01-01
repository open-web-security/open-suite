package osertsuite.discover;


import osertsuite.i18n.I18n;
import osertsuite.core.ToolModule;
import osertsuite.ui.AppIcon;
import osertsuite.ui.Glyphs;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;
import osertsuite.ui.Unbuilt;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;

/**
 * The Discover tool: a landing page with a hero band, resource links and a
 * gallery of features, then the getting-started guide and the roadmap.
 *
 * <p>The roadmap is generated from {@link Unbuilt#all()} - every planned but
 * unbuilt feature with its location and reference code - so the list stays in
 * step with the placeholders in the interface.
 */
public class DiscoverTool implements ToolModule {

    @Override public String name() { return "discover"; }

    @Override public boolean alwaysTabbed() { return true; }

    @Override public Tab[] tabs() {
        return new Tab[]{
                new Tab(I18n.t("Getting started"), fromTheTop(Ui.scroll(landing()))),
                new Tab(I18n.t("Roadmap"), roadmap()),
        };
    }

    /**
     * A page that opens at its top. Text inside it would otherwise pull the
     * view down to itself as the page is first laid out, cutting off the
     * heading. Scrolling by hand afterwards is left alone until the page is
     * next opened.
     */
    private static JScrollPane fromTheTop(JScrollPane sp) {
        Runnable top = () -> SwingUtilities.invokeLater(() -> SwingUtilities.invokeLater(
                () -> sp.getViewport().setViewPosition(new Point(0, 0))));
        sp.addHierarchyListener(e -> {
            if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0 && sp.isShowing()) top.run();
        });
        return sp;
    }

    /**
     * The page: as wide as the window while the window is wide enough to lay it out, and scrolling sideways below
     * that, instead of being as wide as its widest row and cutting the rest off.
     */
    static final class Page extends JPanel implements Scrollable {
        static final int LEAST_WIDTH = 640;
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(16, r.height - 32); }
        @Override public boolean getScrollableTracksViewportWidth() { return !(getParent() instanceof JViewport v) || v.getWidth() >= LEAST_WIDTH; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** Hero band, resource cards, "Discover more" gallery, then the four-step guide. */
    private JComponent landing() {
        JPanel root = new Page();
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
        root.setBackground(Theme.BG);

        // Hero band.
        JPanel hero = new JPanel(new GridBagLayout()) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setPaint(new GradientPaint(0, 0, new Color(0x16, 0x18, 0x2E), getWidth(), getHeight(), new Color(0x0E, 0x10, 0x20)));
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(Theme.ACCENT.getRed(), Theme.ACCENT.getGreen(), Theme.ACCENT.getBlue(), 90));
                g2.setStroke(new BasicStroke(2f));
                g2.drawLine(getWidth() / 4, getHeight(), getWidth() / 2, 0);
                g2.dispose();
            }
        };
        hero.setPreferredSize(new Dimension(10, 260));
        hero.setMaximumSize(new Dimension(Integer.MAX_VALUE, 260));
        JPanel heroText = new JPanel();
        heroText.setLayout(new BoxLayout(heroText, BoxLayout.Y_AXIS));
        heroText.setOpaque(false);
        JLabel headline = new JLabel("<html>OSERT Suite, <span style='color:" + Theme.hex(Theme.ACCENT) + "'>open.</span></html>");
        headline.setFont(new Font("Dialog", Font.BOLD, 36));
        headline.setForeground(Color.WHITE);
        JLabel blurb = new JLabel(blurbHtml(560));
        blurb.setFont(new Font("Dialog", Font.PLAIN, 16));
        blurb.setForeground(new Color(0xE6, 0xE6, 0xEA));
        JLabel small = new JLabel(I18n.t("Free under the AGPL. No accounts, no licence keys."));
        small.setFont(Ui.PLAIN);
        small.setForeground(new Color(0xB0, 0xB4, 0xC0));
        JButton start = Ui.primaryButton(I18n.t("Get started"), I18n.t("Go to the four-step guide below"));
        start.addActionListener(e -> {
            Container p = root.getParent();
            while (p != null && !(p instanceof JScrollPane)) p = p.getParent();
            if (p instanceof JScrollPane sp) sp.getVerticalScrollBar().setValue(sp.getVerticalScrollBar().getMaximum());
        });
        JButton learn = Ui.button(I18n.t("Learn more"), I18n.t("Open the project page"));
        learn.setIcon(Glyphs.help(14, Theme.ICON));
        learn.addActionListener(e -> Unbuilt.openProject(root));
        for (JComponent c : new JComponent[]{headline, blurb, small, Ui.row(start, learn)}) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            heroText.add(c);
            heroText.add(Box.createVerticalStrut(12));
        }
        JPanel heroRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 30, 0));
        heroRow.setOpaque(false);
        heroRow.add(new JLabel(AppIcon.icon(96)));
        heroRow.add(heroText);
        hero.add(heroRow, new GridBagConstraints());
        // The sentence is 560 wide where the band allows it, and narrower (so it wraps) where it does not.
        hero.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) {
                blurb.setText(blurbHtml(560));
                int shown = blurb.getPreferredSize().width;
                int room = hero.getWidth() - 96 - 30 * 3;
                if (shown > room) blurb.setText(blurbHtml(blurbWidth(560, shown, room)));
            }
        });
        root.add(hero);

        // Resource cards.
        JPanel cards = new ResponsiveGrid(228, 5, 16);
        cards.setOpaque(false);
        cards.setBorder(Ui.pad(16, 24, 16, 24));
        cards.add(resource("Documentation", "README and guides", Glyphs.book(28, Theme.ICON), Unbuilt.DOCS_URL));
        cards.add(resource("Roadmap", "planned features", Glyphs.arrow(28, Theme.ICON, 0), Unbuilt.PROJECT_URL + "/blob/main/ROADMAP.md"));
        cards.add(resource("Issues", "bugs and ideas", Glyphs.help(28, Theme.ICON), Unbuilt.PROJECT_URL + "/issues"));
        cards.add(resource("Releases", "download the latest", Glyphs.export(28, Theme.ICON), Unbuilt.PROJECT_URL + "/releases"));
        cards.add(resource("Contributing", "how to contribute", Glyphs.github(28, Theme.ICON), Unbuilt.PROJECT_URL + "/blob/main/CONTRIBUTING.md"));
        root.add(cards);

        // The other projects of OSERT, each at its own repository.
        JLabel projects = new JLabel(I18n.t("OSERT projects"));
        projects.setFont(new Font("Dialog", Font.BOLD, 22));
        projects.setAlignmentX(Component.CENTER_ALIGNMENT);
        projects.setBorder(Ui.pad(16, 0, 0, 0));
        root.add(projects);
        JPanel family = new ResponsiveGrid(228, 4, 16);
        family.setOpaque(false);
        family.setBorder(Ui.pad(16, 24, 16, 24));
        family.add(resource("OSERT Rules", "scan rules for the engine", Glyphs.github(28, Theme.ICON), "https://github.com/osert-org/osert-rules"));
        family.add(resource("OSERT Labs", "vulnerability labs", Glyphs.github(28, Theme.ICON), "https://github.com/osert-org/osert-labs"));
        family.add(resource("OSERT Extensions", "the extension store", Glyphs.github(28, Theme.ICON), "https://github.com/osert-org/osert-extensions"));
        family.add(resource("OSERT", "research and publications", Glyphs.book(28, Theme.ICON), "https://osert.org"));
        root.add(family);

        // Discover more: feature tiles.
        JLabel more = new JLabel(I18n.t("Discover more"));
        more.setFont(new Font("Dialog", Font.BOLD, 22));
        more.setAlignmentX(Component.CENTER_ALIGNMENT);
        more.setBorder(Ui.pad(16, 0, 8, 0));
        root.add(more);
        JPanel gallery = new ResponsiveGrid(280, 4, 16);
        gallery.setOpaque(false);
        gallery.setBorder(Ui.pad(8, 24, 24, 24));
        gallery.add(tile("Command palette", "Press Ctrl+K and type a destination: any tool, sub-tab or setting.", "proxy|\n> Go to Proxy\n> Go to Proxy > HTTP history\n> Go to Proxy > Intercept"));
        gallery.add(tile("Scripts", "Filters, custom actions and scan checks are short Java scripts stored in a single library.", "boolean matches(\n    HttpRequestResponse r,\n    Utilities u) {\n  return r.hasResponse();\n}"));
        gallery.add(tile("Intruder", "Payload positions, four attack types, resource pools and grep rules.", "POST /login HTTP/1.1\nHost: §target§\n\nuser=§admin§&pass=§x§"));
        gallery.add(tile("Inspector", "Every message editor includes an inspector for attributes, parameters and headers.", "Request attributes      2\nRequest query params    3\nRequest headers        19"));
        root.add(gallery);

        root.add(gettingStarted());
        return root;
    }

    /** The hero sentence as a block of the given width. */
    private static String blurbHtml(int width) {
        return "<html><div style='width:" + width + "px'>" + I18n.t("A free, open-source web security testing suite: proxy, crawler, scanner, Intruder, Repeater and more, built on the ZAP engine and shaped by its community.") + "</div></html>";
    }

    /** The style width that makes the hero sentence, which shows {@code shown} wide at {@code base}, fit {@code room}: not below 220 shown. */
    public static int blurbWidth(int base, int shown, int room) {
        return shown <= room ? base : Math.max(1, (int) ((long) base * Math.max(220, room) / shown));
    }

    private JComponent resource(String title, String sub, Icon icon, String url) {
        JPanel p = new JPanel(new BorderLayout(10, 0));
        p.setOpaque(false);
        JLabel ic = new JLabel(icon);
        ic.setOpaque(true);
        ic.setBackground(Theme.SURFACE);
        ic.setPreferredSize(new Dimension(56, 56));
        ic.setHorizontalAlignment(SwingConstants.CENTER);
        p.add(ic, BorderLayout.WEST);
        JPanel text = new JPanel(new GridLayout(2, 1));
        text.setOpaque(false);
        JLabel t = Ui.bold(I18n.t(title));
        JLabel s = Ui.label(I18n.t(sub));
        s.setForeground(Theme.MUTED);
        text.add(t); text.add(s);
        p.add(text, BorderLayout.CENTER);
        p.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        p.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                osertsuite.ui.WebLinks.open(url);
            }
        });
        return p;
    }

    private JComponent tile(String title, String desc, String sample) {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.setBackground(Theme.CARD);
        p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Ui.GRID), Ui.pad(10, 12, 10, 12)));
        JTextArea code = new JTextArea(sample);
        code.setFont(Ui.MONO);
        code.setEditable(false);
        code.setBackground(Theme.SURFACE);
        code.setBorder(Ui.pad(8, 8, 8, 8));
        p.add(code, BorderLayout.CENTER);
        JPanel text = new JPanel(new BorderLayout());
        text.setOpaque(false);
        text.add(Ui.bold(I18n.t(title)), BorderLayout.NORTH);
        JTextArea d = Ui.note(I18n.t(desc));
        Ui.sizeNote(d, 260);
        text.add(d, BorderLayout.CENTER);
        p.add(text, BorderLayout.SOUTH);
        return p;
    }

    private JComponent gettingStarted() {
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(Ui.pad(16, 24, 24, 24));
        root.setOpaque(false);

        JPanel head = new JPanel();
        head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
        head.setOpaque(false);
        JLabel h = Ui.heading(I18n.t("Getting started"));
        h.setAlignmentX(Component.LEFT_ALIGNMENT);
        JComponent intro = Ui.note(I18n.t("OSERT Suite is a free, open-source web security "
                + "testing suite. A typical workflow follows these four steps."));
        intro.setAlignmentX(Component.LEFT_ALIGNMENT);
        intro.setMaximumSize(new Dimension(900, intro.getPreferredSize().height));
        head.add(h);
        head.add(Box.createVerticalStrut(4));
        head.add(intro);
        root.add(head, BorderLayout.NORTH);

        JPanel cards = new JPanel(new GridLayout(2, 2, 12, 12));
        cards.setOpaque(false);
        cards.add(card("1. Set the target scope",
                "Choose which hosts and URLs are in scope on the Target > Scope tab, so that the tools act only on the targets you intend to test."));
        cards.add(card("2. Map the website",
                "Browse the target through the proxy, or run a crawl, to build the site map on the Target tab and discover content and features."));
        cards.add(card("3. Analyse the attack surface",
                "Review the site map and proxy history to understand parameters, endpoints and technologies worth testing."));
        cards.add(card("4. Test for vulnerabilities",
                "Run a scan from the Dashboard, and use Intruder, Repeater and the other tools to investigate findings manually."));
        JPanel cardsWrap = new JPanel(new BorderLayout());
        cardsWrap.setOpaque(false);
        cardsWrap.add(cards, BorderLayout.NORTH);
        root.add(cardsWrap, BorderLayout.CENTER);
        root.setMaximumSize(new Dimension(Integer.MAX_VALUE, 360));
        return root;
    }

    private JComponent card(String title, String desc) {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Ui.GRID), Ui.pad(12, 14, 12, 14)));
        p.setPreferredSize(new Dimension(420, 104));
        JLabel t = Ui.bold(I18n.t(title));
        JComponent d = Ui.note(I18n.t(desc));
        p.add(t, BorderLayout.NORTH);
        p.add(d, BorderLayout.CENTER);
        return p;
    }

    private JComponent roadmap() {
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(Ui.pad(16, 16, 16, 16));
        root.setOpaque(false);

        JPanel head = new JPanel();
        head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
        head.setOpaque(false);
        JLabel h = Ui.heading(I18n.t("Roadmap"));
        h.setAlignmentX(Component.LEFT_ALIGNMENT);
        JComponent intro = Ui.note(I18n.t("OSERT Suite is developed in the open. The features below are present "
                + "in the interface but not yet implemented, each with a reference code. "
                + "To implement one, open a pull request on the main project: "
                + "accepted work is merged with full credit. To discuss a feature or "
                + "request that it be prioritised, open an issue on the project."));
        intro.setAlignmentX(Component.LEFT_ALIGNMENT);
        intro.setMaximumSize(new Dimension(900, intro.getPreferredSize().height));
        JButton gh = Ui.primaryButton(I18n.t("Open project on GitHub"), I18n.t("Open the OSERT Suite project page"));
        gh.addActionListener(e -> Unbuilt.openProject(root));
        JPanel ghRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        ghRow.setOpaque(false);
        ghRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        ghRow.add(gh);
        head.add(h);
        head.add(Box.createVerticalStrut(4));
        head.add(intro);
        head.add(Box.createVerticalStrut(8));
        head.add(ghRow);
        root.add(head, BorderLayout.NORTH);

        DefaultTableModel model = new DefaultTableModel(new Object[]{"Area", "Feature", "Reference"}, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        for (Unbuilt u : Unbuilt.all()) {
            String area = u.location().contains(" > ") ? u.group() : "Suite";
            model.addRow(new Object[]{area, u.feature(), u.code()});
        }
        if (Unbuilt.all().isEmpty()) model.addRow(new Object[]{"", "All roadmap features are implemented. Open an issue to propose new ones.", ""});
        JTable table = new JTable(model);
        Ui.styleTable(table);
        Ui.distributeWidths(table, 140, 300, 220);
        root.add(Ui.scroll(table), BorderLayout.CENTER);
        return root;
    }
}
