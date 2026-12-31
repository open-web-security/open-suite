package osertsuite.extensions;


import osertsuite.i18n.I18n;
import osertsuite.ui.Glyphs;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Extensions > Store: a searchable list of the engine's marketplace add-ons on
 * the left and the selected add-on's detail card on the right: name and authors,
 * version and update date (when known), description, features, usage, source
 * and estimated system impact, with Install at the top. Ratings and popularity are left out: the marketplace
 * publishes neither. An installed add-on is removed on the Installed tab.
 */
public final class StorePanel extends JPanel {

    /** The widths the list's columns start at, and go back to. */
    private static final int[] COLUMN_WIDTHS = { 190, 150, 70 };
    /** Whose add-ons the Filter's one choice keeps: the engine's own makers. */
    private static final String MAKERS = "ZAP Dev Team";

    private final List<Catalogue.Entry> all = new ArrayList<>(Catalogue.load());
    private boolean makersOnly;
    private String query = "";
    private final List<Catalogue.Entry> shown = new ArrayList<>(all);
    /** The add-ons the engine carries, and those the user installed besides. */
    private final java.util.Set<String> included = new java.util.HashSet<>(), installed = new java.util.HashSet<>();
    /** The add-on being installed, or null. */
    private String installing;
    private final java.util.Map<String, String> outcomes = new java.util.HashMap<>();
    private final ListModel model = new ListModel();
    private final JTable list = new JTable(model);
    private final JPanel detail = new JPanel(new BorderLayout());

    /** The project's own extensions: each goes in the list under this prefix and its id, apart from the engine's add-ons. */
    private static final String STORE_PREFIX = "osert:";
    private static final String OURS = "OSERT Suite extensions";
    /** The settings key of the highest catalogue serial number seen, which a later catalogue may not go below. */
    static final String SERIAL = "store.serial";
    private final java.util.Map<String, SuiteStore.Item> storeItems = new java.util.LinkedHashMap<>();
    private final ExtensionLoader loader;
    private final osertsuite.core.Settings settings;
    private boolean oursOnly;
    private final JLabel storeState = Ui.label("");

    public StorePanel() { this(null, null); }

