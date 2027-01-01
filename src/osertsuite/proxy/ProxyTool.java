package osertsuite.proxy;


import osertsuite.i18n.I18n;
import osertsuite.core.*;
import osertsuite.ui.*;
import osertsuite.ui.settings.SettingsPage;

import javax.swing.*;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.nio.file.Path;
import java.util.List;

/** The proxy tool: intercept, HTTP history, and options. */
public class ProxyTool implements ToolModule {

    private ProxyServer server;
    private SuiteContext ctx;

    private InterceptPanel interceptPanel;
    private HistoryPanel historyPanel;
    private osertsuite.websocket.WebSocketsPanel wsPanel;

    public ProxyTool() {}

    public ProxyServer server() { return server; }

    @Override public String name() { return "proxy"; }
    @Override public boolean alwaysTabbed() { return true; }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        try {
            Path home = Path.of(System.getProperty("user.home"), ".osertsuite");
            this.server = new ProxyServer(ctx, home.resolve("ca"));
        } catch (Exception e) {
            ctx.alert("proxy", "failed to initialise proxy: " + e.getMessage());
            return;
        }
        server.unpackGzip = ctx.settings().getBool("http.unpackGzip", true);
        // Out-of-scope logging is a project setting, so the banner, the settings
        // pane and a restored project all drive the one flag on the server.
        // The flag is a preference as well, so it can arrive from an earlier
        // session; with no scope defined it has nothing to apply to, and would
        // otherwise read as "record nothing", so it is cleared.
        if (ctx.scope().isEmpty() && !ProjectOptions.logOutOfScope(ctx.settings())) {
            ctx.settings().setBool(ProjectOptions.LOG_OUT_OF_SCOPE, true);
        }
        server.logOutOfScope = ProjectOptions.logOutOfScope(ctx.settings());
        ctx.settings().addListener(key -> {
            if (ProjectOptions.LOG_OUT_OF_SCOPE.equals(key)) server.logOutOfScope = ProjectOptions.logOutOfScope(ctx.settings());
        });
        lastIncludeCount = ctx.scope().include().size();
        ctx.addScopeListener(this::scopeEdited);
        server.startAll();
        // A browser with a profile of its own, for an extension that asks for one.
        ctx.setBrowserOpener((profile, startUrl, window) ->
                EmbeddedBrowser.openSession(server, profile, startUrl, ctx.settings().getBool(BrowserFlags.RELAX_KEY, true), window));
        // Publish routing info for the browser crawler.
        try {
            for (ProxyListener l : server.listeners()) if (l.running) { ctx.setProxyPort(l.port); break; }
            ctx.setCaSpki(server.ca().spkiFingerprint());
            ctx.setBrowserBinary(osertsuite.proxy.EmbeddedBrowser.findBinary());
        } catch (Exception e) { Debug.log("could not publish proxy routing info: " + e); }
    }

    @Override public void shutdown() { server.stopAll(); }

    private volatile int lastIncludeCount;

    /**
     * When an item is added to the scope while out-of-scope traffic is still
     * being recorded, offer to stop recording it. The
     * answer can be remembered ("always take the same action in future"), and
     * is then applied without asking; the choice lives under Settings >
     * Project. A scope arriving from an opened project never asks.
     */
    private void scopeEdited() {
        int now = ctx.scope().include().size();
        boolean grew = now > lastIncludeCount;
        lastIncludeCount = now;
        // The last include rule gone: there is no scope to restrict logging to.
        if (now == 0 && !ProjectOptions.logOutOfScope(ctx.settings())) {
            ctx.settings().setBool(ProjectOptions.LOG_OUT_OF_SCOPE, true);
        }
        if (!grew || ctx.restoring() || server == null || !server.logOutOfScope) return;
        String choice = ProjectOptions.outOfScopeChoice(ctx.settings());
        if ("keep".equals(choice)) return;
        if ("stop".equals(choice)) { ctx.settings().setBool(ProjectOptions.LOG_OUT_OF_SCOPE, false); return; }
        SwingUtilities.invokeLater(this::askOutOfScope);
    }

    private void askOutOfScope() {
        // With no window there is no one to ask: the traffic stays recorded, as when the answer is "no".
        if (java.awt.GraphicsEnvironment.isHeadless() || !server.logOutOfScope) return;
        JTextArea text = Ui.note(
                I18n.t("You have added an item to the target scope. Should the Proxy stop sending out-of-scope items to the history and the other tools?\n\nChoosing \"yes\" keeps out-of-scope items from building up in the project."));
        Ui.sizeNote(text, 440);
        JCheckBox always = Ui.check(I18n.t("Always take the same action in future"), false);
        JPanel body = new JPanel(new BorderLayout(0, 10));
        body.add(text, BorderLayout.CENTER);
        body.add(always, BorderLayout.SOUTH);
        int r = JOptionPane.showOptionDialog(ctx.frame(), body, I18n.t("Proxy history logging"),
                JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                new Object[]{"Yes", "No"}, "Yes");
        if (r == JOptionPane.CLOSED_OPTION) return;
        boolean stop = r == JOptionPane.YES_OPTION;
        if (always.isSelected()) ctx.settings().set(ProjectOptions.OUT_OF_SCOPE_CHOICE, stop ? "stop" : "keep");
        if (stop) {
            ctx.settings().setBool(ProjectOptions.LOG_OUT_OF_SCOPE, false);
            ctx.alert("proxy", "no longer recording out-of-scope traffic");
        }
    }

    /** The history filter and its custom columns travel with the project. */
    @Override public java.io.Serializable saveState() {
        if (historyPanel == null) return null;
        historyPanel.filter.pinScript(ctx.settings());
        CustomColumnState state = TableLayoutMenu.save(historyPanel.table, ctx.settings());
        CustomColumnState wsState = wsPanel == null ? null : TableLayoutMenu.save(wsPanel.table(), ctx.settings());
        return new ProxyState(historyPanel.filter.copy(), state, wsState);
    }

    @Override public void restoreState(java.io.Serializable state) {
        if (historyPanel == null || !(state instanceof ProxyState ps)) return;
        HistoryFilter f = ps.filter;
        CustomColumnState columns = ps.columns;
        f.scope = ctx.scope();
        if (!historyPanel.filter.copyFromProject(f, ctx.settings()))
            ctx.alert("proxy", "This project's history filter is a script, which was not run because the project was not saved here. To run it, open the filter settings and click Apply.");
        CustomColumnState saved = columns, wsSaved = ps.wsColumns;
        SwingUtilities.invokeLater(() -> {
            historyPanel.applyFilter();
            restoreColumns(saved, wsSaved);
        });
    }

    /** Put the saved columns back, running only scripts this installation pinned. The columns of the project open before do not carry over. */
    private void restoreColumns(CustomColumnState saved, CustomColumnState wsSaved) {
        int held = TableLayoutMenu.restore(historyPanel.table, historyPanel.rows(), saved, ctx.settings());
        if (wsPanel != null) held += TableLayoutMenu.restore(wsPanel.table(), wsPanel.rows(), wsSaved, ctx.settings());
        String note = TableLayoutMenu.heldNote(held);
        if (note != null) ctx.alert("proxy", note);
    }

    /** The saved filter and custom columns, as one state object. */
    static final class ProxyState implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        final HistoryFilter filter;
        final CustomColumnState columns;
        /** The WebSockets history's custom columns. */
        final CustomColumnState wsColumns;
        ProxyState(HistoryFilter filter, CustomColumnState columns, CustomColumnState wsColumns) {
            this.filter = filter; this.columns = columns; this.wsColumns = wsColumns;
        }
    }

    @Override public Tab[] tabs() {
        if (server == null) {
            try {
                Path home = Path.of(System.getProperty("user.home"), ".osertsuite");
                server = new ProxyServer(ctx, home.resolve("ca"));
            } catch (Exception e) {
                // init() already reported this once and left the proxy for a
                // retry; if it still fails, degrade to an explanatory tab
                // rather than killing the whole suite at startup.
                ctx.alert("proxy", "failed to initialise proxy: " + e.getMessage());
                final String why = "The proxy could not start: " + e.getMessage()
                        + ". Resolve the problem and restart OSERT Suite.";
                // Its settings page says so too, in place of an empty page.
                SettingsDialog.register("Proxy", () -> {
                    JPanel p = new JPanel(new BorderLayout());
                    p.setOpaque(false);
                    p.add(Ui.note(why), BorderLayout.NORTH);
                    return p;
                });
                return new Tab[] { new Tab("proxy", Ui.note(why)) };
            }
        }
        interceptPanel = new InterceptPanel(ctx, server);
        historyPanel = new HistoryPanel(ctx, server);
        // The proxy and browser settings live in the suite Settings dialog, so
        // each setting has one home; the tab here opens the dialog at Proxy.
        OptionsPanel options = new OptionsPanel(ctx, server);
        SettingsDialog.register("Proxy", () -> options);
        SettingsDialog.register("Browser", () -> new BrowserSettingsPanel(ctx));
        return new Tab[]{
            new Tab(I18n.t("Intercept"), interceptPanel),
            new Tab(I18n.t("HTTP history"), historyPanel),
            new Tab(I18n.t("WebSockets history"), wsPanel = new osertsuite.websocket.WebSocketsPanel(ctx)),
            new Tab(I18n.t("Match and replace"), new MatchReplacePanel(server)),
            new Tab(I18n.t("Proxy settings"), SettingsDialog.launcher(ctx, "Proxy", "Proxy settings",
                    "Listeners, interception, response modification and the upstream proxy "
                    + "are configured under Settings > Proxy. The testing browser is configured under "
                    + "Settings > Browser."))
        };
    }

    // ---------------- intercept tab ----------------

    /**
     * The Intercept tab: a toolbar with the
     * intercept toggle, Forward, Drop and Action on the left and Open browser on
     * the right; below it either a centred idle card (intercept state, what it
     * does, the listener status and an Open browser button) or, while a message
     * is held, the message editor.
     */
    /**
     * Shown over the Intercept tab while no proxy listener is running, which is
     * usually because another program already has the port: a pale band that
     * says so, with a button that starts the listeners again.
     */
    static final class NoListenersBanner extends JPanel {
        private final JLabel text = Ui.label(I18n.t("No proxy listeners are currently running"));
        private final JButton enable = Ui.button(I18n.t("Enable"), I18n.t("Start the proxy listeners"));
        private static final Color BAND = Theme.dark ? new Color(0x2F, 0x3A, 0x45) : new Color(0xEB, 0xF1, 0xF6);

        NoListenersBanner(SuiteContext ctx, ProxyServer server) {
            super(null);
            setBackground(Theme.BG);
            enable.setBorder(BorderFactory.createEmptyBorder());
            enable.addActionListener(e -> {
                for (ProxyListener l : new java.util.ArrayList<>(server.listeners())) server.start(l);
                // Still nothing listening: the port is taken, so show where it is chosen.
                if (!server.anyRunning()) osertsuite.ui.SettingsDialog.open(SwingUtilities.getWindowAncestor(this), ctx, "Tools > Proxy");
            });
            add(text);
            add(enable);
            Runnable show = () -> { setVisible(!server.anyRunning()); revalidate(); };
            server.onListenersChanged(show);
            show.run();
        }

        @Override public Dimension getPreferredSize() { return new Dimension(10, 31); }

        @Override public void doLayout() {
            int c = getWidth() / 2;
            Dimension t = text.getPreferredSize();
            text.setBounds(c - 173, 4 + (26 - t.height) / 2, t.width, t.height);
            enable.setBounds(c + 86, 6, 86, 24);
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.setColor(BAND);
            g2.fillRect(10, 5, getWidth() - 21, 26);
            // Our own information mark: a ring with a lower-case i, 19px.
            int x = getWidth() / 2 - 213, y = 8;
            g2.setColor(Theme.TEXT);
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(new java.awt.geom.Ellipse2D.Double(x + 0.75, y + 0.75, 17.5, 17.5));
            g2.draw(new java.awt.geom.Line2D.Double(x + 9.5, y + 8.7, x + 9.5, y + 13.4));
            g2.fill(new java.awt.geom.Ellipse2D.Double(x + 8.5, y + 4.8, 2, 2));
            g2.dispose();
        }
    }

    static class InterceptPanel extends JPanel implements InterceptQueue.Presenter, WsInterceptor {
        /** The idle card's illustration: our own signal head with its lower lamp lit, 109 by 77. */
        private static Icon trafficLights() {
            int w = 109, h = 77;
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // Soft grey strokes around the head.
            g.setColor(new Color(0xE2, 0xE2, 0xE2));
            g.setStroke(new BasicStroke(3.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawLine(2, 6, 24, 22); g.drawLine(84, 6, 107, 22); g.drawLine(2, 62, 24, 50); g.drawLine(84, 62, 107, 50);
            // Pole.
            g.setColor(new Color(0xCF, 0xCF, 0xCF));
            g.fillRoundRect(52, 56, 5, 20, 4, 4);
            // Body: a control-blue slab with a lighter face, tilted a little.
            g.rotate(Math.toRadians(-8), 54, 34);
            g.setColor(Theme.CONTROL);
            g.fillRoundRect(37, 2, 34, 60, 12, 12);
            g.setColor(Theme.ACCENT_LIGHT);
            g.fillRoundRect(42, 6, 25, 52, 9, 9);
            g.setColor(new Color(0x9F, 0xB4, 0xCC)); g.fillOval(47, 12, 15, 15);
            g.setColor(new Color(0x3F, 0xB0, 0x4E)); g.fillOval(47, 36, 15, 15);
            g.dispose();
            return new ImageIcon(img);
        }

        /** The mark on the intercept button: a small switch, its knob left when off and right when on. */
        private static Icon switchIcon(boolean on) {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(16, 12, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.setColor(Theme.TEXT);
            g.setStroke(new BasicStroke(1.3f));
            g.draw(new java.awt.geom.RoundRectangle2D.Double(1, 1.5, 14, 9, 9, 9));
            g.draw(new java.awt.geom.Ellipse2D.Double(on ? 8.6 : 3.4, 3.9, 4.2, 4.2));
            g.dispose();
            return new ImageIcon(img);
        }

        private static Icon globeIcon() {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Theme.ICON);
            g.setStroke(new BasicStroke(1.3f));
            g.drawOval(1, 1, 13, 13); g.drawOval(5, 1, 5, 13); g.drawLine(1, 8, 14, 8);
            g.dispose();
            return new ImageIcon(img);
        }

        /** A button and its dropdown chevron drawn as one control. */
        /**
         * The Forward / Drop pair: one rounded shape carrying a label and a
         * chevron.
         *
         * <p>There are two styles: Forward as a flat grey slab, and
         * Drop as white with a hairline and a divider before its chevron. The
         * style is fixed per button rather than following enablement. The
         * whole shape is
         * painted here rather than assembled from bordered panels, so there is
         * no second box around the chevron.
         */
        /** The same shape in another colour: what the icon draws, filled with {@code colour}, at the screen's own scale. */
        static Icon tinted(Icon icon, Color colour) {
            return new Icon() {
                @Override public int getIconWidth() { return icon.getIconWidth(); }
                @Override public int getIconHeight() { return icon.getIconHeight(); }
                @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    double scale = Math.max(1, g2.getTransform().getScaleX());
                    int w = (int) Math.ceil(getIconWidth() * scale), h = (int) Math.ceil(getIconHeight() * scale);
                    if (w <= 0 || h <= 0) { g2.dispose(); return; }
                    java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    Graphics2D ig = img.createGraphics();
                    ig.scale(scale, scale);
                    icon.paintIcon(c, ig, 0, 0);
                    ig.setTransform(new java.awt.geom.AffineTransform());
                    ig.setComposite(AlphaComposite.SrcIn);
                    ig.setColor(colour);
                    ig.fillRect(0, 0, w, h);
                    ig.dispose();
                    g2.translate(x, y);
                    g2.scale(1 / scale, 1 / scale);
                    g2.drawImage(img, 0, 0, null);
                    g2.dispose();
                }
            };
        }

        private static JComponent splitButton(JButton main, JButton menu, int width, boolean filled) {
            JPanel p = new JPanel(new BorderLayout(0, 0)) {
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    int w = getWidth(), h = getHeight(), arc = Theme.RADIUS;
                    // The filled one is the main action: grey while there is nothing to act on, the accent while there is.
                    g2.setColor(filled ? (main.isEnabled() ? Theme.ACCENT : Theme.BORDER) : Theme.CARD);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
                    if (!filled) {
                        g2.setColor(Theme.BORDER);
                        g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
                        int x = w - menu.getPreferredSize().width;
                        g2.drawLine(x, 3, x, h - 4);
                    }
                    g2.dispose();
                }
            };
            p.setOpaque(false);
            for (JButton b : new JButton[]{main, menu}) {
                b.setContentAreaFilled(false);
                b.setBorderPainted(false);
                b.setOpaque(false);
                b.setFocusPainted(false);
            }
            p.add(main, BorderLayout.CENTER);
            p.add(menu, BorderLayout.EAST);
            if (filled) {
                // Its words, arrow and chevron are drawn on the accent in the accent's own text colour while it can be pressed.
                Color normal = main.getForeground();
                Icon icon = main.getIcon(), menuIcon = menu.getIcon();
                java.beans.PropertyChangeListener follow = e -> {
                    boolean on = main.isEnabled();
                    main.setForeground(on ? Theme.ON_ACCENT : normal);
                    if (icon != null) main.setIcon(on ? tinted(icon, Theme.ON_ACCENT) : icon);
                    if (menuIcon != null) menu.setIcon(on ? tinted(menuIcon, Theme.ON_ACCENT) : menuIcon);
                    p.repaint();
                };
                main.addPropertyChangeListener("enabled", follow);
            }
            p.setPreferredSize(new Dimension(width, BUTTON_HEIGHT));
            p.setMaximumSize(p.getPreferredSize());
            return p;
        }

        /** Toolbar button height. */
        private static final int BUTTON_HEIGHT = Ui.tall(22);
        /** The three left-hand buttons: 158 wide at the smallest font, 181 at the usual 13px. */
        private static final int BUTTON_WIDTH = 158 + Math.round(11.5f * Ui.fontGrowth());
        private final ProxyServer server;
        private final MessageEditor editor;
        /** The editor for a held WebSocket message: Pretty, Raw and Hex of the payload, with the Inspector. */
        private final MessageEditor wsEditor;
        private final JToggleButton toggle;
        private final JButton forward, drop, action;
        private final JLabel status = Ui.label(" ");
        /** Beside the status line while a held HTTP request is on show: where the request is sent. */
        private JButton pencil;
        private final SuiteContext context;
        private final CardLayout cards = new CardLayout();
        private final JPanel body = new JPanel(cards);
        private InterceptQueue.Pending current;
        /** Every message held, oldest first, as the queue table lists them. */
        private final java.util.List<InterceptQueue.Pending> rows = new java.util.ArrayList<>();
        /** Edits made to a held message that is not the one on show, kept until it is forwarded or dropped. */
        private final java.util.Map<InterceptQueue.Pending, byte[]> drafts = new java.util.IdentityHashMap<>();
        private final QueueModel queueModel = new QueueModel();
        private final JTable queue = new JTable(queueModel);
        private final CardLayout editorCards = new CardLayout();
        private final JPanel editors = new JPanel(editorCards);
        private boolean refilling;

        /** The queue of held messages: Time, Type, Direction, Method, URL, Status code, Length. */
        private final class QueueModel extends javax.swing.table.AbstractTableModel {
            private final String[] cols = {"Time", "Type", "Direction", "Method", "URL", "Status code", "Length"};
            private final java.text.SimpleDateFormat time = new java.text.SimpleDateFormat("HH:mm:ss d MMM yyyy");
            @Override public int getRowCount() { return rows.size(); }
            @Override public int getColumnCount() { return cols.length; }
            @Override public String getColumnName(int c) { return cols[c]; }
            @Override public Object getValueAt(int r, int c) {
                InterceptQueue.Pending p = rows.get(r);
                boolean ws = p.frame != null;
                return switch (c) {
                    case 0 -> time.format(new java.util.Date(p.heldAt));
                    case 1 -> ws ? "WS" : "HTTP";
                    case 2 -> ws ? (p.isRequest ? "To server" : "To client") : (p.isRequest ? "Request" : "Response");
                    case 3 -> ws ? "" : p.isRequest ? p.message.method() : p.relatedRequest == null ? "" : p.relatedRequest.method();
                    case 4 -> ws ? (p.webSocketUrl == null ? "" : p.webSocketUrl) : url(p);
                    case 5 -> ws || p.isRequest ? "" : String.valueOf(p.message.statusCode());
                    // Length is the response's, as Status code is: a held request has neither yet.
                    default -> !ws && p.isRequest ? "" : String.valueOf(drafts.containsKey(p) ? drafts.get(p).length : p.message.raw().length);
                };
            }
            private String url(InterceptQueue.Pending p) {
                if (p.service == null) return "";
                HttpMessage req = p.isRequest ? p.message : p.relatedRequest;
                String path = req == null ? "" : req.path() + (req.query().isEmpty() ? "" : "?" + req.query());
                String base = p.service.url();
                if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
                return base + (path.startsWith("/") ? path : "/" + path);
            }
        }

        /** The Direction column: an arrow toward the server or the client, then the words. */
        private static final class DirectionCell extends javax.swing.table.DefaultTableCellRenderer {
            private final Icon out = osertsuite.ui.Glyphs.arrow(13, Theme.TEXT, 0), in = osertsuite.ui.Glyphs.arrow(13, Theme.TEXT, 3);
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int row, int col) {
                super.getTableCellRendererComponent(t, v, sel, focus, row, col);
                setIcon("To server".equals(v) || "Request".equals(v) ? out : in);
                setIconTextGap(6);
                return this;
            }
        }

        InterceptPanel(SuiteContext ctx, ProxyServer server) {
            this.context = ctx;
            super(new BorderLayout());
            this.server = server;
            this.editor = new MessageEditor(ctx, MessageEditor.REQUEST | MessageEditor.RESPONSE, true);
            this.wsEditor = new MessageEditor(ctx, MessageEditor.REQUEST | MessageEditor.RESPONSE, true);
            wsEditor.setTitleVisible(false);
            wsEditor.setHeaderless();
            wsEditor.setCharset(java.nio.charset.StandardCharsets.UTF_8);
            wsEditor.setSendToRepeater(() -> {
                InterceptQueue.Pending p = current;
                if (p == null || p.frame == null) return;
                WebSocketConnection conn = null;
                for (WebSocketConnection c : WebSocketConnection.seen()) if (c.id == p.frame.connectionId) { conn = c; break; }
                ctx.sendFrame("repeater", p.frame, conn);
            });

            Runnable launchBrowser = () -> BrowserSetup.open(this, ctx, server);

            // Toolbar.
            toggle = new JToggleButton(I18n.t("Intercept off"), false);
            toggle.setFont(Ui.BOLD);
            toggle.setIcon(switchIcon(false));
            toggle.setSelectedIcon(switchIcon(true));
            final boolean usual = Ui.fontGrowth() > 0;
            toggle.setIconTextGap(usual ? 10 : 8);
            // At the usual 13px the switch and its words stand 5px left of centre.
            if (usual) toggle.setBorder(Ui.pad(3, 16, 3, 26));
            toggle.setToolTipText(I18n.t("Toggle message interception"));
            toggle.setPreferredSize(new Dimension(BUTTON_WIDTH, BUTTON_HEIGHT));
            forward = Ui.button(I18n.t("Forward"), I18n.t("Forward the displayed message"));
            forward.setFont(Ui.BOLD);
            forward.setIcon(osertsuite.ui.Glyphs.arrow(14, Theme.ICON, 0));
            forward.setIconTextGap(usual ? 12 : 8);
            drop = Ui.button(I18n.t("Drop"), I18n.t("Drop the displayed message"));
            drop.setFont(Ui.BOLD);
            action = Ui.button(I18n.t("Action"), I18n.t("Perform additional actions"));
            forward.setEnabled(false); drop.setEnabled(false); action.setEnabled(false);
            status.setForeground(Theme.MUTED);
            JButton forwardMenu = osertsuite.ui.Glyphs.button(usual ? osertsuite.ui.Glyphs.fold(Theme.MUTED, false, 1.1f) : osertsuite.ui.Glyphs.chevron(14, Theme.MUTED, 1, 1.2f), I18n.t("Forward options"), null);
            forwardMenu.addActionListener(ev -> {
                JPopupMenu m = new JPopupMenu();
                JMenuItem all = new JMenuItem(I18n.t("Forward all"));
                all.setFont(Ui.PLAIN);
                all.addActionListener(x -> server.interceptQueue().releaseAll());
                m.add(all);
                m.show(forwardMenu, 0, forwardMenu.getHeight());
            });
            JButton dropMenu = osertsuite.ui.Glyphs.button(usual ? osertsuite.ui.Glyphs.fold(Theme.MUTED, false, 1.1f) : osertsuite.ui.Glyphs.chevron(14, Theme.MUTED, 1, 1.2f), I18n.t("Drop options"), null);
            dropMenu.addActionListener(ev -> {
                JPopupMenu m = new JPopupMenu();
                JMenuItem all = new JMenuItem(I18n.t("Drop all"));
                all.setFont(Ui.PLAIN);
                all.addActionListener(x -> server.interceptQueue().resolveAll(InterceptQueue.Action.DROP));
                m.add(all);
                m.show(dropMenu, 0, dropMenu.getHeight());
            });

            forwardMenu.setPreferredSize(new Dimension(usual ? 30 : 28, BUTTON_HEIGHT));
            dropMenu.setPreferredSize(new Dimension(usual ? 30 : 28, BUTTON_HEIGHT));
            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            left.setOpaque(false);
            left.add(toggle);
            left.add(Box.createHorizontalStrut(10));
            left.add(splitButton(forward, forwardMenu, BUTTON_WIDTH + (usual ? 1 : 0), true));
            left.add(Box.createHorizontalStrut(usual ? 9 : 10));
            left.add(splitButton(drop, dropMenu, BUTTON_WIDTH, false));
            JButton openBrowser = Ui.button(I18n.t("Open browser"),
                    I18n.t("Launch a browser routed through the proxy, with the CA already trusted"));
            openBrowser.setFont(Ui.BOLD);
            openBrowser.setIcon(globeIcon());
            openBrowser.setIconTextGap(8);
            openBrowser.setBorder(Ui.pad(3, 11, 3, 21));   // the globe sits nearer the edge than a plain label would
            // At least what its icon, text and padding need: a fixed width cut the label to "Open bro..." in a wider font.
            openBrowser.setPreferredSize(new Dimension(Math.max(Ui.column(134, openBrowser.getFont(), "Open browser"), openBrowser.getPreferredSize().width), BUTTON_HEIGHT));
            openBrowser.addActionListener(ev -> launchBrowser.run());
            JButton help = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.help(20, Theme.TEXT), I18n.t("About interception"), () -> JOptionPane.showMessageDialog(this,
                    I18n.t("When interception is on, each request and response from the browser is held here until it is forwarded or dropped.\n"
                  + "The rules under Settings > Tools > Proxy determine which messages are held."), I18n.t("Intercept"), JOptionPane.INFORMATION_MESSAGE));
            help.setPreferredSize(new Dimension(20, BUTTON_HEIGHT));
            JButton more = osertsuite.ui.Glyphs.menuButton(I18n.t("More"), () -> {
                JPopupMenu m = current == null ? new JPopupMenu() : editor.buildMenu();
                if (m.getComponentCount() > 0) m.addSeparator();
                JMenuItem settings = new JMenuItem(I18n.t("Proxy settings"));
                settings.setFont(Ui.PLAIN);
                settings.addActionListener(ev -> SettingsDialog.open(SwingUtilities.getWindowAncestor(this), ctx, "Proxy"));
                m.add(settings);
                return m;
            });
            more.setPreferredSize(new Dimension(18, BUTTON_HEIGHT));
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            right.setOpaque(false);
            pencil = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.headerPencil(Theme.TEXT), I18n.t("Configure target details"), this::editTarget);
            pencil.setBorder(null);
            pencil.setVisible(false);
            right.add(status);
            right.add(Box.createHorizontalStrut(9));
            right.add(pencil);
            right.add(Box.createHorizontalStrut(20));
            right.add(openBrowser);
            right.add(Box.createHorizontalStrut(19));
            right.add(help);
            right.add(Box.createHorizontalStrut(10));
            right.add(more);
            JPanel bar = new JPanel(new BorderLayout());
            bar.setOpaque(false);
            bar.setBorder(Ui.pad(20, 20, 14, 20));
            bar.add(left, BorderLayout.WEST);
            bar.add(right, BorderLayout.EAST);

            // Idle cards, one for each state of the switch.
            for (boolean on : new boolean[] { false, true }) {
                JButton idleBrowser = Ui.primaryButton(I18n.t("Open browser"),
                        I18n.t("Launch a browser routed through the proxy, with the CA already trusted"));
                idleBrowser.addActionListener(ev -> launchBrowser.run());
                body.add(osertsuite.ui.EmptyState.of(trafficLights(), 34, on ? I18n.t("Intercept is on") : I18n.t("Intercept is off"),
                        on ? I18n.t("Waiting for a message. Requests and responses going through the proxy stop here for you to read, edit, forward or drop.")
                           : I18n.t("With Intercept on, messages passing between OSERT Suite's browser and your target servers stop here, where you can study and change them before forwarding them."),
                        520, Theme.BG, osertsuite.ui.EmptyState.learnMore(), idleBrowser), on ? "idleOn" : "idleOff");
            }

            body.setOpaque(false);
            editors.setOpaque(false);
            editors.add(editor, "message");
            editors.add(wsEditor, "webSocketMessage");
            Ui.styleTable(queue);
            queue.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            queue.getColumnModel().getColumn(2).setCellRenderer(new DirectionCell());
            // In fixed proportions; the columns fill the width.
            queue.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
            int[] widths = {158, 89, 214, 144, 1610, 215, 146};
            for (int i = 0; i < widths.length; i++) queue.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            queue.getSelectionModel().addListSelectionListener(e -> {
                if (e.getValueIsAdjusting() || refilling) return;
                int r = queue.getSelectedRow();
                if (r >= 0 && r < rows.size()) show(rows.get(r));
            });
            JScrollPane queueScroll = Ui.scrollPlain(queue);
            queueScroll.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER));
            JSplitPane held = new JSplitPane(JSplitPane.VERTICAL_SPLIT, queueScroll, editors);
            held.setDividerSize(1);
            Ui.balance(held, 0.5);
            body.add(held, "held");

            add(Ui.vbox(new NoListenersBanner(ctx, server), new OutOfScopeBanner(ctx), bar), BorderLayout.NORTH);
            add(body, BorderLayout.CENTER);

            // "Default Proxy interception state": on from the start when the setting says so.
            if (interceptAtStartup(ctx.settings())) SwingUtilities.invokeLater(() -> { if (!toggle.isSelected()) toggle.doClick(); });
            forward.addActionListener(e -> resolve(InterceptQueue.Action.FORWARD));
            drop.addActionListener(e -> resolve(InterceptQueue.Action.DROP));
            // The two Intercept hotkeys work from anywhere in the window, not only with the focus in this tab.
            addHierarchyListener(e -> {
                JRootPane root = getRootPane();
                if (root == null) return;
                osertsuite.ui.Hotkeys.act(root, "Forward intercepted message", () -> { if (forward.isEnabled()) forward.doClick(); });
                osertsuite.ui.Hotkeys.act(root, "Toggle interception on/off", toggle::doClick);
            });
            // The MCP server's switch works through the same button, so the two cannot disagree.
            ctx.setInterceptState(toggle::isSelected);
            ctx.setInterceptSwitch(on -> {
                Runnable set = () -> { if (toggle.isSelected() != on) toggle.doClick(); };
                try {
                    if (SwingUtilities.isEventDispatchThread()) set.run(); else SwingUtilities.invokeAndWait(set);
                } catch (Exception e) {
                    // Not switched: the answer below is the state it really has.
                }
                return toggle.isSelected();
            });
            toggle.addActionListener(e -> {
                boolean on = toggle.isSelected();
                toggle.setText(on ? I18n.t("Intercept on") : I18n.t("Intercept off"));
                server.interceptingEnabled = on;
                // One switch holds WebSocket messages as well, by the rules under Proxy settings.
                WebSocketConnection.intercepting = on;
                ctx.settings().setBool(INTERCEPT_LAST, on);
                if (!on) server.interceptQueue().releaseAll();
                if (!on || current == null) showIdle();
            });
            action.addActionListener(e -> {
                if (current == null) return;
                heldMenu(current).show(action, 0, action.getHeight());
            });
            // A row of the queue offers what can be done with that held message.
            queue.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mousePressed(java.awt.event.MouseEvent e) { popup(e); }
                @Override public void mouseReleased(java.awt.event.MouseEvent e) { popup(e); }
                private void popup(java.awt.event.MouseEvent e) {
                    if (!e.isPopupTrigger()) return;
                    int r = queue.rowAtPoint(e.getPoint());
                    if (r < 0 || r >= rows.size()) return;
                    queue.setRowSelectionInterval(r, r);
                    show(rows.get(r));
                    heldMenu(rows.get(r)).show(queue, e.getX(), e.getY());
                }
            });

            server.interceptQueue().setPresenter(this);
            WebSocketConnection.setInterceptor(this);
            server.setObserver(new ProxyServer.Observer() {
                public void exchangeLogged(LogEntry entry) {}
                public void statusChanged(String text) {}
            });
            // Keep the port on screen: refresh the idle card whenever a listener
            // starts or stops, unless an intercepted message is being shown.
            server.onListenersChanged(() -> { if (current == null) showIdle(); });
            showIdle();
        }

        private void showIdle() {
            SwingUtilities.invokeLater(() -> {
                if (!rows.isEmpty()) return;   // messages are still held: the queue stays on show
                current = null;
                cardsShowHeld = false;
                boolean on = toggle.isSelected();
                status.setText(" ");
                pencil.setVisible(false);
                editor.setMessage(null, new HttpMessage(new byte[0]));
                forward.setEnabled(false); drop.setEnabled(false); action.setEnabled(false);
                cards.show(body, on ? "idleOn" : "idleOff");
            });
        }

        /** Called on any thread with the messages now held: refill the queue and keep the chosen one on show. */
        @Override public void heldChanged(java.util.List<InterceptQueue.Pending> snapshot) {
            SwingUtilities.invokeLater(() -> {
                // The queue is the truth, not the list this was told with. Two messages
                // arriving together tell twice, and the older of the two runnables can run
                // last: applying its list left the tab showing one held message while two
                // were held, and nothing told it again. So read the queue now.
                java.util.List<InterceptQueue.Pending> held = server.interceptQueue().held();
                stash();
                InterceptQueue.Pending keep = current;
                refilling = true;
                rows.clear();
                rows.addAll(held);
                java.util.Set<InterceptQueue.Pending> still = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                still.addAll(held);
                drafts.keySet().retainAll(still);
                queueModel.fireTableDataChanged();
                markWaiting(!rows.isEmpty());
                if (rows.isEmpty()) { refilling = false; showIdle(); return; }
                int i = keep == null ? -1 : indexOf(keep);
                if (i < 0) { i = 0; current = null; }
                queue.setRowSelectionInterval(i, i);
                refilling = false;
                show(rows.get(i));
            });
        }

        /**
         * While a message is held the Intercept tab and the Proxy's own tab carry a dot, whichever tab is on screen, so a
         * browser waiting on the proxy is never a mystery; the dots go when nothing is held.
         */
        private void markWaiting(boolean held) {
            context.setToolWaiting("proxy", held);
            JTabbedPane inner = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, this);
            if (inner == null) return;
            int i = inner.indexOfComponent(this);
            if (i < 0) {
                for (int k = 0; k < inner.getTabCount(); k++) if (SwingUtilities.isDescendingFrom(this, inner.getComponentAt(k))) i = k;
            }
            if (i < 0) return;
            String title = I18n.t("Intercept") + (held ? " \u2022" : "");
            if (!title.equals(inner.getTitleAt(i))) inner.setTitleAt(i, title);
        }

        private int indexOf(InterceptQueue.Pending p) {
            for (int i = 0; i < rows.size(); i++) if (rows.get(i) == p) return i;
            return -1;
        }

        /** Keep the edits made to the message on show, so choosing another row does not lose them. */
        private void stash() {
            if (current != null) drafts.put(current, (current.frame != null ? wsEditor : editor).bytes());
        }

        /** Put a held message in the editor, with any edits already made to it. */
        private void show(InterceptQueue.Pending p) {
            if (p == current && cardsShowHeld) return;
            stash();
            current = p;
            cardsShowHeld = true;
            byte[] draft = drafts.get(p);
            HttpMessage m = draft == null ? p.message : new HttpMessage(draft);
            if (p.frame != null) {
                status.setText("WebSockets message " + (p.isRequest ? "to " : "from ") + shortUrl(p.webSocketUrl));
                pencil.setVisible(false);
                wsEditor.setMessage(p.service, m);
                editorCards.show(editors, "webSocketMessage");
            } else {
                status.setText(statusFor(p));
                pencil.setVisible(p.isRequest);
                editor.setMessage(p.service, m, p.relatedRequest);
                editorCards.show(editors, "message");
            }
            forward.setEnabled(true); drop.setEnabled(true); action.setEnabled(true);
            cards.show(body, "held");
        }

        private boolean cardsShowHeld;

        /** Apply a change to a held request; one already released has gone on its way, and the person is told so. */
        private void change(SuiteContext ctx, InterceptQueue.Pending req, Runnable what) {
            try {
                what.run();
                if (req == current) status.setText(statusFor(req));
            } catch (IllegalStateException released) {
                ctx.alert("proxy", "the request was already forwarded or dropped, so the change was not applied");
            }
        }

        /** The status line of a held HTTP message: where a request is sent, or where a response came from. */
        static String statusFor(InterceptQueue.Pending p) {
            if (!p.isRequest) return "Response from " + p.service.url();
            return "Request to " + (p.target() != null ? p.target() : p.service).url();
        }

        /** The pencil: send the held request to another server. A target that cannot be used is said in the window, which opens again. */
        private void editTarget() {
            InterceptQueue.Pending req = current;
            if (req == null || !req.isRequest || req.frame != null) return;
            osertsuite.core.HttpService now = req.target() != null ? req.target() : req.service;
            String host = now.host().indexOf(':') >= 0 ? "[" + now.host() + "]" : now.host();
            String port = Integer.toString(now.port());
            boolean https = now.secure();
            String problem = null;
            while (true) {
                osertsuite.ui.TargetDetails.Choice c = osertsuite.ui.TargetDetails.ask(this, host, port, https, null, problem);
                if (c == null) return;
                host = c.host(); port = c.port(); https = c.https();
                try {
                    osertsuite.core.HttpService chosen = TargetEdit.parse(host, port, https);
                    // The server it was asked for is the same as no change.
                    change(context, req, () -> req.retarget(chosen.equals(req.service) ? null : chosen));
                    return;
                } catch (IllegalArgumentException bad) {
                    problem = bad.getMessage();
                }
            }
        }

        /**
         * What can be done with a held message: forward or drop it, stop holding requests like it, hold the response to it, and then
         * what its editor offers.
         */
        JPopupMenu heldMenu(InterceptQueue.Pending p) {
            JPopupMenu m = new JPopupMenu();
            JMenuItem title = new JMenuItem(menuTitle(p));
            title.setFont(Ui.BOLD);
            title.setEnabled(false);
            title.setDisabledIcon(null);
            m.add(title);
            JMenuItem fwd = new JMenuItem(I18n.t("Forward"));
            fwd.setFont(Ui.PLAIN);
            fwd.addActionListener(x -> resolve(InterceptQueue.Action.FORWARD));
            m.add(fwd);
            JMenuItem drp = new JMenuItem(I18n.t("Drop"));
            drp.setFont(Ui.PLAIN);
            drp.addActionListener(x -> resolve(InterceptQueue.Action.DROP));
            m.add(drp);
            if (p.isRequest && p.frame == null) {
                JMenu dont = new JMenu(I18n.t("Don't intercept requests"));
                dont.setFont(Ui.PLAIN);
                for (InterceptExclusion.Kind k : InterceptExclusion.Kind.values()) {
                    if (!InterceptExclusion.applies(k, p.message)) continue;
                    JMenuItem mi = new JMenuItem(InterceptExclusion.label(k, p.service, p.message));
                    mi.setFont(Ui.PLAIN);
                    mi.addActionListener(x -> {
                        if (InterceptExclusion.add(server.requestRules, k, p.service, p.message)) {
                            context.alert("proxy", "added an interception rule: " + InterceptExclusion.label(k, p.service, p.message));
                        }
                        resolve(InterceptQueue.Action.FORWARD);
                    });
                    dont.add(mi);
                }
                m.add(dont);
                JMenu doIntercept = new JMenu(I18n.t("Do intercept"));
                doIntercept.setFont(Ui.PLAIN);
                JMenuItem response = new JMenuItem(I18n.t("Response to this request"));
                response.setFont(Ui.PLAIN);
                response.addActionListener(x -> change(context, p, () -> p.holdResponse(true)));
                // A WebSocket upgrade is answered with its 101, which is never held; its messages are, one by one.
                response.setEnabled(!p.holdsResponse() && !ProxyServer.isWebSocketUpgrade(p.message));
                doIntercept.add(response);
                m.add(doIntercept);
            }
            JMenuItem notes = null;
            JMenu highlight = null;
            if (p.isRequest && p.frame == null) {
                // Notes and a highlight for the request, kept with it until it is logged and then on its history row.
                notes = new JMenuItem(I18n.t("Add notes"), Glyphs.note(17, Theme.TEXT));
                notes.setFont(Ui.PLAIN);
                notes.addActionListener(x -> {
                    String v = JOptionPane.showInputDialog(this, I18n.t("Notes:"), p.notes());
                    if (v != null) p.setNotes(v);
                });
                highlight = new JMenu(I18n.t("Highlight"));
                highlight.setFont(Ui.PLAIN);
                for (String[] c : Theme.HIGHLIGHTS) {
                    JMenuItem mi = new JMenuItem(p.service == null ? " " : osertsuite.ui.Untrusted.text(p.service.host()));
                    mi.setFont(Ui.PLAIN);
                    if (!c[0].isEmpty()) { mi.setOpaque(true); mi.setBackground(Color.decode(c[0])); }
                    else mi.setBorder(BorderFactory.createDashedBorder(Theme.BORDER));
                    mi.addActionListener(x -> p.setHighlight(c[1].equals("none") ? "" : c[1]));
                    highlight.add(mi);
                }
            }
            if (p.isRequest && p.frame == null && p.service != null) {
                // The held request's scope, as the history's row menu offers it.
                m.addSeparator();
                String path = p.message.path();
                boolean in = context.scope().isInScope(p.service, path);
                JMenuItem scope = new JMenuItem(in ? I18n.t("Remove from scope") : I18n.t("Add to scope"));
                scope.setFont(Ui.PLAIN);
                scope.addActionListener(x -> {
                    if (in) context.scope().removeUrl(p.service, path, false); else context.scope().includeUrl(p.service, path, false);
                    context.scopeChanged();
                });
                m.add(scope);
            }
            // Then what can be done with the message itself. Editing its text (cut, paste, convert, and the like) is offered
            // where the text is, by a right click in the editor, not on the row.
            JPopupMenu more = (p.frame != null ? wsEditor : editor).buildMenu();
            m.addSeparator();
            boolean rule = true;
            for (Component c : more.getComponents()) {
                if (c instanceof JMenuItem mi && TEXT_EDITING.contains(mi.getText())) continue;
                boolean separator = c instanceof JSeparator;
                if (separator && rule) continue;           // never two rules in a row, nor one at the top
                m.add(separator ? new JPopupMenu.Separator() : c);
                rule = separator;
            }
            if (rule && m.getComponentCount() > 0 && m.getComponent(m.getComponentCount() - 1) instanceof JSeparator) m.remove(m.getComponentCount() - 1);
            if (notes != null) {
                // After Engagement tools, as the history's row menu has them; at the end when there is no such row.
                int at = m.getComponentCount();
                for (int k = 0; k < m.getComponentCount(); k++)
                    if (m.getComponent(k) instanceof JMenuItem mi && "Engagement tools".equals(mi.getText())) at = k + 1;
                m.insert(notes, at);
                m.insert(highlight, at + 1);
            }
            return m;
        }

        /** The editor's items for its text, left out of a held row's menu. */
        static final java.util.Set<String> TEXT_EDITING = java.util.Set.of("Insert Collaborator payload", "Change request method", "Cut",
                "Paste host / URL as request", "Copy", "Copy prettified", "Save selected text to file", "Paste", "Paste text from file",
                "URL-encode as you type", "Paste from history", "Convert selection", "Change body encoding");

        /** The address a held message is about, as its menu names it. */
        private static String menuTitle(InterceptQueue.Pending p) {
            if (p.frame != null) return shortUrl(p.webSocketUrl);
            HttpMessage req = p.isRequest ? p.message : p.relatedRequest;
            String target = req == null ? "" : req.requestTarget();
            return target.startsWith("/") ? p.service.url() + target : target.isEmpty() ? p.service.url() : target;
        }

        /** The address without its query, as the status line shows it. */
        private static String shortUrl(String url) {
            if (url == null) return "";
            int q = url.indexOf('?');
            return q < 0 ? url : url.substring(0, q);
        }

        /** Called on a WebSocket relay thread: hold the message in the same queue as HTTP until it is forwarded or dropped. */
        @Override public WsInterceptor.Decision intercept(osertsuite.core.WebSocketMessage frame) {
            if (!server.interceptingEnabled) return WsInterceptor.Decision.forward();
            WebSocketConnection conn = null;
            for (WebSocketConnection c : WebSocketConnection.live()) if (c.id == frame.connectionId) { conn = c; break; }
            HttpService svc = conn == null ? null : conn.service;
            String url = conn == null ? frame.url() : conn.fullUrl();
            InterceptQueue.Pending p = new InterceptQueue.Pending(svc, frame, url);
            InterceptQueue.Action a = server.interceptQueue().submit(p);
            if (a == InterceptQueue.Action.DROP) return WsInterceptor.Decision.drop();
            return p.wasEdited() ? WsInterceptor.Decision.edit(p.editedBytes()) : WsInterceptor.Decision.forward();
        }

        private void resolve(InterceptQueue.Action a) {
            InterceptQueue.Pending p = current;
            if (p == null) return;
            byte[] edited = a == InterceptQueue.Action.FORWARD ? (p.frame != null ? wsEditor.bytes() : editor.bytes()) : null;
            // Release this message; completed() refills the queue, which shows the next one or the idle card.
            drafts.remove(p);
            current = null;
            cardsShowHeld = false;
            p.resolve(a, edited);
            server.interceptQueue().completed(p);
        }
    }

    // ---------------- history tab ----------------

    static class HistoryPanel extends JPanel {
        private final SuiteContext ctx;
        private final HistoryModel model;
        private final JTable table;
        private final MessageEditor reqView, respView;
    private osertsuite.ui.MessagePair pair;
        final HistoryFilter filter = HistoryFilter.proxyDefaults();
        private final JButton filterButton = Ui.filterButton();

        /** How a custom column gets the message behind one history row. */
        ColumnRows rows() {
            return new ColumnRows() {
                @Override public Object key(int row) { return model.at(row); }
                @Override public osertsuite.script.api.HttpRequestResponse message(int row) {
                    LogEntry e = model.at(row);
                    if (e == null || e.request() == null) return null;
                    return new osertsuite.script.api.HttpRequestResponse(
                            osertsuite.script.api.HttpRequest.of(e.service(), e.request()),
                            e.response() == null ? null : osertsuite.script.api.HttpResponse.of(e.response()));
                }
            };
        }

        HistoryPanel(SuiteContext ctx, ProxyServer server) {
            super(new BorderLayout());
            this.ctx = ctx;
            this.model = new HistoryModel("proxy");
            this.filter.scope = ctx.scope();
            this.table = new JTable(model);
            this.reqView = new MessageEditor(ctx, MessageEditor.REQUEST, false);
            this.respView = new MessageEditor(ctx, MessageEditor.RESPONSE, false);

            Ui.styleTable(table);
            // In order: cookies before the time, the listener port before the timer.
            table.moveColumn(15, 14);
            table.moveColumn(17, 16);
            // #, host, method, URL, params, edited, status, length, MIME, ext, title, notes, TLS, IP, cookies, time, port, timer
            Ui.exactWidths(table, 40, 172, 54, 206, 54, 54, 82, 56, 68, 68, 137, 103, 40, 109, 109, 82, 82, 82);
            if (Ui.fontGrowth() > 0) {
                // As measured at the usual 13px on a 1920px screen; other widths keep these proportions.
                int[] at13 = { 49, 204, 66, 246, 66, 68, 98, 66, 82, 82, 164, 122, 49, 131, 131, 98, 98, 100 };
                for (int i = 0; i < at13.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(at13[i]);
            }
            Ui.centerCells(table);
            TableRowSorter<HistoryModel> sorter = new osertsuite.ui.NumberSorter<>(model);
            table.setRowSorter(sorter);
            // Newest first, so the latest request is on the top row without scrolling; a click on
            // the # header reverses it.
            sorter.setSortKeys(java.util.List.of(new RowSorter.SortKey(0, SortOrder.DESCENDING)));

            JPanel top = new JPanel(new BorderLayout());
            top.add(new OutOfScopeBanner(ctx), BorderLayout.NORTH);
            top.add(buildFilterBar(), BorderLayout.CENTER);
            add(top, BorderLayout.NORTH);

            osertsuite.ui.MessagePair detail = new osertsuite.ui.MessagePair(reqView, respView);
        this.pair = detail;
            JScrollPane tableScroll = Ui.scrollPlain(table);
            tableScroll.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER));
            JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tableScroll, detail);
            split.setDividerSize(1);
            Ui.balance(split, Ui.fontGrowth() > 0 ? 0.3146 : 0.3125);
            add(split, BorderLayout.CENTER);

            osertsuite.ui.RowSelection.watch(table, model::at, this::showSelected);
            new HistoryContextMenu(ctx, table, model).install();

            server.setObserver(new ProxyServer.Observer() {
                public void exchangeLogged(LogEntry entry) {
                    SwingUtilities.invokeLater(() -> model.add(entry));
                }
                public void statusChanged(String text) {}
            });
            // A restored project replaces the history wholesale: reload the
            // table once from the store rather than leaving it empty.
            ctx.store().addListener(new MessageStore.Listener() {
                @Override public void entryAdded(LogEntry e) {}
                @Override public void entryUpdated(LogEntry e) {}
                @Override public void reloaded(java.util.List<LogEntry> all) {
                    SwingUtilities.invokeLater(() -> model.reload(all));
                }
                @Override public void joined(java.util.List<LogEntry> more) { SwingUtilities.invokeLater(() -> model.addAll(more)); }
            });

            // A scope change can be told from any thread: a project restored on a thread
            // of its own tells it from there. Refiltering changes the table's rows, which
            // only the event thread may do, or a table being drawn asks for rows that are gone.
            ctx.addScopeListener(() -> {
                Runnable refilter = () -> { filter.scope = ctx.scope(); applyFilter(); };
                if (SwingUtilities.isEventDispatchThread()) refilter.run(); else SwingUtilities.invokeLater(refilter);
            });
            applyFilter();
        }

        private JPanel buildFilterBar() {
            // A clickable filter bar that opens the full filter popup, with the
            // fast URL search beside it, both at one uniform height.
            filterButton.setText(I18n.t("Filter settings: {0}", filter.displaySummary()));
            filterButton.addActionListener(e -> openFilter());
            JTextField urlSearch = Ui.searchField(22);
            urlSearch.setToolTipText(I18n.t("Quick search of the URL only"));
            urlSearch.getDocument().addDocumentListener(new SimpleDoc(() -> {
                filter.urlSearch = urlSearch.getText(); applyFilter();
            }));
            JCheckBox filterOn = Ui.switchBox(I18n.t("Filter on"), true);
            filterOn.setToolTipText(I18n.t("Apply the filter settings to the history"));
            final HistoryFilter saved = filter;
            filterOn.addActionListener(e -> {
                if (filterOn.isSelected()) { model.setFilter(saved::test); }
                else model.setFilter(null);
                filterButton.setText(I18n.t("Filter settings: {0}", filterOn.isSelected() ? filter.displaySummary() : I18n.t("Showing all items")));
            });
            JButton help = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.help(), I18n.t("About the history"), () -> JOptionPane.showMessageDialog(this,
                    I18n.t("All requests that have passed through the proxy, newest first.\nClick the filter bar to configure which items are shown."),
                    I18n.t("HTTP history"), JOptionPane.INFORMATION_MESSAGE));
            JButton kebab = osertsuite.ui.Glyphs.menuButton(I18n.t("Table layout and custom columns"),
                    () -> osertsuite.ui.TableLayoutMenu.build(table, rows()));
            if (Ui.fontGrowth() > 0) {
                // At the usual 13px the bar is as tall as its search field and no taller.
                int h = urlSearch.getPreferredSize().height;
                for (JComponent c : new JComponent[]{ filterOn, help, kebab }) {
                    c.setPreferredSize(new Dimension(c.getPreferredSize().width, Math.min(h, c.getPreferredSize().height)));
                }
            }
            return Ui.filterBar(filterButton, urlSearch, filterOn, help, kebab);
        }

        private void openFilter() {
            Window owner = SwingUtilities.getWindowAncestor(this);
            FilterDialog.forProxyHistory(owner, filter, this::applyFilter).setVisible(true);
        }

        void applyFilter() {
            model.setFilter(filter::test);
            filterButton.setText(I18n.t("Filter settings: {0}", filter.displaySummary()));
        }

        private void showSelected() {
            int row = table.getSelectedRow();
            pair.show(row < 0 ? null : model.at(table.convertRowIndexToModel(row)));
        }
    }

    // ---------------- options tab ----------------

    static class OptionsPanel extends JPanel {

        /** A tick box kept in the settings under {@code key} and applied to the proxy now and on every change. */
        private static JCheckBox option(osertsuite.core.Settings s, String key, boolean def, String text, java.util.function.Consumer<Boolean> apply) {
            JCheckBox box = SettingsPage.check(s, "proxy.opt." + key, def, text);
            apply.accept(box.isSelected());
            box.addItemListener(e -> apply.accept(box.isSelected()));
            return box;
        }

        /** 5px more under a block that ends in tick boxes below a table. */
        private static JComponent tail() {
            JPanel p = new JPanel(null);
            p.setOpaque(false);
            p.setPreferredSize(new Dimension(1, 0));
            return p;
        }

        OptionsPanel(SuiteContext ctx, ProxyServer server) {
            super(new BorderLayout());
            osertsuite.core.Settings s = ctx.settings();
            SettingsPage page = new SettingsPage();
            page.setMinWidth(969);

            page.block(I18n.t("Proxy listeners"), SettingsPage.Kind.PROJECT,
                    I18n.t("A listener is an address and port where the Proxy accepts requests from your browser. Set your browser to use one of them as its proxy server."),
                    null, new ListenersPanel(ctx, server));

            // The two chains, each with its own switch. The chain itself is evaluated by ProxyRule.
            JCheckBox interceptReq = option(s, "interceptRequests", true, I18n.t("Intercept requests based on the following rules:"), v -> server.interceptRequests = v);
            page.block(I18n.t("Request interception rules"), SettingsPage.Kind.PROJECT,
                    I18n.t("Which requests are held in the Intercept tab, so that you can read and edit them before they are sent on."),
                    null,
                    new InterceptRulesPanel(server, false, interceptReq),
                    Sections.gap(5),
                    option(s, "fixNewlines", false, I18n.t("Automatically fix missing or superfluous new lines at end of request"), v -> server.fixRequestNewlines = v),
                    option(s, "clRequests", true, I18n.t("Automatically update Content-Length header when the request is edited"), v -> server.updateContentLengthRequests = v),
                    tail());

            JCheckBox interceptResp = option(s, "interceptResponses", false, I18n.t("Intercept responses based on the following rules:"), v -> server.interceptResponses = v);
            page.block(I18n.t("Response interception rules"), SettingsPage.Kind.PROJECT,
                    I18n.t("Which responses are held in the Intercept tab, so that you can read and edit them before they reach the browser."),
                    null,
                    new InterceptRulesPanel(server, true, interceptResp),
                    Sections.gap(5),
                    option(s, "clResponses", true, I18n.t("Automatically update Content-Length header when the response is edited"), v -> server.updateContentLengthResponses = v),
                    tail());

            WebSocketConnection.inScope = host -> {
                for (boolean secure : new boolean[]{ true, false })
                    if (ctx.scope().isInScope(new osertsuite.core.HttpService(host, secure ? 443 : 80, secure), "/")) return true;
                return false;
            };
            page.block(I18n.t("WebSocket interception rules"), SettingsPage.Kind.PROJECT,
                    I18n.t("Which WebSocket messages are held in the Intercept tab, so that you can read and edit them before they are passed on."),
                    null,
                    option(s, "wsClientToServer", true, I18n.t("Intercept client-to-server messages"), v -> WebSocketConnection.interceptClientToServer = v),
                    option(s, "wsServerToClient", true, I18n.t("Intercept server-to-client messages"), v -> WebSocketConnection.interceptServerToClient = v),
                    option(s, "wsInScopeOnly", false, "Only intercept in-scope messages", v -> WebSocketConnection.interceptInScopeOnly = v));

            JCheckBox highlight = option(s, "highlightUnhidden", false, "Prominently highlight unhidden fields", v -> server.highlightUnhidden = v);
            JCheckBox unhide = option(s, "unhide", false, "Unhide hidden form fields", v -> { server.unhideHiddenFields = v; highlight.setEnabled(v); });
            highlight.setEnabled(unhide.isSelected());
            JCheckBox stripSec = option(s, "stripSecurityHeaders", false, "Strip response security headers (CSP, X-Frame-Options) for a proof of concept",
                    v -> server.stripSecurityHeaders = v);
            stripSec.addActionListener(e -> ctx.alert("proxy", stripSec.isSelected()
                    ? "stripping response security headers for the browser; the scanner still audits the server's original response"
                    : "no longer stripping response security headers"));
            page.block(I18n.t("Response modification rules"), SettingsPage.Kind.PROJECT,
                    I18n.t("Changes the Proxy makes to responses by itself, before they reach the browser."),
                    null,
                    unhide,
                    OptionsPage.indent(highlight, 19),
                    option(s, "enableDisabled", false, "Enable disabled form fields", v -> server.enableDisabledFields = v),
                    option(s, "removeLimits", false, "Remove input field length limits", v -> server.removeLengthLimits = v),
                    option(s, "removeJsValidation", false, "Remove JavaScript form validation", v -> server.removeJsValidation = v),
                    option(s, "removeAllJs", false, "Remove all JavaScript", v -> server.removeAllJavaScript = v),
                    option(s, "removeObjects", false, "Remove <object> tags", v -> server.removeObjectTags = v),
                    option(s, "httpsToHttp", false, "Convert HTTPS links to HTTP", v -> server.httpsLinksToHttp = v),
                    option(s, "removeSecure", false, "Remove secure flag from cookies", v -> server.removeSecureFlag = v),
                    stripSec,
                    Sections.text(I18n.t("Stripping security headers allows an injected payload to execute in the browser, so that you can build and demonstrate a working "
                            + "proof of concept. Only the response delivered to the browser is affected; the scanner always audits the server's original response.")));

            page.block(I18n.t("HTTP match and replace rules"), SettingsPage.Kind.PROJECT,
                    I18n.t("Rules that find parts of the requests and responses going through the Proxy and replace them."),
                    null, MatchReplacePanel.block(server, false));

            page.block(I18n.t("WebSocket match and replace rules"), SettingsPage.Kind.PROJECT,
                    I18n.t("Rules that find parts of the WebSocket messages going through the Proxy and replace them."),
                    null, MatchReplacePanel.block(server, true));

            page.block(I18n.t("TLS pass through"), SettingsPage.Kind.PROJECT,
                    I18n.t("For the web servers listed here, the Proxy hands the TLS connection on untouched. It cannot read that traffic, so none of it appears in the Intercept tab or the history."),
                    null, new TlsPassThroughPanel(ctx));

            // What happens to out-of-scope history when something is added to the target scope.
            JRadioButton[] onScope = SettingsPage.radios(s, ProjectOptions.OUT_OF_SCOPE_CHOICE, "ask", new String[]{ "stop", "ask", "keep" },
                    I18n.t("Stop logging out-of-scope items"), I18n.t("Ask the user what to do"), I18n.t("Do nothing"));
            page.block(I18n.t("Proxy history logging"), SettingsPage.Kind.PROJECT,
                    I18n.t("When you add a target to the scope, OSERT Suite can stop sending out-of-scope items to the history and the other tools from then on. Choose whether it does."),
                    () -> { s.set(ProjectOptions.OUT_OF_SCOPE_CHOICE, "ask"); onScope[1].setSelected(true); },
                    onScope[0], onScope[1], onScope[2]);

            JRadioButton[] startup = SettingsPage.radios(s, INTERCEPT_STARTUP, "never", new String[]{ "always", "never", "restore" },
                    I18n.t("Always enable"), I18n.t("Always disable"), I18n.t("Restore setting from when OSERT Suite was last closed"));
            page.block(I18n.t("Default Proxy interception state"), SettingsPage.Kind.USER,
                    I18n.t("Whether interception is on when OSERT Suite starts."),
                    () -> { s.set(INTERCEPT_STARTUP, "never"); startup[1].setSelected(true); },
                    Sections.caption(I18n.t("Enable interception at startup:")),
                    startup[0], startup[1], startup[2]);

            // "Don't send items ... if out of scope" is the one switch the scope prompt also sets.
            JCheckBox notOutOfScope = Ui.check(I18n.t("Don't send items to Proxy history or live tasks, if out of scope"), !ProjectOptions.logOutOfScope(s));
            notOutOfScope.addActionListener(e -> s.setBool(ProjectOptions.LOG_OUT_OF_SCOPE, !notOutOfScope.isSelected()));
            s.addListener(key -> {
                if (ProjectOptions.LOG_OUT_OF_SCOPE.equals(key))
                    SwingUtilities.invokeLater(() -> notOutOfScope.setSelected(!ProjectOptions.logOutOfScope(s)));
            });
            JCheckBox unpack = SettingsPage.check(s, "http.unpackGzip", true, I18n.t("Unpack gzip / deflate in responses"));
            page.block(I18n.t("Miscellaneous"), SettingsPage.Kind.PROJECT,
                    I18n.t("Further details of how the Proxy behaves."),
                    null,
                    option(s, "http10", false, "Use HTTP/1.0 in requests to server", v -> server.http10 = v),
                    option(s, "http10Responses", false, I18n.t("Use HTTP/1.0 in responses to client"), v -> server.http10Responses = v),
                    option(s, "closeResponses", false, I18n.t("Set response header \"Connection: close\""), v -> server.closeResponses = v),
                    option(s, "closeRequests", false, I18n.t("Set \"Connection: close\" on incoming requests"), v -> server.closeRequests = v),
                    option(s, "stripProxyHeaders", true, "Strip Proxy-* headers in incoming requests", v -> server.stripProxyHeaders = v),
                    option(s, "removeEncodings", true, "Remove unsupported encodings from Accept-Encoding headers in incoming requests", v -> server.removeUnsupportedEncodings = v),
                    option(s, "stripWsExtensions", true, "Strip Sec-WebSocket-Extensions headers in incoming requests", v -> server.stripWsExtensions = v),
                    option(s, "unpackRequests", false, I18n.t("Unpack gzip / deflate in requests"), v -> server.unpackRequests = v),
                    unpack,
                    option(s, "disableWebInterface", false, "Disable web interface at http://osertsuite", v -> server.disableWebInterface = v),
                    option(s, "suppressErrors", false, "Suppress OSERT Suite error messages in browser", v -> server.suppressErrors = v),
                    option(s, "dontLog", false, "Don't send items to Proxy history or live tasks", v -> server.dontLog = v),
                    notOutOfScope);

            add(page, BorderLayout.CENTER);
        }
    }

    /** Settings > Tools > Proxy > Default Proxy interception state. */
    static final String INTERCEPT_STARTUP = "proxy.intercept.startup", INTERCEPT_LAST = "proxy.intercept.last";

    /** Whether interception starts switched on, by that setting. */
    static boolean interceptAtStartup(osertsuite.core.Settings s) {
        return switch (s.get(INTERCEPT_STARTUP, "never")) {
            case "always" -> true;
            case "restore" -> s.getBool(INTERCEPT_LAST, false);
            default -> false;
        };
    }

    @Override public JMenu[] menus() { return null; }

    // small helper
    static class SimpleDoc implements javax.swing.event.DocumentListener {
        private final Runnable r;
        SimpleDoc(Runnable r) { this.r = r; }
        public void insertUpdate(javax.swing.event.DocumentEvent e)  { r.run(); }
        public void removeUpdate(javax.swing.event.DocumentEvent e)  { r.run(); }
        public void changedUpdate(javax.swing.event.DocumentEvent e) { r.run(); }
    }
}
