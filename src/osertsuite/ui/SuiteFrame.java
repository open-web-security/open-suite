package osertsuite.ui;

import osertsuite.core.*;
import osertsuite.i18n.I18n;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * The suite shell. It knows nothing about any individual tool: it asks each
 * registered module for a name, its tabs and its menus, and renders those.
 */
public class SuiteFrame extends JFrame implements ToolHost {

    private final SuiteContext ctx;
    /** Width reserved at the right of the tab row for the tool icons. */
    private static final int TAB_ROW_RESERVE = 124;

    /**
     * The main tab strip. The right end of its tab row is kept clear for the
     * top-right tool icons (browser, console, search, settings).
     * The reserve is an empty right border, which is what the
     * scrolling tab layout sizes its tab viewport and scroll buttons from; the
     * content area is widened back by the same amount so pages still fill the
     * window. Re-applied on updateUI so it survives a theme switch.
     */
    private final JTabbedPane tabs = new JTabbedPane() {
        @Override public void doLayout() {
            super.doLayout();
            osertsuite.ui.theme.FlatTabbedPaneUI.placeScrollArrows(this);   // Swing puts them under the tool icons
        }
        @Override public void paint(Graphics g) {
            super.paint(g);
            TabReorder.paintFeedback(this, g);   // the drop line while a tab is dragged
        }
        @Override public void updateUI() {
            setUI(new osertsuite.ui.theme.FlatTabbedPaneUI() {
                @Override protected void installDefaults() {
                    super.installDefaults();
                    // The top-level row is white; the selected tab takes the page
                    // colour. Set here because a layout-policy change reinstalls
                    // the defaults and would otherwise put the page colour back.
                    tabPane.setBackground(Theme.CONTENT);
                    contentBorderInsets = new Insets(contentBorderInsets.top, contentBorderInsets.left,
                            contentBorderInsets.bottom, -TAB_ROW_RESERVE);
                }
            });
            setBorder(BorderFactory.createEmptyBorder(0, 0, 0, TAB_ROW_RESERVE));
        }
    };
    /** How the user has arranged the tool tabs, and what puts it on the strip. Set once the window is built. */
    private TabLayoutController tabLayout;
    /** The tools in the order they were registered: the default layout. */
    private final List<String> toolNames = new ArrayList<>();
    private final JMenuBar menuBar = new JMenuBar();
    private final List<ToolModule> modules = new ArrayList<>();
    /** Set once {@link #buildUi()} has run, after which tools come and go through {@link #toolAdded} and {@link #toolRemoved}. */
    private boolean built;
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel memoryLabel = new JLabel();
    private final MemoryMeter memoryMeter = new MemoryMeter();
    private final JLabel memoryInfo = new JLabel(ToolIcons.info());
    private final JButton eventLogLabel = new JButton(I18n.t("Event log"));
    private final JButton issuesLabel = new JButton(I18n.t("All issues"));
    private AlertsPanel alertsPanel;
    private IssuesPanel issuesPanel;
    private final JSplitPane centreSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT);
    private final JPanel bottomDock = new JPanel(new BorderLayout());
    private String bottomShowing;
    private osertsuite.session.SessionPanel sessionPanel;   // Settings > Sessions, built on first use
    private ConfigLibraryPanel configLibrary;             // Settings > Configuration library

    /** The project's name for the title bar: its file name without the ending, or the temporary project. */
    static String projectLabel(java.io.File f) {
        if (f == null) return I18n.t("Temporary Project");
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    public SuiteFrame(SuiteContext ctx, String title) {
        super(title + " - " + projectLabel(ctx.projectFile()));
        this.ctx = ctx;
        ctx.setFrame(this);
        // The title names the project in use, as the first screen named it.
        ctx.onProjectFile(() -> javax.swing.SwingUtilities.invokeLater(
                () -> setTitle(title + " - " + projectLabel(ctx.projectFile()))));
        // Suite-level settings panes. Tools register their own in init().
        SettingsDialog.register("Sessions", () -> {
            if (sessionPanel == null) sessionPanel = new osertsuite.session.SessionPanel(ctx);
            sessionPanel.refreshAll();
            return sessionPanel;
        });
        SettingsDialog.register("Configuration library", () -> {
            if (configLibrary == null) configLibrary = new ConfigLibraryPanel();
            configLibrary.reload();
            return configLibrary;
        });
        // The audit traffic and WebSocket frame caps and the connection timeouts follow their settings.
        SuiteWiring.bind(ctx);
        // "Prompt for credentials on platform authentication failure": asked once per host, kept for the session.
        osertsuite.core.PlatformAuth.setPrompter((host, schemes) -> {
            osertsuite.core.PlatformAuth.Login[] typed = new osertsuite.core.PlatformAuth.Login[1];
            Runnable ask = () -> {
                JTextField user = Ui.field("", 20), domain = Ui.field("", 20);
                JPasswordField password = Ui.passwordField("");
                password.setFont(Ui.PLAIN);
                JPanel form = Ui.vbox(Ui.label(I18n.t("{0} requires credentials ({1}).", host, schemes)), Box.createVerticalStrut(8),
                        Ui.form(I18n.t("Username:"), user, I18n.t("Password:"), password, I18n.t("Domain (NTLM only):"), domain));
                form.setBorder(Ui.pad(10, 10, 10, 10));
                if (JOptionPane.showConfirmDialog(this, form, I18n.t("Platform authentication"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION
                        && !user.getText().isBlank())
                    typed[0] = new osertsuite.core.PlatformAuth.Login("", user.getText().strip(), new String(password.getPassword()), domain.getText().strip(), "");
            };
            try {
                if (SwingUtilities.isEventDispatchThread()) ask.run(); else SwingUtilities.invokeAndWait(ask);
            } catch (Exception e) { return null; }
            return typed[0];
        });

        setIconImages(AppIcon.images());
        // The Dock shows no window icon, only the application's.
        if (Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_IMAGE))
            Taskbar.getTaskbar().setIconImage(AppIcon.images().stream().max(java.util.Comparator.comparingInt(java.awt.image.BufferedImage::getWidth)).orElseThrow());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        tabs.setFont(Ui.PLAIN);
        // One compact row: tabs keep their natural width and
        // never wrap onto a second row (which would stretch them to fill the
        // width). On a narrow window the row scrolls instead.
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        setLayout(new BorderLayout());
        centreSplit.setTopComponent(buildCenter());
        bottomDock.setOpaque(false);
        bottomDock.setVisible(false);
        centreSplit.setBottomComponent(bottomDock);
        centreSplit.setDividerSize(0);
        centreSplit.setBorder(null);
        centreSplit.setResizeWeight(1.0);
        add(centreSplit, BorderLayout.CENTER);
        add(buildStatusBar(), BorderLayout.SOUTH);
        // The menu merges into the window's own title bar unless Settings >
        // Display says otherwise; then the desktop draws the title bar and the
        // menu sits in a strip of its own.
        if (ctx.settings().getBool("ui.mergeTitleBar", !osertsuite.core.Os.MAC)) TitleBar.install(this, menuBar);
        else setJMenuBar(menuBar);

        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { confirmExit(); }
        });
        // The macOS application menu: Quit (Cmd+Q) would otherwise end the
        // process at once, without the save and the question a close gets.
        if (Desktop.isDesktopSupported()) {
            Desktop d = Desktop.getDesktop();
            if (d.isSupported(Desktop.Action.APP_QUIT_HANDLER)) d.setQuitHandler((e, r) -> { r.cancelQuit(); confirmExit(); });
            if (d.isSupported(Desktop.Action.APP_ABOUT)) d.setAboutHandler(e -> AboutDialog.show(this));
            if (d.isSupported(Desktop.Action.APP_PREFERENCES)) d.setPreferencesHandler(e -> SettingsDialog.open(this, ctx));
        }

        // A session bound to a project file is written back every 30 seconds
        // when something changed (in the background, atomically), so a crash
        // costs half a minute at most. Writing on every request is not an
        // option: each save rewrites the whole file.
        Timer autosave = new Timer(30_000, e -> StateIO.autosave(ctx, size -> setStatus(
                "Project saved at " + java.time.LocalTime.now().withNano(0) + ", "
                + ProjectSizeDialog.human(size) + " on disk")));
        autosave.setRepeats(true);
        autosave.start();

        Timer t = new Timer(2000, e -> updateMemory());
        t.start();
        updateMemory();
    }

    private JPanel buildStatusBar() {
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(Theme.CHROME);
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER), Ui.pad(0, 13, 0, 14)));
        // 40px in all: a hairline, the strip, and the
        // window's own 1px edge beneath it when the title bar is merged.
        p.setPreferredSize(new Dimension(10, ctx.settings().getBool("ui.mergeTitleBar", !osertsuite.core.Os.MAC) ? Ui.tall(39) : Ui.tall(40)));
        statusLabel.setFont(Ui.PLAIN);
        memoryLabel.setFont(Ui.PLAIN);
        memoryLabel.setForeground(Theme.TEXT);

        linkify(eventLogLabel, () -> toggleBottom("Event log", alertsPanel));
        linkify(issuesLabel, () -> toggleBottom("All issues", issuesPanel));

        JPanel west = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        west.setOpaque(false);
        west.add(eventLogLabel);
        west.add(Box.createHorizontalStrut(26));
        west.add(issuesLabel);
        p.add(centred(west), BorderLayout.WEST);

        // The right-hand side carries the project/save detail and the memory
        // readout together: the project saved note and disk size, the numeric
        // memory in use, then the help glyph and the live meter.
        JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        east.setOpaque(false);
        JLabel info = memoryInfo;
        east.add(statusLabel);
        east.add(Box.createHorizontalStrut(16));
        east.add(info);
        east.add(Box.createHorizontalStrut(9));
        east.add(memoryLabel);
        east.add(Box.createHorizontalStrut(15));
        east.add(memoryMeter);
        p.add(centred(east), BorderLayout.EAST);

        // Live counters for the status bar.
        ctx.addAlertListener(a -> SwingUtilities.invokeLater(() ->
                eventLogLabel.setToolTipText(I18n.t("{0} events", ctx.alerts().size()))));
        ctx.addIssueListener(i -> SwingUtilities.invokeLater(() ->
                issuesLabel.setToolTipText(I18n.t("{0} issues", ctx.issues().size()))));
        return p;
    }

    /** Open, switch or close the bottom panel the status bar links control. */
    private void toggleBottom(String name, JComponent panel) {
        if (name.equals(bottomShowing)) {
            bottomDock.setVisible(false);
            centreSplit.setDividerSize(0);
            bottomShowing = null;
        } else {
            bottomDock.removeAll();
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            head.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, Ui.GRID), Ui.pad(4, 10, 4, 6)));
            head.add(Ui.bold(I18n.t(name)), BorderLayout.WEST);
            head.add(Glyphs.button(Glyphs.cross(14, Theme.ICON), I18n.t("Close"), () -> toggleBottom(name, panel)), BorderLayout.EAST);
            bottomDock.add(head, BorderLayout.NORTH);
            bottomDock.add(panel, BorderLayout.CENTER);
            bottomDock.setVisible(true);
            centreSplit.setDividerSize(1);
            centreSplit.setDividerLocation(Math.max(200, centreSplit.getHeight() - 320));
            bottomShowing = name;
        }
        bottomDock.revalidate();
        centreSplit.revalidate();
        repaint();
    }

    /** Make a button read as a flat clickable link in the status bar. */
    private void linkify(JButton b, Runnable action) {
        b.setFont(Ui.PLAIN);
        b.setBorder(BorderFactory.createEmptyBorder(1, 2, 1, 2));
        b.setContentAreaFilled(false);
        b.setFocusable(false);
        b.setForeground(Theme.TEXT);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> action.run());
    }

    /**
     * The memory readout: everything OSERT Suite is using, out of the machine's
     * memory, with the parts on hover. Where the system cannot say what the
     * programs OSERT Suite started are using, it is the application's own
     * memory out of its limit, and the hover says so.
     */
    private void updateMemory() {
        osertsuite.core.MemoryUse.Reading m = osertsuite.core.MemoryUse.latest();
        String tip;
        if (m.whole() && m.machine() > 0) {
            memoryLabel.setText(I18n.t("Memory: {0} of {1}", memory(m.total()), memory(m.machine())));
            memoryMeter.setFraction((double) m.total() / m.machine());
            tip = "<html>" + I18n.t("Memory in use by OSERT Suite and everything it runs: {0}", memory(m.total()))
                    + "<br>" + I18n.t("OSERT Suite: {0}", memory(m.app()))
                    + "<br>" + I18n.t("Scan engine: {0}", memory(m.engine()))
                    + "<br>" + I18n.t("Browsers and other programs it started: {0}", memory(m.others()))
                    + (m.data() > 0 ? "<br>" + I18n.t("Scan data held in memory: {0}", memory(m.data())) : "")
                    + "<br><br>" + I18n.t("This computer: {0}, {1} available", memory(m.machine()), memory(m.available())) + "</html>";
        } else {
            long max = Runtime.getRuntime().maxMemory();
            memoryLabel.setText(I18n.t("Memory: {0} of {1}", memory(m.total()), memory(max)));
            memoryMeter.setFraction(max <= 0 ? 0 : (double) m.total() / max);
            tip = I18n.t("Memory in use by OSERT Suite itself. The scan engine and browsers it starts are not counted on this system.");
        }
        memoryLabel.setToolTipText(tip);
        memoryMeter.setToolTipText(tip);
        memoryInfo.setToolTipText(tip);
    }

    /** A byte count written as "149.8MB" below a gigabyte, "15.61GB" above. */
    static String memory(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1024) return String.format(java.util.Locale.ROOT, "%.2fGB", mb / 1024.0);
        return String.format(java.util.Locale.ROOT, "%.1fMB", mb);
    }

    /** Hold a row at its own height, centred in the bar. */
    private static JComponent centred(JComponent row) {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        p.add(row);
        return p;
    }

    /** A small rounded usage meter shown beside the memory readout. */
    private static final class MemoryMeter extends JComponent {
        private double fraction;
        MemoryMeter() {
            Dimension d = new Dimension(45, 8);
            setPreferredSize(d); setMinimumSize(d); setMaximumSize(d);
        }
        void setFraction(double f) {
            this.fraction = Math.max(0, Math.min(1, f));
            repaint();
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            g2.setColor(Theme.SURFACE);
            g2.fillRoundRect(0, 0, w, h, h, h);
            int fill = (int) Math.round(fraction * (w - 1));
            if (fill > 0) {
                g2.setColor(Theme.ACCENT);
                g2.fillRoundRect(0, 0, Math.max(h, fill), h - 1, h, h);
            }

            g2.dispose();
        }
    }

    public void setStatus(String s) {
        SwingUtilities.invokeLater(() -> statusLabel.setText(s == null ? " " : s));
    }

    /** Register a tool. Call before {@link #buildUi()}; after it, {@link #toolAdded}. */
    public void register(ToolModule m) {
        modules.add(m);
        ctx.registerTool(m);
    }

    /** Build the tab strip and menu bar from everything registered. */
    public void buildUi() {
        for (ToolModule m : modules) m.init(ctx);

        for (ToolModule m : modules) installTab(m);
        tabLayout = new TabLayoutController(tabs, ctx.settings(), toolNames, this::countedTitle, this::setStatus,
                () -> clearBadge(tabs.getSelectedIndex()));
        // The event log and the issue list slide open at the bottom of the window
        // from the status bar links; neither is a tab.
        alertsPanel = new AlertsPanel(ctx);
        issuesPanel = new IssuesPanel(ctx);

        buildMenus();

        // Unread dots: sent-to tools get a dot until they are shown.
        ctx.addSendListener(tool -> SwingUtilities.invokeLater(() -> badgeTool(tool)));
        tabs.addChangeListener(e -> { if (!tabLayout.arranging()) clearBadge(tabs.getSelectedIndex()); });
        // A count of what has not been looked at yet, as in "Collaborator (3)": it stays, on
        // whichever tab the user is, until each item has been looked at.
        ctx.addCountListener((tool, n) -> SwingUtilities.invokeLater(() -> countTool(tool, n)));
        ctx.addWaitingListener((tool, on) -> SwingUtilities.invokeLater(() -> waitingTool(tool, on)));
        built = true;
    }

    /**
     * A tool that arrives after the window is built: the shell enters it among
     * the modules, so it is saved, restored and shut down with the others,
     * and gives it its tab and menus as a built-in tool does. Rebuilding the
     * menus also lists it under View. Must be called on the event thread.
     */
    @Override public void toolAdded(ToolModule m) {
        requireBuiltOnEventThread("toolAdded");
        modules.add(m);
        ctx.registerTool(m);
        installTab(m);
        String after = m.placeAfter();
        int at = after == null ? -1 : toolNames.indexOf(after);
        if (at >= 0 && toolNames.remove(m.name())) toolNames.add(at + 1, m.name());
        tabLayout.toolAdded(m.name(), after);
        buildMenus();
        menuBar.revalidate();
        menuBar.repaint();
    }

    /** A tool that leaves before the window closes: its tab and menus go, and it is neither saved, restored nor shut down any more. */
    @Override public void toolRemoved(ToolModule m) {
        requireBuiltOnEventThread("toolRemoved");
        int i = indexOfTool(m.name());
        if (i >= 0) tabs.remove(i);
        tabLayout.toolRemoved(m.name());
        toolNames.remove(m.name());
        modules.remove(m);
        ctx.unregisterTool(m);
        buildMenus();
        menuBar.revalidate();
        menuBar.repaint();
    }

    private void requireBuiltOnEventThread(String call) {
        if (!built) throw new IllegalStateException(call + " before buildUi(); use register while the window is still being built");
        if (!SwingUtilities.isEventDispatchThread()) throw new IllegalStateException(call + " must be called on the event thread");
    }

    /** Give one tool its tab: the scanner's go under Settings, one tab alone needs no inner tab bar, and the rest get one. */
    private void installTab(ToolModule m) {
        ToolModule.Tab[] mt = m.tabs();
        if ("scanner".equals(m.name())) {
            // Scan checks live under Settings, not on the tab strip.
            final ToolModule.Tab[] st = mt;
            SettingsDialog.register("Scanner", () -> {
                JTabbedPane inner = new JTabbedPane();
                inner.setFont(Ui.PLAIN);
                for (ToolModule.Tab t : st) inner.addTab(capitalise(t.title()), t.component());
                SettingsDialog.wireLaunchers(inner);
                return inner;
            });
            return;
        }
        JComponent comp;
        if (mt.length == 1 && !m.alwaysTabbed()) {
            comp = mt[0].component();
        } else {
            JTabbedPane inner = innerTabs(mt);
            // A settings sub-tab opens the Settings window rather than
            // showing a page with a button on it.
            SettingsDialog.wireLaunchers(inner);
            comp = inner;
        }
        tabs.addTab(m.name(), comp);
        toolNames.add(m.name());
    }

    JMenuBar menuBar() { return menuBar; }

    private void buildMenus() {
        menuBar.removeAll();

        // The standard entries in their order; what only OSERT Suite has comes after them.
        JMenu suite = new JMenu("OSERT Suite");
        suite.setFont(Ui.PLAIN);
        addItem(suite, I18n.t("Search"), e -> new SearchWindow(ctx).setVisible(true));
        suite.addSeparator();
        addItem(suite, I18n.t("Settings"), e -> SettingsDialog.open(this, ctx));
        addItem(suite, I18n.t("Configuration library"), e -> SettingsDialog.open(this, ctx, "Configuration library"));
        suite.add(SettingsDialog.userSettingsMenu(this, ctx));
        suite.addSeparator();
        addItem(suite, I18n.t("Clickjacking proof of concept"), e -> new osertsuite.clickjack.ClickjackWindow(ctx, null, null).setVisible(true));
        addItem(suite, I18n.t("Collaborator client"), e -> selectTool("collaborator"));
        suite.addSeparator();
        addItem(suite, I18n.t("Restart"), e -> restart());
        addItem(suite, I18n.t("Exit"), e -> confirmExit());
        menuBar.add(suite);

        JMenu project = new JMenu(I18n.t("Project"));
        project.setFont(Ui.PLAIN);
        project.add(SettingsDialog.projectSettingsMenu(this, ctx));
        addItem(project, I18n.t("Rename"), e -> renameProject());
        addItem(project, I18n.t("Save copy"), e -> saveProjectCopy());
        JMenuItem importFile = addItem(project, I18n.t("Import project file"), e -> StateIO.importDialog(ctx, this));
        // Importing adds another project's history and issues to this one's file, so it is for a project on disk: a temporary
        // project has no file of its own to take them in. Told each time the menu opens.
        project.addMenuListener(new javax.swing.event.MenuListener() {
            @Override public void menuSelected(javax.swing.event.MenuEvent e) {
                boolean disk = ctx.projectFile() != null;
                importFile.setEnabled(disk);
                importFile.setText(disk ? I18n.t("Import project file") : I18n.t("Import project file [disk projects only]"));
            }
            @Override public void menuDeselected(javax.swing.event.MenuEvent e) { }
            @Override public void menuCanceled(javax.swing.event.MenuEvent e) { }
        });
        project.addSeparator();
        addItem(project, I18n.t("Project size"), e -> ProjectSizeDialog.show(this, ctx));
        menuBar.add(project);

        for (ToolModule m : modules) {
            JMenu[] ms = m.menus();
            if (ms == null) continue;
            for (JMenu x : ms) { x.setFont(Ui.PLAIN); x.setText(I18n.t(capitalise(x.getText()))); menuBar.add(x); }
        }

        JMenu view = new JMenu(I18n.t("View"));
        view.setFont(Ui.PLAIN);
        addItem(view, I18n.t("Restore default tab layout"), e -> {
            if (bottomShowing != null) toggleBottom(bottomShowing, null);
            tabLayout.reset();
            tabs.setSelectedIndex(0);
        });
        view.addSeparator();
        // The tools by name, alphabetically; a hidden one is listed too, and asking for it shows its tab again.
        java.util.TreeSet<String> byName = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String n : toolNames) byName.add(n);
        for (String n : byName) addItem(view, I18n.t(capitalise(n)), e -> selectTool(n));
        view.addSeparator();
        // Changing scale relaunches the JVM; the session is written to its
        // project file on the way past, exactly as on exit.
        JMenu size = new JMenu(I18n.t("Text size"));
        size.setFont(Ui.PLAIN);
        int shortcut = java.awt.Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        // Hotkeys are dispatched before menu accelerators, so a key a hotkey owns
        // (by default "Go to next/previous tab" on Ctrl+= and Ctrl+-) would never
        // reach these items; the shortcut is shown only while it can work.
        JMenuItem bigger = new JMenuItem(I18n.t("Increase text size"));
        if (Hotkeys.bound(ctx.settings(), "Ctrl+Equals") == null)
            bigger.setAccelerator(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_EQUALS, shortcut));
        bigger.addActionListener(e -> relaunchScaled(currentScale() + 0.25));
        JMenuItem smaller = new JMenuItem(I18n.t("Decrease text size"));
        if (Hotkeys.bound(ctx.settings(), "Ctrl+Minus") == null)
            smaller.setAccelerator(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_MINUS, shortcut));
        smaller.addActionListener(e -> relaunchScaled(currentScale() - 0.25));
        JMenuItem reset = new JMenuItem(I18n.t("Reset text size"));
        reset.setAccelerator(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_0, shortcut));
        reset.addActionListener(e -> relaunchScaled(1.0));
        for (JMenuItem mi : new JMenuItem[]{ bigger, smaller, reset }) { mi.setFont(Ui.PLAIN); size.add(mi); }
        size.addSeparator();
        for (double f : new double[]{1.0, 1.25, 1.5, 2.0}) {
            final double ff = f;
            JMenuItem mi = new JMenuItem((int) (f * 100) + "%");
            mi.setFont(Ui.PLAIN);
            mi.addActionListener(e -> relaunchScaled(ff));
            size.add(mi);
        }
        view.add(size);
        menuBar.add(view);

        JMenu help = new JMenu(I18n.t("Help"));
        help.setFont(Ui.PLAIN);
        addItem(help, I18n.t("OSERT Suite documentation"), e -> AboutDialog.open(Unbuilt.DOCS_URL));
        addItem(help, I18n.t("Getting started"), e -> showProxyHelp());
        addItem(help, I18n.t("Using OSERT Suite"), e -> selectTool("discover"));
        help.addSeparator();
        addItem(help, I18n.t("Support Center"), e -> AboutDialog.open(Unbuilt.PROJECT_URL + "/issues"));
        addItem(help, I18n.t("Release notes"), e -> AboutDialog.open(Unbuilt.PROJECT_URL + "/releases"));
        addItem(help, I18n.t("Report bug"), e -> AboutDialog.open(Unbuilt.PROJECT_URL + "/issues/new"));
        addItem(help, I18n.t("Diagnostics"), e -> HelpActions.showDiagnostics(this));
        addItem(help, I18n.t("Health check for OSERT Suite's browser"), e -> {
            osertsuite.proxy.ProxyServer server = null;
            for (ToolModule m : modules) if (m instanceof osertsuite.proxy.ProxyTool p) { server = p.server(); break; }
            HelpActions.showBrowserHealth(this, server != null && server.anyRunning(), server != null && server.ca() != null);
        });
        help.addSeparator();
        addItem(help, I18n.t("About"), e -> AboutDialog.show(this));
        addItem(help, I18n.t("Check for updates"), e -> UpdateNotice.checkNow(this, ctx));
        addItem(help, I18n.t("Clean OSERT Suite from computer"), e -> HelpActions.cleanFromComputer(this, ctx));
        menuBar.add(help);
    }

    /** Rename the project file this session is bound to, keeping its contents. */
    private void renameProject() {
        java.io.File current = ctx.projectFile();
        if (current == null) {
            JOptionPane.showMessageDialog(this,
                    I18n.t("This session has not been saved as a project. Use OSERT Suite > save state "
                    + "to save it to a file, then rename it."), I18n.t("Rename project"), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String name = JOptionPane.showInputDialog(this, I18n.t("New project name:"), RecentProjects.baseName(current));
        if (name == null || name.isBlank()) return;
        name = name.trim();
        if (!StateIO.isProjectName(name)) name += StateIO.EXT;
        java.io.File target = new java.io.File(current.getParentFile(), name);
        if (target.equals(current)) return;
        if (target.exists()) {
            JOptionPane.showMessageDialog(this, I18n.t("A project called {0} already exists.", target.getName()),
                    I18n.t("Rename project"), JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            if (current.exists()) java.nio.file.Files.move(current.toPath(), target.toPath());
            ctx.setProjectFile(target);
            RecentProjects.record(RecentProjects.baseName(target), target);
            ctx.alert("suite", "Project renamed to " + target.getName());
        } catch (java.io.IOException e) {
            JOptionPane.showMessageDialog(this, I18n.t("Could not rename the project: {0}", e.getMessage()),
                    I18n.t("Rename project"), JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * Write the current state to another file without rebinding the session to
     * it. First a small dialog chooses what the copy keeps: in-scope items only,
     * which tools' history, the scan cards and the audit bodies; it is also the
     * way to shrink a project, since a copy drops what the filters leave out.
     */
    private void saveProjectCopy() {
        StateIO.SaveOptions opts = StateIO.SaveOptions.fromSettings(ctx);
        JCheckBox inScope = Ui.check(I18n.t("Save in-scope items only"), false);
        JCheckBox tasks = Ui.check(I18n.t("Include the scans on the dashboard"), true);
        JCheckBox audit = Ui.check(I18n.t("Keep full audit responses"), opts.keepAuditBodies);
        java.util.LinkedHashMap<String, JCheckBox> tools = new java.util.LinkedHashMap<>();
        for (osertsuite.core.LogEntry e : ctx.store().all()) {
            tools.computeIfAbsent(e.tool(), t -> Ui.check(t, true));
        }
        JPanel toolBox = new JPanel();
        toolBox.setLayout(new BoxLayout(toolBox, BoxLayout.Y_AXIS));
        toolBox.setOpaque(false);
        for (JCheckBox b : tools.values()) { b.setAlignmentX(Component.LEFT_ALIGNMENT); toolBox.add(b); }
        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBorder(Ui.pad(4, 4, 4, 4));
        JLabel lead = Ui.label(I18n.t("Select the contents of the copy."));
        lead.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(lead);
        body.add(Box.createVerticalStrut(10));
        inScope.setAlignmentX(Component.LEFT_ALIGNMENT); body.add(inScope);
        tasks.setAlignmentX(Component.LEFT_ALIGNMENT); body.add(tasks);
        audit.setAlignmentX(Component.LEFT_ALIGNMENT); body.add(audit);
        if (!tools.isEmpty()) {
            body.add(Box.createVerticalStrut(10));
            JLabel th = Ui.label(I18n.t("History from these tools:"));
            th.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(th);
            toolBox.setBorder(Ui.pad(2, 16, 0, 0));
            toolBox.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(toolBox);
        }
        int r = JOptionPane.showOptionDialog(this, body, I18n.t("Save copy"), JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new Object[]{I18n.t("Choose file..."), I18n.t("Cancel")}, I18n.t("Choose file..."));
        if (r != 0) return;
        opts.inScopeOnly = inScope.isSelected();
        opts.includeTasks = tasks.isSelected();
        opts.keepAuditBodies = audit.isSelected();
        if (!tools.isEmpty()) {
            opts.tools = new java.util.HashSet<>();
            for (var en : tools.entrySet()) if (en.getValue().isSelected()) opts.tools.add(en.getKey());
        }

        osertsuite.ui.FileChooser fc = new osertsuite.ui.FileChooser();
        fc.setAsksToReplace(false);   // asked below, once the name has its ending
        fc.setDialogTitle("save copy");
        java.io.File current = ctx.projectFile();
        fc.setSelectedFile(current != null
                ? new java.io.File(current.getParentFile(), RecentProjects.baseName(current) + "-copy" + StateIO.EXT)
                : new java.io.File(StateIO.defaultProjectFileName()));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        java.io.File f = fc.getSelectedFile();
        if (!StateIO.isProjectName(f.getName())) f = new java.io.File(f.getParentFile(), f.getName() + StateIO.EXT);
        if (f.exists() && JOptionPane.showConfirmDialog(this, I18n.t("This file already exists. Overwrite it?"),
                I18n.t("save copy"), JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        try {
            StateIO.save(ctx, f, opts);
            ctx.alert("suite", "Copy saved to " + f.getName() + ", " + ProjectSizeDialog.human(f.length()));
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, I18n.t("Could not save the copy: {0}", e.getMessage()),
                    I18n.t("save copy"), JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * The tab strip with the top-right tool icons on its tab row:
     * a globe (browser), a console, a magnifier (search) and a gear
     * (settings). The tab UI reserves the right end of the row for them, so the
     * tabs wrap before that point and never sit under the icons. The globe
     * opens the browser, the console the command palette, the magnifier the
     * search window and the gear Settings.
     */
    private JComponent buildCenter() {
        final JPanel tools = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        tools.setOpaque(false);
        // The order honours Settings > User interface > Display > Title bar actions; the gear is always last.
        java.util.Map<String, JButton> actions = new java.util.LinkedHashMap<>();
        actions.put("Open browser", iconButton(ToolIcons.browser(), I18n.t("Open browser"), this::launchBrowser));
        JButton palette = iconButton(ToolIcons.console(), I18n.t("Command palette ({0})", (Os.MAC ? "Cmd" : "Ctrl") + "+K"), null);
        palette.addActionListener(e -> openPalette(palette));
        actions.put("Open command palette", palette);
        actions.put("Open search window", iconButton(ToolIcons.search(), I18n.t("Search"), () -> new SearchWindow(ctx).setVisible(true)));
        String order = ctx.settings().get("ui.titleActions", "");
        java.util.List<String> names = order.isEmpty() ? java.util.List.of("Open browser", "Open command palette") : java.util.Arrays.asList(order.split("\\|"));
        for (String n : names) if (actions.containsKey(n)) tools.add(actions.get(n));
        tools.add(iconButton(ToolIcons.gear(), I18n.t("Settings"), () -> SettingsDialog.open(this, ctx)));
        Hotkeys.install(ctx.settings(), this);
        // Ctrl+K (Cmd+K on a Mac) opens the palette from anywhere in the window.
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_K, java.awt.Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "osertsuite.palette");
        getRootPane().getActionMap().put("osertsuite.palette", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { openPalette(palette); }
        });

        final JLayeredPane layer = new JLayeredPane();
        layer.setLayout(null);
        layer.add(tabs, JLayeredPane.DEFAULT_LAYER);
        layer.add(tools, JLayeredPane.PALETTE_LAYER);
        layer.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) {
                int w = layer.getWidth(), h = layer.getHeight();
                tabs.setBounds(0, 0, w, h);
                tabs.doLayout();
                Dimension ts = tools.getPreferredSize();
                int rowH = tabs.getTabCount() > 0
                        ? tabs.getUI().getTabBounds(tabs, 0).height : ts.height;
                tools.setBounds(w - ts.width - 11, Math.max(0, (rowH - ts.height) / 2), ts.width, ts.height);
            }
        });
        return layer;
    }

    /**
     * Launch the bundled browser routed through the proxy, with the CA already
     * trusted: the same action as Open browser on the Proxy tab, reachable from
     * the globe in the top bar.
     */
    /** Open the suite browser; for dialogs that need to record a login. */
    public void launchBrowserPublic() { launchBrowser(); }

    private void launchBrowser() {
        osertsuite.proxy.ProxyServer server = null;
        for (ToolModule m : modules) {
            if (m instanceof osertsuite.proxy.ProxyTool p) { server = p.server(); break; }
        }
        if (server == null) {
            JOptionPane.showMessageDialog(this, I18n.t("The proxy is not running, so the browser cannot be launched."),
                    I18n.t("Open browser"), JOptionPane.WARNING_MESSAGE);
            return;
        }
        osertsuite.proxy.BrowserSetup.open(this, ctx, server);
    }

    /** A flat, icon-only button for the top-right tool strip. */
    private JButton iconButton(Icon icon, String tip, Runnable action) {
        JButton b = new JButton(icon);
        b.setToolTipText(Ui.tip(tip));
        b.setFocusable(false);
        b.setContentAreaFilled(false);
        b.setBorder(BorderFactory.createEmptyBorder(2, 5, 2, 4));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        if (action != null) b.addActionListener(e -> action.run());
        return b;
    }

    /** The command palette: every tool, sub-tab and settings page, searchable. */
    private void openPalette(Component anchor) {
        java.util.Map<String, java.util.List<String>> tools = new java.util.LinkedHashMap<>();
        for (String name : toolNames) {
            java.util.List<String> subs = new java.util.ArrayList<>();
            if (toolPage(name) instanceof JTabbedPane inner)
                for (int j = 0; j < inner.getTabCount(); j++) subs.add(inner.getTitleAt(j));
            tools.put(name, subs);
        }
        CommandPalette.show(anchor, ctx, tools, (tool, sub) -> {
            selectTool(tool);
            if (sub != null) {
                if (toolPage(tool) instanceof JTabbedPane inner)
                    for (int j = 0; j < inner.getTabCount(); j++) if (inner.getTitleAt(j).equals(Untrusted.text(sub))) inner.setSelectedIndex(j);
            }
        });
    }

    /**
     * A tool's inner tabs. A tool loaded from a jar chooses its titles, and a title that begins
     * with markup is set back so it shows as written and fetches nothing.
     */
    static JTabbedPane innerTabs(ToolModule.Tab[] tabs) {
        JTabbedPane inner = new JTabbedPane();
        inner.setFont(Ui.PLAIN);
        inner.setFocusable(false);
        for (ToolModule.Tab t : tabs) inner.addTab(Untrusted.text(t.title()), t.component());
        return inner;
    }

    // ---- unread badges: a dot after a tool's name when something was sent to it while it was not showing ----

    private static final String DOT = " \u2022";
    private static final java.util.regex.Pattern COUNT = java.util.regex.Pattern.compile(" \\(\\d+\\)$");
    /** A tab's title without its dot or its count: the tool's name. */
    static String plainTitle(String t) {
        if (t.endsWith(DOT)) t = t.substring(0, t.length() - DOT.length());
        return COUNT.matcher(t).replaceFirst("");
    }
    private final java.util.Map<String, Integer> toolCounts = new java.util.HashMap<>();
    /** A tool's title with its count of things not yet looked at, when it has one. */
    private String countedTitle(String name) {
        int n = toolCounts.getOrDefault(name, 0);
        return n > 0 ? name + " (" + n + ")" : name;
    }
    /** Show on a tool's tab how many things in it have not been looked at. */
    public void countTool(String name, int count) {
        if (count > 0) toolCounts.put(name, count); else toolCounts.remove(name);
        int i = indexOfTool(name);
        if (i < 0) return;   // a hidden tool shows its count when its tab comes back
        boolean dot = tabs.getTitleAt(i).endsWith(DOT);
        String title = countedTitle(name) + (dot ? DOT : "");
        if (!title.equals(tabs.getTitleAt(i))) tabs.setTitleAt(i, title);
    }
    /** A tool's page, on the strip or kept off it. */
    private Component toolPage(String name) {
        int i = indexOfTool(name);
        return i >= 0 ? tabs.getComponentAt(i) : tabLayout == null ? null : tabLayout.parkedPage(name);
    }
    private int indexOfTool(String name) {
        for (int i = 0; i < tabs.getTabCount(); i++) if (plainTitle(tabs.getTitleAt(i)).equals(name)) return i;
        return -1;
    }
    /** Mark a tool as having unread content, unless it is the one on screen. */
    public void badgeTool(String name) {
        // A hidden tool stays hidden when something is sent to it: only a request for the tool itself shows it again.
        if (tabLayout != null && tabLayout.sentTo(name)) return;
        int i = indexOfTool(name);
        if (i < 0 || i == tabs.getSelectedIndex() || tabs.getTitleAt(i).endsWith(DOT)) return;
        tabs.setTitleAt(i, tabs.getTitleAt(i) + DOT);
    }
    private void clearBadge(int i) {
        if (i < 0 || i >= tabs.getTabCount() || !tabs.getTitleAt(i).endsWith(DOT)) return;
        String name = plainTitle(tabs.getTitleAt(i));
        if (!waiting.contains(name)) tabs.setTitleAt(i, countedTitle(name));   // a tool with something waiting keeps its dot
    }

    /** The tools with something waiting for the user: their tab keeps its dot, also while it is on screen. */
    private final java.util.Set<String> waiting = new java.util.HashSet<>();
    /** Mark a tool's tab while something in it waits for the user, a held message in Intercept for one. */
    public void waitingTool(String name, boolean on) {
        if (on) waiting.add(name); else waiting.remove(name);
        int i = indexOfTool(name);
        if (i < 0) return;
        String title = countedTitle(name) + (on ? DOT : "");
        if (!title.equals(tabs.getTitleAt(i))) tabs.setTitleAt(i, title);
    }

    private void showProxyHelp() {
        JOptionPane.showMessageDialog(this,
            "1. Set your browser's HTTP and HTTPS proxy to 127.0.0.1 port " + osertsuite.proxy.ProxyListener.DEFAULT_PORT + ".\n" +
            "2. Browse to http://osertsuite/ and install the CA certificate.\n" +
            "3. Trust it for identifying websites, then reload your target.\n\n" +
            "Traffic appears on the proxy history tab and builds the target site map.",
            I18n.t("proxy setup"), JOptionPane.INFORMATION_MESSAGE);
    }

    /** Menu titles read as headings, like the tab strip: a leading capital. */
    private static String capitalise(String s) {
        return s == null || s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private JMenuItem addItem(JMenu menu, String label, java.awt.event.ActionListener l) {
        JMenuItem mi = new JMenuItem(Ui.sentence(label));
        mi.setFont(Ui.PLAIN);
        mi.addActionListener(l);
        menu.add(mi);
        return mi;
    }

    public SuiteContext context() { return ctx; }

    /** The name of the tool whose tab is open, in small letters ("proxy"), or empty. */
    public String selectedTool() {
        int i = tabs.getSelectedIndex();
        return i < 0 ? "" : plainTitle(tabs.getTitleAt(i));
    }

    public void selectTool(String name) {
        if (tabLayout != null) tabLayout.reveal(name);
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (plainTitle(tabs.getTitleAt(i)).equals(name)) { tabs.setSelectedIndex(i); return; }
        }
    }

    /** Restart in the first menu: asked first, with what it costs, then the project saved and opened again as on a change of text size. */
    void restart() {
        Restart.ask(this, ctx, null, () -> { if (UiScale.relaunchWith(currentScale(), Restart.arguments(ctx))) System.exit(0); }, null);
    }

    private double currentScale() {
        String s = System.getProperty("osertsuite.scaled");
        if (s != null) try { return Double.parseDouble(s); } catch (Exception ignored) {}
        return UiScale.desired();
    }

    /** Apply a new scale: save the project first, then relaunch to apply it. */
    private void relaunchScaled(double scale) {
        if (Math.abs(UiScale.clamp(scale) - currentScale()) < 0.001) return;   // already that size: nothing to restart for
        Restart.ask(this, ctx, "the new text size", () -> UiScale.changeTo(scale, Restart.arguments(ctx)), null);
    }

    /** A frame without the desktop's title bar must be told not to cover the desktop's panels. */
    @Override public synchronized void setExtendedState(int state) {
        if ((state & MAXIMIZED_BOTH) == MAXIMIZED_BOTH && isUndecorated()) {
            setMaximizedBounds(GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds());
        }
        super.setExtendedState(state);
    }

    /**
     * Close the application: at once when nothing would be lost, and after a
     * question when a scan is running or the project is in no file. The
     * question is drawn inside this window ({@link ExitPrompt}), never as a
     * window of its own, which a desktop may keep hidden underneath.
     */
    private void confirmExit() {
        boolean scanning = false;
        for (osertsuite.core.ScanTask t : ctx.tasks())
            // A scan has sites of its own; the two live tasks, which never finish, have none.
            if (t.sites().size() > 0 && t.state() != osertsuite.core.ScanTask.State.FINISHED) scanning = true;
        boolean unsaved = ctx.projectFile() == null && (!ctx.store().all().isEmpty() || !ctx.issues().isEmpty());
        String risk = ExitPrompt.risk(scanning, unsaved);
        if (risk.isEmpty() || ctx.settings().getBool("suite.noConfirmClose", false)) { exitNow(); return; }
        ExitPrompt.ask(this, risk, this::exitNow);
    }

    private void exitNow() {
        if (!osertsuite.intruder.ResultsWindow.keepAllNotes()) return;
        {
            // A session bound to a project file is written to it on the way out,
            // so nothing done since the last autosave is lost.
            java.io.File project = ctx.projectFile();
            if (project != null) {
                setStatus("Saving project " + project.getName() + "...");
                try {
                    StateIO.save(ctx, project);
                } catch (Exception e) {
                    int again = JOptionPane.showConfirmDialog(this,
                            "Could not save the project to " + project.getName() + ":\n" + e.getMessage()
                            + "\n\nExit anyway and discard unsaved work?",
                            I18n.t("Save project"), JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                    if (again != JOptionPane.YES_OPTION) { setStatus(" "); return; }
                }
            }
            SuiteShutdown.finish(ctx, modules);
            dispose();
            System.exit(0);
        }
    }
}