    /** @param loader the loader that runs installed extensions; null shows the engine's add-ons alone */
    public StorePanel(ExtensionLoader loader, osertsuite.core.Settings settings) {
        super(new BorderLayout());
        this.loader = loader;
        this.settings = settings;
        setOpaque(false);
        readInstalled();

        // ---- left: search and help above the list ----
        JTextField search = Ui.searchField(18);
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { filter(search.getText()); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { filter(search.getText()); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { filter(search.getText()); }
        });
        Ui.styleTable(list);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setShowGrid(false);
        list.setRowSorter(new javax.swing.table.TableRowSorter<>(model));
        for (int c = 0; c < COLUMN_WIDTHS.length; c++) list.getColumnModel().getColumn(c).setPreferredWidth(COLUMN_WIDTHS[c]);
        list.getColumnModel().getColumn(2).setCellRenderer(new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean f, int r, int c) {
                super.getTableCellRendererComponent(t, "", sel, f, r, c);
                setIcon(Boolean.TRUE.equals(v) ? Glyphs.tick(14, Theme.TEXT) : null);
                setHorizontalAlignment(CENTER);
                return this;
            }
        });
        list.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showSelected();
        });
        JPanel left = new JPanel(new BorderLayout(0, 6));
        left.setOpaque(false);
        left.setBorder(Ui.pad(10, 10, 10, 6));
        JButton help = Ui.helpButton("Store",
                "The store lists the scan engine's add-ons from the ZAP marketplace. Install downloads one, with anything it needs, "
                + "and adds it to the engine; Reinstall fetches its latest version again. An add-on you installed is removed on the Installed tab. "
                + "The three dots hold the table's layout, Refresh list, and Import add-on file for a .zap file you already have. "
                + "OSERT Suite extensions are built and published by the OSERT project from source it has reviewed; one you install is listed on the Installed tab.");
        // Filter at the left. Of Featured, Recently updated and the maker's own, the marketplace
        // says nothing of the first two, so the one that can be told is offered.
        JButton filterButton = new JButton(I18n.t("Filter"), Glyphs.funnel(15, Theme.TEXT));
        filterButton.setFont(Ui.PLAIN);
        filterButton.setFocusPainted(false);
        filterButton.setContentAreaFilled(false);
        filterButton.setBorder(Ui.pad(3, 2, 3, 6));
        JLabel arrow = new JLabel(Glyphs.chevron(14, Theme.TEXT, 1));
        filterButton.addActionListener(e -> {
            JPanel chips = new JPanel();
            chips.setLayout(new BoxLayout(chips, BoxLayout.Y_AXIS));
            chips.setBackground(Theme.CONTENT);
            chips.setBorder(Ui.pad(8, 6, 8, 8));
            chips.add(Ui.chip(MAKERS, makersOnly, on -> { makersOnly = on; if (on) oursOnly = false; filter(query); }));
            if (loader != null) chips.add(Ui.chip(OURS, oursOnly, on -> { oursOnly = on; if (on) makersOnly = false; filter(query); }));
            JPopupMenu m = new JPopupMenu();
            m.setBorder(BorderFactory.createLineBorder(Ui.GRID));
            m.add(chips);
            arrow.setIcon(Glyphs.chevron(14, Theme.TEXT, 2));
            m.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
                public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent x) { }
                public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent x) { arrow.setIcon(Glyphs.chevron(14, Theme.TEXT, 1)); }
                public void popupMenuCanceled(javax.swing.event.PopupMenuEvent x) { }
            });
            m.show(filterButton, 60, filterButton.getHeight());
        });
        JPanel filterSide = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        filterSide.setOpaque(false);
        filterSide.add(filterButton);
        filterSide.add(arrow);

        // The three dots: the table's layout, reading the list again, and an add-on file from disk.
        JButton more = Glyphs.button(Glyphs.kebab(), I18n.t("More actions"), null);
        more.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            JMenu layout = new JMenu(I18n.t("Table layout"));
            layout.setFont(Ui.PLAIN);
            javax.swing.table.TableColumnModel cm = list.getColumnModel();
            for (int c = 0; c < model.getColumnCount(); c++) {
                javax.swing.table.TableColumn col = cm.getColumn(list.convertColumnIndexToView(c));
                int width = COLUMN_WIDTHS[c];
                JCheckBoxMenuItem it = new JCheckBoxMenuItem(Ui.headerText(model.getColumnName(c)), col.getMaxWidth() > 0);
                it.setFont(Ui.PLAIN);
                it.addActionListener(a -> showColumn(col, it.isSelected(), width));
                layout.add(it);
            }
            layout.addSeparator();
            JMenuItem restore = new JMenuItem(I18n.t("Restore default layout"));
            restore.setFont(Ui.PLAIN);
            restore.addActionListener(a -> {
                for (int c = 0; c < model.getColumnCount(); c++) showColumn(cm.getColumn(list.convertColumnIndexToView(c)), true, COLUMN_WIDTHS[c]);
                list.getRowSorter().setSortKeys(null);
            });
            layout.add(restore);
            m.add(layout);
            JMenuItem again = new JMenuItem(I18n.t("Refresh list"), Glyphs.restore(15, Theme.ICON));
            again.setFont(Ui.PLAIN);
            again.addActionListener(a -> { rebuild(); readInstalled(); filter(query); readStore(); });
            m.add(again);
            JMenuItem file = new JMenuItem(I18n.t("Import add-on file"), Glyphs.download(15, Theme.ICON));
            file.setFont(Ui.PLAIN);
            file.addActionListener(a -> importFile());
            m.add(file);
            m.show(more, 0, more.getHeight());
        });
        JPanel marks = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        marks.setOpaque(false);
        marks.add(help);
        marks.add(more);
        JPanel searchRow = new JPanel(new BorderLayout(8, 0));
        searchRow.setOpaque(false);
        searchRow.add(filterSide, BorderLayout.WEST);
        searchRow.add(search, BorderLayout.CENTER);
        searchRow.add(marks, BorderLayout.EAST);
        left.add(searchRow, BorderLayout.NORTH);
        JScrollPane sp = Ui.scroll(list);
        sp.setPreferredSize(new Dimension(410, 10));
        left.add(sp, BorderLayout.CENTER);
        storeState.setForeground(Theme.MUTED);
        storeState.setVisible(false);
        left.add(storeState, BorderLayout.SOUTH);
        // What is installed can change on the Installed tab while this one is hidden.
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) {
                refresh();
                if (loader != null && System.nanoTime() - lastRead > STALE_NANOS) readStore();
            }
        });

        // ---- right: detail card ----
        detail.setOpaque(false);
        detail.setBorder(Ui.pad(10, 12, 10, 12));
        showEmpty();

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, detail);
        split.setDividerSize(1);
        split.setBorder(null);
        split.setDividerLocation(440);
        add(split, BorderLayout.CENTER);
        if (!shown.isEmpty()) list.setRowSelectionInterval(0, 0);
        tidy();
        readStore();
    }

    /** Jars the store once kept that are on no list any more: an extension removed on the Installed tab leaves its file behind. */
    private void tidy() {
        if (loader == null) return;
        java.util.Set<java.io.File> listed = new java.util.HashSet<>();
        for (LoadedExtension x : loader.items()) listed.add(x.file.getAbsoluteFile());
        java.io.File[] kept = folder.toFile().listFiles();
        if (kept == null) return;
        for (java.io.File f : kept) {
            if (listed.contains(f.getAbsoluteFile()) || !(f.getName().endsWith(".jar") || f.getName().endsWith(".part"))) continue;
            try { java.nio.file.Files.deleteIfExists(f.toPath()); } catch (java.io.IOException ignore) { /* left where it is */ }
        }
    }

    /** The list again: the project's own extensions first, then the engine's add-ons. */
    private void rebuild() {
        all.clear();
        for (SuiteStore.Item i : storeItems.values())
            all.add(new Catalogue.Entry(STORE_PREFIX + i.id(), i.name(), i.authors(), i.description(), i.version(), i.updated(),
                    0, 0, i.source(), "", List.of(), List.of(), ""));
        all.addAll(Catalogue.load());
    }

    /** Read the project's catalogue away from the event thread, and show what it lists or why it could not be read. */
    private void readStore() {
        if (loader == null) return;
        lastRead = System.nanoTime();
        long least = settings == null ? 0 : parse(settings.get(SERIAL, "0"));
        Thread t = new Thread(() -> {
            SuiteStore.Listing got = null;
            String why = "";
            try { got = fetchListing(least); }
            catch (RuntimeException e) { why = String.valueOf(e.getMessage()); }
            SuiteStore.Listing listing = got;
            String reason = why;
            SwingUtilities.invokeLater(() -> shownListing(listing, reason));
        }, "store-catalogue");
        t.setDaemon(true);
        t.start();
    }

    /** Where the store's jars are kept; a test gives a folder of its own before it makes a panel. */
    static java.nio.file.Path defaultFolder;
    private final java.nio.file.Path folder = defaultFolder != null ? defaultFolder : SuiteStore.folder();

    /** When the catalogue was last asked for. Shown again later than this long after, the Store asks again. */
    private long lastRead;
    private static final long STALE_NANOS = 10L * 60 * 1_000_000_000L;

    /** Where the catalogue comes from; a test gives its own before it makes a panel. */
    static java.util.function.LongFunction<SuiteStore.Listing> defaultSource = SuiteStore::fetch;
    private final java.util.function.LongFunction<SuiteStore.Listing> source = defaultSource;

    private SuiteStore.Listing fetchListing(long least) { return source.apply(least); }

    private static long parse(String s) {
        try { return Long.parseLong(s.trim()); } catch (RuntimeException e) { return 0; }
    }

    void shownListing(SuiteStore.Listing listing, String reason) {
        if (listing == null) {
            storeState.setText(I18n.t("OSERT Suite extensions could not be read: {0}", reason));
            storeState.setVisible(true);
        } else {
            storeState.setVisible(false);
            if (settings != null) settings.set(SERIAL, String.valueOf(listing.serial()));
            // What was said of an install is about the version that was listed then.
            for (SuiteStore.Item i : listing.items()) {
                SuiteStore.Item was = storeItems.get(STORE_PREFIX + i.id());
                if (was != null && !was.version().equals(i.version())) outcomes.remove(STORE_PREFIX + i.id());
            }
            storeItems.clear();
            for (SuiteStore.Item i : listing.items()) storeItems.put(STORE_PREFIX + i.id(), i);
            Catalogue.Entry was = selected();
            rebuild();
            filter(query);
            if (was != null) for (int r = 0; r < shown.size(); r++) if (shown.get(r).id().equals(was.id())) {
                int v = list.convertRowIndexToView(r);
                if (v >= 0) list.setRowSelectionInterval(v, v);
            }
        }
        revalidate();
        repaint();
    }

    /** The version of a store extension that is on the Installed list, or null. */
    private String storeInstalled(String id) {
        if (loader == null) return null;
        String found = null;
        for (LoadedExtension x : loader.items()) {
            String[] kept = SuiteStore.kept(x.file, folder);
            if (kept != null && kept[0].equals(id) && (found == null || SuiteStore.later(kept[1], found))) found = kept[1];
        }
        return found;
    }

    private void filter(String q) {
        query = q == null ? "" : q;
        String needle = query.strip().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Catalogue.Entry x : all) {
            if (makersOnly && !x.authors().contains(MAKERS)) continue;
            if (oursOnly && !storeItems.containsKey(x.id())) continue;
            if (needle.isEmpty() || x.name().toLowerCase(Locale.ROOT).contains(needle)
                    || x.description().toLowerCase(Locale.ROOT).contains(needle)
                    || x.id().toLowerCase(Locale.ROOT).contains(needle)) shown.add(x);
        }
        model.fireTableDataChanged();
        if (!shown.isEmpty()) list.setRowSelectionInterval(0, 0); else showEmpty();
    }

    private Catalogue.Entry selected() {
        int r = list.getSelectedRow();
        if (r < 0) return null;
        int m = list.convertRowIndexToModel(r);
        return m < 0 || m >= shown.size() ? null : shown.get(m);
    }

    private void showEmpty() {
        detail.removeAll();
        JLabel l = Ui.label(all.isEmpty()
                ? I18n.t("The catalogue is empty. Add entries to {0}", Catalogue.userFile())
                : I18n.t("Select an extension to see its details."));
        l.setForeground(Theme.MUTED);
        l.setHorizontalAlignment(SwingConstants.CENTER);
        detail.add(l, BorderLayout.CENTER);
        detail.revalidate();
        detail.repaint();
    }

    private void showSelected() {
        Catalogue.Entry x = selected();
        if (x == null) { showEmpty(); return; }
        detail.removeAll();
        detail.add(Ui.scroll(card(x)), BorderLayout.CENTER);
        detail.revalidate();
        detail.repaint();
    }

    /** The detail card, laid out top to bottom. */
    private JComponent card(Catalogue.Entry x) {
        SuiteStore.Item ours = storeItems.get(x.id());
        if (ours != null) return storeCard(ours);
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setOpaque(false);
        col.setBorder(Ui.pad(4, 6, 20, 6));

        // Heading: a large bookmark, the name over the authors, and the one button at the right.
        JPanel title = new JPanel(new BorderLayout(12, 0));
        title.setOpaque(false);
        JLabel mark = new JLabel(Glyphs.bookmark(40, Theme.TEXT, false));
        mark.setVerticalAlignment(SwingConstants.TOP);
        title.add(mark, BorderLayout.WEST);
        JPanel names = new JPanel();
        names.setLayout(new BoxLayout(names, BoxLayout.Y_AXIS));
        names.setOpaque(false);
        JLabel name = new JLabel(x.name());
        name.setFont(new Font("Dialog", Font.BOLD, 19));
        names.add(name);
        if (!x.authors().isBlank()) {
            JLabel by = Ui.label(x.authors());
            by.setFont(Ui.PLAIN.deriveFont(Ui.PLAIN.getSize2D() + 2f));
            by.setBorder(Ui.pad(4, 0, 0, 0));
            names.add(by);
        }
        title.add(names, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        actions.setOpaque(false);
        boolean busy = x.id().equals(installing);
        if (included.contains(x.id())) {
            JButton b = Ui.primaryButton(I18n.t("Included"), I18n.t("This add-on is included with the engine"));
            b.setEnabled(false);
            actions.add(b);
        } else {
            // Install, and Reinstall once installed. Removing is done on the Installed tab.
            boolean have = installed.contains(x.id());
            JButton b = Ui.primaryButton(I18n.t(busy ? "Installing..." : have ? "Reinstall" : "Install"), I18n.t(have
                    ? "Download this add-on from the ZAP marketplace again, in its latest version"
                    : "Download this add-on from the ZAP marketplace and add it to the engine"));
            b.setEnabled(installing == null);
            b.addActionListener(e -> install(x));
            actions.add(b);
        }
        title.add(actions, BorderLayout.EAST);
        add(col, title);
        add(col, rule());

        // Version and update date, between two rules. Only facts we have: an installed add-on's version is its file's.
        String version = installed.contains(x.id()) ? osertsuite.engine.ZapEngine.addonVersion(x.id()) : "";
        if (version.isBlank()) version = x.version();
        JPanel stats = new JPanel(new GridLayout(1, 0, 20, 0));
        stats.setOpaque(false);
        if (!version.isBlank()) stats.add(stat("Version:", Ui.label(version)));
        if (!x.updated().isBlank()) stats.add(stat("Updated:", Ui.label(x.updated())));
        if (stats.getComponentCount() > 0) {
            add(col, stats);
            add(col, rule());
        }
        String outcome = busy ? "Downloading from the ZAP marketplace. Scans can carry on meanwhile." : outcomes.get(x.id());
        if (outcome != null) add(col, para(outcome));

        // Description, note.
        if (!x.description().isBlank()) add(col, para(x.description()));
        add(col, para(inSuite(x)));
        if (!x.note().isBlank()) {
            JTextArea n = para("Note: " + x.note());
            n.setForeground(Ui.ERROR_RED);
            add(col, n);
        }

        if (!x.features().isEmpty()) {
            add(col, Box.createVerticalStrut(8));
            add(col, Ui.bold("Features"));
            for (String f : x.features()) add(col, bullet("•  " + f));
        }
        if (!x.usage().isEmpty()) {
            add(col, Box.createVerticalStrut(8));
            add(col, Ui.bold("Usage"));
            int i = 1;
            for (String u : x.usage()) add(col, bullet((i++) + ".  " + u));
        }

        if (!x.source().isBlank()) {
            add(col, rule());
            JPanel src = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            src.setOpaque(false);
            src.add(Ui.bold("Source:"));
            src.add(link(x.source(), x.source()));
            add(col, src);
        }
        JPanel page = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        page.setOpaque(false);
        page.add(Ui.bold(I18n.t("Marketplace page:")));
        page.add(link(x.page(), x.page()));
        add(col, page);

        add(col, Box.createVerticalStrut(12));
        JPanel impactHead = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        impactHead.setOpaque(false);
        impactHead.add(new JLabel(Glyphs.help(16, Theme.MUTED)));
        impactHead.add(Ui.bold(I18n.t("Estimated system impact")));
        add(col, impactHead);
        JPanel impact = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        impact.setOpaque(false);
        impact.add(Ui.label(I18n.t("Overall:")));
        impact.add(Ui.bold(x.impact().isBlank() ? I18n.t("Not measured") : I18n.t(x.impact())));
        add(col, impact);
        return col;
    }

    /** The detail card of one of the project's own extensions. */
    private JComponent storeCard(SuiteStore.Item x) {
        String key = STORE_PREFIX + x.id();
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setOpaque(false);
        col.setBorder(Ui.pad(4, 6, 20, 6));

        JPanel title = new JPanel(new BorderLayout(12, 0));
        title.setOpaque(false);
        JLabel mark = new JLabel(Glyphs.bookmark(40, Theme.TEXT, false));
        mark.setVerticalAlignment(SwingConstants.TOP);
        title.add(mark, BorderLayout.WEST);
        JPanel names = new JPanel();
        names.setLayout(new BoxLayout(names, BoxLayout.Y_AXIS));
        names.setOpaque(false);
        JLabel name = new JLabel();
        name.putClientProperty("html.disable", Boolean.TRUE);
        name.setText(x.name());
        name.setFont(new Font("Dialog", Font.BOLD, 19));
        names.add(name);
        if (!x.authors().isBlank()) {
            JLabel by = Ui.label(osertsuite.ui.Untrusted.text(x.authors()));
            by.setFont(Ui.PLAIN.deriveFont(Ui.PLAIN.getSize2D() + 2f));
            by.setBorder(Ui.pad(4, 0, 0, 0));
            names.add(by);
        }
        title.add(names, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
        actions.setOpaque(false);
        boolean busy = key.equals(installing);
        String have = storeInstalled(x.id());
        boolean update = have != null && SuiteStore.later(x.version(), have);
        JButton b = Ui.primaryButton(I18n.t(busy ? "Installing..." : have == null ? "Install" : update ? "Update" : "Installed"),
                I18n.t(have == null ? "Download this extension from the OSERT Suite store and load it"
                        : update ? "Download the newer version from the OSERT Suite store and load it in place of the one installed"
                        : "This extension is installed; it is removed on the Installed tab"));
        b.setEnabled(installing == null && (have == null || update));
        b.addActionListener(e -> installOurs(x));
        actions.add(b);
        title.add(actions, BorderLayout.EAST);
        add(col, title);
        add(col, rule());

        JPanel stats = new JPanel(new GridLayout(1, 0, 20, 0));
        stats.setOpaque(false);
        stats.add(stat(I18n.t("Version:"), Ui.label(have != null && update ? I18n.t("{0} (installed: {1})", x.version(), have) : x.version())));
        if (!x.updated().isBlank()) stats.add(stat(I18n.t("Updated:"), Ui.label(osertsuite.ui.Untrusted.text(x.updated()))));
        if (!x.licence().isBlank()) stats.add(stat(I18n.t("Licence:"), Ui.label(osertsuite.ui.Untrusted.text(x.licence()))));
        add(col, stats);
        add(col, rule());
        String outcome = busy ? I18n.t("Downloading from the OSERT Suite store.") : outcomes.get(key);
        if (outcome != null) add(col, para(outcome));
        if (!x.description().isBlank()) add(col, para(x.description()));
        add(col, para(I18n.t("An OSERT Suite extension is built and published by the OSERT project from source it has reviewed and keeps. Its file is checked against the project's signed catalogue before it is loaded. Its code runs with your account's access.")));
        add(col, rule());
        if (x.source().startsWith("https://")) {
            JPanel src = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            src.setOpaque(false);
            src.add(Ui.bold(I18n.t("Source:")));
            src.add(link(x.source().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"), x.source()));
            add(col, src);
        }
        JPanel page = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        page.setOpaque(false);
        page.add(Ui.bold(I18n.t("Store:")));
        page.add(link(SuiteStore.PAGE, SuiteStore.PAGE));
        add(col, page);
        return col;
    }

    /** Download one of the project's extensions, check it, and load it in place of any earlier version. */
    private void installOurs(SuiteStore.Item x) {
        if (installing != null || loader == null) return;
        int answer = JOptionPane.showConfirmDialog(this, I18n.t("Download {0} {1} from the OSERT Suite store and load it?", x.name(), x.version()) + "\n"
                + I18n.t("Its code runs with your account's access."), I18n.t("Install extension"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) return;
        String key = STORE_PREFIX + x.id();
        installing = key;
        outcomes.remove(key);
        refresh();
        Thread t = new Thread(() -> {
            java.io.File file = null;
            String failed = null;
            try { file = fetchJar(x); }
            catch (java.io.IOException | RuntimeException e) { failed = String.valueOf(e.getMessage()); }
            java.io.File jar = file;
            String why = failed;
            SwingUtilities.invokeLater(() -> {
                installing = null;
                if (jar == null) {
                    outcomes.put(key, I18n.t("Could not install it: {0}", why));
                } else {
                    LoadedExtension row = loaded(x, jar);
                    outcomes.put(key, I18n.t("Downloaded and checked. Loading it..."));
                    said(key, row);
                }
                refresh();
            });
        }, "store-install");
        t.setDaemon(true);
        t.start();
    }

    /** Where a jar comes from; a test gives its own. */
    interface Jars { java.io.File get(SuiteStore.Item item) throws java.io.IOException; }
    Jars jars = item -> SuiteStore.download(item, folder);

    private java.io.File fetchJar(SuiteStore.Item x) throws java.io.IOException { return jars.get(x); }

    /** Put the new jar on the Installed list and take every earlier version of the same extension off it. */
    LoadedExtension loaded(SuiteStore.Item x, java.io.File jar) {
        for (LoadedExtension old : loader.items()) {
            String[] kept = SuiteStore.kept(old.file, jar.getParentFile().toPath());
            if (kept == null || !kept[0].equals(x.id()) || old.file.equals(jar)) continue;
            loader.remove(old);
            try { java.nio.file.Files.deleteIfExists(old.file.toPath()); } catch (java.io.IOException ignore) { /* left on disk, unused */ }
        }
        for (LoadedExtension have : loader.items()) if (have.file.equals(jar)) return have;
        return loader.add("Java", jar, true);
    }

    /** Once the extension has loaded or failed to, say which: a jar that is kept but did not load is not called installed. */
    private void said(String key, LoadedExtension row) {
        Thread t = new Thread(() -> {
            long end = System.nanoTime() + 120_000_000_000L;
            while (!row.done && System.nanoTime() < end) {
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
            }
            SwingUtilities.invokeLater(() -> {
                outcomes.put(key, outcome(row));
                refresh();
            });
        }, "store-loaded");
        t.setDaemon(true);
        t.start();
    }

    /** What the card says of an extension the store has just put on the Installed list. */
    static String outcome(LoadedExtension row) {
        if (row.loaded) return I18n.t("Installed. It is listed on the Installed tab.");
        return I18n.t("It was downloaded and checked, but did not load: {0}. It is listed on the Installed tab.", row.done ? row.status : I18n.t("it is still loading"));
    }

    private void install(Catalogue.Entry x) {
        if (installing != null) return;
        // Its code runs in the engine, so it is asked first, as for an extension.
        int answer = JOptionPane.showConfirmDialog(this, "Download " + x.name() + " from the ZAP marketplace and add it to the scan engine?\n"
                + "Anything it needs is downloaded too. Its code runs with your account's access.", I18n.t("Install add-on"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) return;
        installing = x.id();
        outcomes.remove(x.id());
        refresh();
        Thread t = new Thread(() -> {
            String outcome;
            try {
                osertsuite.engine.ZapEngine.installAddon(x.id());
                outcome = "Installed." + whenUsed();
            } catch (Exception e) {
                outcome = "Could not install it: " + e.getMessage();
            }
            String said = outcome;
            SwingUtilities.invokeLater(() -> {
                installing = null;
                outcomes.put(x.id(), said);
                refresh();
            });
        }, "addon-install");
        t.setDaemon(true);
        t.start();
    }

    /** Keep an add-on file the user has on disk. It is code for the engine, so it is asked first, as for an install. */
    private void importFile() {
        JFileChooser pick = new JFileChooser();
        pick.setDialogTitle("Import add-on file");
        pick.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("ZAP add-on (*.zap)", "zap"));
        if (pick.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        java.io.File f = pick.getSelectedFile();
        int answer = JOptionPane.showConfirmDialog(this, "Add " + f.getName() + " to the scan engine?\n"
                + "Its code runs with your account's access. Only add a file from a maker you trust.", I18n.t("Import add-on file"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) return;
        try {
            String id = osertsuite.engine.ZapEngine.importAddon(f.toPath());
            outcomes.put(id, "Installed from " + f.getName() + "." + whenUsed());
            refresh();
            JOptionPane.showMessageDialog(this, ("Added " + id + ". It is listed on the Installed tab." + whenUsed()).strip(),
                    I18n.t("Import add-on file"), JOptionPane.INFORMATION_MESSAGE);
        } catch (java.io.IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(this, I18n.t("Could not add it: {0}", e.getMessage()), I18n.t("Import add-on file"), JOptionPane.ERROR_MESSAGE);
        }
    }

    /** Show or hide one column of the list in place. */
    private static void showColumn(javax.swing.table.TableColumn col, boolean show, int width) {
        col.setMinWidth(show ? 15 : 0);
        col.setMaxWidth(show ? Integer.MAX_VALUE : 0);
        col.setPreferredWidth(show ? width : 0);
        col.setResizable(show);
    }

    private void readInstalled() {
        included.clear();
        installed.clear();
        try {
            osertsuite.engine.ZapEngine engine = osertsuite.engine.ZapEngine.shared();
            if (engine != null) included.addAll(engine.addons());
            installed.addAll(osertsuite.engine.ZapEngine.installedAddons());
        } catch (RuntimeException ignore) { /* no engine: nothing is installed */ }
    }

    /**
     * What the add-on adds that OSERT Suite shows. An add-on is code for the scan
     * engine: its checks run in scans, while windows, menus and settings pages
     * it has for ZAP's own window have nowhere to appear.
     */
    private String inSuite(Catalogue.Entry x) {
        String rest = "Anything it adds to ZAP's own window, such as menus, tools or settings pages, does not appear in OSERT Suite.";
        int[] checks = installed.contains(x.id()) ? osertsuite.engine.ZapEngine.addonChecks(x.id()) : null;
        if (checks == null) return "In OSERT Suite, an add-on works inside the scan engine: any scan checks it brings run in your scans, "
                + "and are listed under Settings > Scanner. " + rest;
        if (checks[0] + checks[1] == 0) return "In OSERT Suite: it brings no scan checks of its own; other add-ons may use it. " + rest;
        List<String> parts = new ArrayList<>();
        if (checks[0] > 0) parts.add(checks[0] + (checks[0] == 1 ? " active scan check, listed under Settings > Scanner > active policy" : " active scan checks, listed under Settings > Scanner > active policy"));
        if (checks[1] > 0) parts.add(checks[1] + (checks[1] == 1 ? " passive scan check, listed under Settings > Scanner > passive" : " passive scan checks, listed under Settings > Scanner > passive"));
        return "In OSERT Suite: it adds " + String.join(", and ", parts) + ". They run in your scans. " + rest;
    }

    /** A running engine keeps the add-ons it started with. */
    private static String whenUsed() {
        osertsuite.engine.ZapEngine engine = osertsuite.engine.ZapEngine.shared();
        return engine != null && engine.running() ? " The engine is running, so this takes effect when OSERT Suite is next started." : "";
    }

    private void refresh() {
        readInstalled();
        list.repaint();
        if (selected() != null) showSelected();
    }

    // ---- small layout helpers ----

    private static void add(JPanel col, Component c) {
        if (c instanceof JComponent jc) {
            jc.setAlignmentX(Component.LEFT_ALIGNMENT);
            Dimension p = jc.getPreferredSize();
            jc.setMaximumSize(new Dimension(Integer.MAX_VALUE, p.height));
        }
        col.add(c);
    }

    private static JPanel stat(String label, Component value) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        p.setOpaque(false);
        p.add(Ui.bold(label));
        p.add(value);
        return p;
    }

    private static JComponent rule() {
        JSeparator s = new JSeparator();
        s.setBorder(Ui.pad(10, 0, 10, 0));
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.setBorder(Ui.pad(10, 0, 10, 0));
        wrap.add(s, BorderLayout.CENTER);
        return wrap;
    }

    private static JTextArea para(String text) {
        JTextArea a = Ui.note(text);
        Ui.sizeNote(a, 760);
        return a;
    }

    private static JTextArea bullet(String text) {
        JTextArea a = Ui.note(text);
        a.setBorder(Ui.pad(0, 14, 0, 0));
        Ui.sizeNote(a, 740);
        return a;
    }

    private static JComponent link(String text, String url) {
        JLabel l = new JLabel("<html><u>" + text + "</u></html>");
        l.setFont(Ui.PLAIN);
        l.setForeground(new Color(0x1A, 0x5F, 0xB4));
        l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        l.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                try { Desktop.getDesktop().browse(java.net.URI.create(url)); } catch (Exception ignore) { }
            }
        });
        return l;
    }

    private final class ListModel extends AbstractTableModel {
        @Override public int getRowCount() { return shown.size(); }
        // The columns, less the ones there is nothing to fill with: rating, popularity, last updated, detail.
        @Override public int getColumnCount() { return 3; }
        @Override public String getColumnName(int c) { return c == 0 ? "Name" : c == 1 ? "Author" : "Installed"; }
        @Override public Class<?> getColumnClass(int c) { return c == 2 ? Boolean.class : String.class; }
        @Override public Object getValueAt(int r, int c) {
            Catalogue.Entry x = shown.get(r);
            SuiteStore.Item ours = storeItems.get(x.id());
            if (ours != null) return c == 0 ? x.name() : c == 1 ? x.authors() : (Boolean) (storeInstalled(ours.id()) != null);
            return c == 0 ? x.name() : c == 1 ? x.authors() : (Boolean) (included.contains(x.id()) || installed.contains(x.id()));
        }
    }
}
