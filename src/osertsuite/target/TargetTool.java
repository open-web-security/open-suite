package osertsuite.target;


import osertsuite.i18n.I18n;
import osertsuite.core.*;
import osertsuite.ui.*;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.tree.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** The target tool: a site map tree and the suite-wide scope editor. */
public class TargetTool implements ToolModule {

    private SuiteContext ctx;
    private SiteMap siteMap = new SiteMap();
    private JTree tree;
    private DefaultTreeModel treeModel;
    private final java.util.Map<SiteMap.Node, DefaultMutableTreeNode> treeNodes = new java.util.IdentityHashMap<>();
    /** In the crawl paths view, the words of the link that first led to each page. */
    private final java.util.Map<SiteMap.Node, String> crawlLabels = new java.util.IdentityHashMap<>();
    private ItemsModel itemsModel;
    private JTable itemsTable;
    /** The Contents table's status code column, by which it is sorted at first. */
    static final int STATUS_COLUMN = 4;
    // One filter for the tree and the contents table.
    private final osertsuite.proxy.HistoryFilter itemsFilter = osertsuite.proxy.HistoryFilter.siteMapDefaults();
    private JButton itemsFilterButton;
    private boolean crawlPathsView;
    private MessageEditor reqView, respView;
    private osertsuite.ui.MessagePair pair;
    private JTree issuesTree;
    private DefaultTreeModel issuesTreeModel;
    private javax.swing.JEditorPane issueAdvisory;
    private JTextArea pathToIssue;
    private IssueLogModel issueLogModel;
    private MessageEditor issueReq, issueResp;
    private final osertsuite.ui.Coalescer issuesRefresh =
            new osertsuite.ui.Coalescer(250, this::refreshIssues);
    private SiteMap.Node selectedNode;
    private java.util.List<SiteMap.Node> selectedNodes = new java.util.ArrayList<>();

    public TargetTool() {}

    @Override public String name() { return "target"; }
    @Override public boolean alwaysTabbed() { return true; }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        ctx.addSiteMapListener(new SuiteContext.SiteMapListener() {
            @Override public void siteMapChanged(LogEntry e) {
                // Coalesce: queue the entry and sync the tree once per tick, so a
                // burst of traffic (or a crawl) costs one tree sync, not one each.
                pendingEntries.add(e);
                SwingUtilities.invokeLater(() -> { if (!syncTimer.isRunning()) syncTimer.start(); });
            }
            @Override public void siteMapSeen(LogEntry e) {
                SwingUtilities.invokeLater(() -> { if (siteMap.addLinked(e)) syncTree(); });
            }
            @Override public void siteMapReloaded(List<LogEntry> all) {
                pendingEntries.clear();
                SwingUtilities.invokeLater(() -> reloadSiteMap(all));
            }
        });
        // refreshIssues walks every issue, sorts them and rebuilds the tree.
        // Doing that once per finding is what made a scan with a thousand
        // findings stop the window answering; a coalescer makes a burst cost
        // one rebuild.
        ctx.addIssueListener(new SuiteContext.IssueListener() {
            @Override public void issueAdded(Issue i) {
                findingsChanged();
                issuesRefresh.request();
                // A host the filter hides may now have a finding, and is then brought into view.
                if (i.service() != null && !itemsFilter.isEverything()) SwingUtilities.invokeLater(() -> {
                    if (hostsWithIssues.add(i.service().url())) rebuildTree();
                });
            }
            // A finding raised again, by the live audit or another scan, at an address it was not known at: it now
            // belongs under that address too, so the list is drawn again as for a new finding.
            @Override public void issueUpdated(Issue i) { findingsChanged(); issuesRefresh.request(); }
            @Override public void issuesReloaded()    { findingsChanged(); issuesRefresh.request(); SwingUtilities.invokeLater(() -> rebuildTree()); }
        });
        // "Show only in-scope items" depends on the scope, so a scope edit
        // re-filters the tree and the table.
        ctx.addScopeListener(() -> SwingUtilities.invokeLater(() -> {
            if (itemsFilter.inScopeOnly) applyItemsFilter();
            else if (tree != null) tree.repaint();   // in-scope and muted icons
        }));
    }

    // ---- tree filtering -----------------------------------------------------

    /**
     * Whether a site map node is shown under the current filter. A leaf shows
     * when its own exchange passes; a folder shows when anything beneath it
     * passes, or, with "hide empty folders" off, when its own URL is not
     * filtered out by scope.
     */
    private boolean nodeVisible(SiteMap.Node n) {
        if (itemsFilter.isEverything() && !itemsFilter.hideEmptyFolders) return true;
        // Every host the traffic went to is listed, whatever the filter hides of its pages: the filter narrows what is
        // shown under a host, it never makes a host that was reached disappear.
        if (n.isHost) return true;
        if (n.entry != null && itemsFilter.test(n.entry)) return true;
        for (LogEntry e : n.entries()) if (itemsFilter.test(e)) return true;
        // A node with findings under it stays in view whatever the filter hides: the site map is how the Issues pane is
        // reached, and a finding the live audit made on a page the filter hides (a background request of the browser that
        // came back as an error, a script or an image) would otherwise have no row to choose it from.
        if (hasIssueUnder(n)) return true;
        // An item the filter would hide stays in the tree, greyed, so nothing the traffic reached goes out of sight; only a
        // "not found" answer goes when the filter hides those, and a folder goes when nothing under it is left at all.
        if (anyShownGreyed(n)) { greyed.add(n); return true; }
        if (n.entry != null) return false;   // a requested item that is filtered out
        if (itemsFilter.hideEmptyFolders) return false;
        return !itemsFilter.inScopeOnly || n.service == null
                || ctx.scope().isInScope(n.service, n.isHost ? "/" : n.path);
    }

    /** The tree's items that the filter would hide but that stay in view, greyed. */
    private final java.util.Set<SiteMap.Node> greyed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** Whether a node holds a request the filter would hide for anything but a "not found" answer it hides. */
    private boolean anyShownGreyed(SiteMap.Node n) {
        java.util.List<LogEntry> all = new ArrayList<>(n.entries());
        if (n.entry != null) all.add(n.entry);
        for (LogEntry e : all) {
            if (siteMap.isLinked(e)) continue;                              // only seen in a link, never requested
            if (itemsFilter.hideNotFound && e.status() == 404) continue;
            return true;
        }
        return false;
    }

    /**
     * Whether any finding belongs under this node of the site map: only its own server's findings are looked at. The answer is
     * kept for each node until the findings change or the node gains children: the tree is brought up to date several times a
     * second while traffic arrives, and asking every folder of a large site map about every finding each time held the window.
     */
    private boolean hasIssueUnder(SiteMap.Node n) {
        if (n.service == null) return false;
        int gen = issuesGeneration.get();
        if (gen != issueUnderGeneration) { issueUnder.clear(); issueUnderGeneration = gen; }
        int kids = n.children.size();
        IssueUnderAnswer known = issueUnder.get(n);
        if (known != null && known.children() == kids) return known.under();
        boolean under = findIssueUnder(n);
        issueUnder.put(n, new IssueUnderAnswer(kids, under));
        return under;
    }

    private record IssueUnderAnswer(int children, boolean under) {}

    /** The answers of {@link #hasIssueUnder}, on the event thread, good while {@link #issuesGeneration} is unchanged. */
    private final java.util.Map<SiteMap.Node, IssueUnderAnswer> issueUnder = new java.util.IdentityHashMap<>();
    private int issueUnderGeneration = -1;

    /** Counts every change to the findings, from any thread. */
    private final java.util.concurrent.atomic.AtomicInteger issuesGeneration = new java.util.concurrent.atomic.AtomicInteger();

    private void findingsChanged() {
        issuesByServer = null;
        issuesGeneration.incrementAndGet();
    }

    private boolean findIssueUnder(SiteMap.Node n) {
        java.util.List<Issue> own = issuesByServer().get(n.service.url());
        if (own == null) return false;
        // A page that also stands for the folders below it (an older map) is asked the long way, as issueUnder does.
        if (!n.isHost && !n.folder && n.path != null && !n.path.isEmpty()
                && n.children.keySet().stream().anyMatch(k -> !k.startsWith("?"))) {
            for (Issue i : own) if (issueUnder(i, n)) return true;
            return false;
        }
        return addressesOf(n.service).under(n);
    }

    /**
     * Every address a server's findings were found at, put so that a node of the site map is answered at once: by its
     * own address, and by each folder above an address. Made once for each server after the findings change, where
     * asking every node about every finding cost the window a second and more a minute while a scan raised findings.
     * It answers as {@link #issueUnder} does.
     */
    static final class Addresses {
        private boolean any;
        /** Each address, whole and without its query. */
        private final java.util.Set<String> whole = new java.util.HashSet<>(), bare = new java.util.HashSet<>();
        /** Each address cut after each of its slashes: what a folder's address with a slash on the end is the start of. */
        private final java.util.Set<String> folders = new java.util.HashSet<>();

        Addresses(HttpService server, java.util.List<Issue> issues) {
            for (Issue i : issues) {
                if (i.service() == null || !i.host().equalsIgnoreCase(server.host()) || i.service().port() != server.port()
                        || i.service().secure() != server.secure()) continue;
                any = true;
                take(i.path());
                for (String location : i.locations()) {
                    int cut = location.indexOf(" [");
                    take(cut < 0 ? location : location.substring(0, cut));
                }
            }
        }

        private void take(String path) {
            if (path == null) return;
            whole.add(path);
            int q = path.indexOf('?');
            bare.add(q < 0 ? path : path.substring(0, q));
            for (int j = path.indexOf('/'); j >= 0; j = path.indexOf('/', j + 1)) folders.add(path.substring(0, j + 1));
        }

        boolean under(SiteMap.Node n) {
            if (!any) return false;
            String prefix = n.path == null ? "" : n.path;
            if (n.isHost || prefix.isEmpty()) return true;
            if (n.folder) return folders.contains(prefix.endsWith("/") ? prefix : prefix + "/") || whole.contains(prefix);
            return bare.contains(prefix);
        }
    }

    /** The addresses of each server's findings, made again after the findings change. */
    private final java.util.Map<String, Addresses> addresses = new java.util.HashMap<>();
    private int addressesGeneration = -1;

    private Addresses addressesOf(HttpService server) {
        int gen = issuesGeneration.get();
        if (gen != addressesGeneration) { addresses.clear(); addressesGeneration = gen; }
        return addresses.computeIfAbsent(server.url(), k -> new Addresses(server, issuesByServer().getOrDefault(k, java.util.List.of())));
    }

    /** The findings by the server they are of, made again only after the findings have changed. */
    private java.util.Map<String, java.util.List<Issue>> issuesByServer;

    private java.util.Map<String, java.util.List<Issue>> issuesByServer() {
        java.util.Map<String, java.util.List<Issue>> index = issuesByServer;
        if (index == null) {
            index = new java.util.HashMap<>();
            for (Issue i : ctx.issues()) if (i.service() != null) index.computeIfAbsent(i.service().url(), k -> new java.util.ArrayList<>()).add(i);
            issuesByServer = index;
        }
        return index;
    }

    /** The hosts that held findings when the tree was last brought up to date, to tell when one gains its first. */
    private final java.util.Set<String> hostsWithIssues = new java.util.HashSet<>();

    /** Rebuild the whole tree under the current filter, keeping what was expanded and selected. */
    private void rebuildTree() {
        if (treeModel == null || tree == null) return;
        java.util.Set<SiteMap.Node> expanded = new java.util.HashSet<>();
        for (int i = 0; i < tree.getRowCount(); i++) {
            TreePath p = tree.getPathForRow(i);
            if (tree.isExpanded(p) && ((DefaultMutableTreeNode) p.getLastPathComponent()).getUserObject() instanceof SiteMap.Node n)
                expanded.add(n);
        }
        java.util.List<SiteMap.Node> wasSelected = new ArrayList<>(selectedNodes == null ? List.of() : selectedNodes);
        DefaultMutableTreeNode rootTn = (DefaultMutableTreeNode) treeModel.getRoot();
        rootTn.removeAllChildren();
        treeNodes.clear();
        crawlLabels.clear();
        greyed.clear();
        treeNodes.put(siteMap.root(), rootTn);
        buildTree(siteMap.root(), rootTn);
        treeModel.reload();
        tree.expandPath(new TreePath(rootTn));
        for (SiteMap.Node n : expanded) {
            DefaultMutableTreeNode tn = treeNodes.get(n);
            if (tn != null) tree.expandPath(new TreePath(tn.getPath()));
        }
        java.util.List<TreePath> reselect = new ArrayList<>();
        for (SiteMap.Node n : wasSelected) {
            DefaultMutableTreeNode tn = treeNodes.get(n);
            if (tn != null) reselect.add(new TreePath(tn.getPath()));
        }
        if (!reselect.isEmpty()) tree.setSelectionPaths(reselect.toArray(new TreePath[0]));
        else if (tree.getRowCount() > 0) tree.setSelectionRow(0);
        else { selectedNodes = new ArrayList<>(); selectedNode = null; itemsModel.setEntries(List.of()); refreshIssues(); }
    }

    /** Entries recorded since the last tree sync, drained by {@link #syncTimer}. */
    private final java.util.concurrent.ConcurrentLinkedQueue<LogEntry> pendingEntries =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Fires once per burst of traffic: adds every queued entry, then syncs the tree once. */
    private final javax.swing.Timer syncTimer = new javax.swing.Timer(120, e -> {
        LogEntry le;
        boolean any = false;
        while ((le = pendingEntries.poll()) != null) {
            siteMap.add(le);
            passiveCrawl(le, true);
            any = true;
            if (le == this.shownItem) this.shownChanged = true;   // the shown exchange itself was updated (its answer came, say)
        }
        if (any) { syncTree(); showCrawlPathsState(); }
        if (pendingEntries.isEmpty()) ((javax.swing.Timer) e.getSource()).stop();
    });

    /**
     * Rebuild the site map and its tree from a restored history in one pass:
     * every node is created up front and the model is reloaded once, instead of
     * a tree sync per entry, which made opening a large project take minutes.
     */
    private void reloadSiteMap(List<LogEntry> all) {
        siteMap.clear();
        issueUnder.clear();
        for (LogEntry e : all) siteMap.add(e);
        for (LogEntry e : all) passiveCrawl(e, false);
        if (treeModel == null || tree == null) return;
        DefaultMutableTreeNode rootTn = (DefaultMutableTreeNode) treeModel.getRoot();
        rootTn.removeAllChildren();
        treeNodes.clear();
        crawlLabels.clear();
        greyed.clear();
        treeNodes.put(siteMap.root(), rootTn);
        buildTree(siteMap.root(), rootTn);
        selectedNodes = new ArrayList<>();
        selectedNode = null;
        treeModel.reload();
        tree.expandPath(new TreePath(rootTn));
        if (tree.getRowCount() > 0) tree.setSelectionRow(0);
        refreshIssues();
    }

    /**
     * The live passive crawl: add the same-site links in an HTML response to
     * the site map as items that have not been requested. Nothing is sent.
     * {@code report} is false when replaying a restored history, which should
     * rebuild the map without logging every link a second time.
     */
    /** True when everything at or under a node was seen and not requested. */
    private boolean onlySeen(SiteMap.Node n) {
        List<LogEntry> all = n.entries();
        if (all.isEmpty()) return false;
        for (LogEntry e : all) if (!siteMap.isLinked(e)) return false;
        return true;
    }

    /** List a link to another site in the map, under that site, as an item that was seen and never requested. */
    private void linkElsewhere(String link) {
        osertsuite.core.HttpService other = osertsuite.core.HttpService.parse(link);
        if (other == null) return;
        String path = LinkFinder.pathOn(other.url(), link);
        if (path == null) path = "/";
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        if (path.isEmpty()) path = "/";
        String hostHeader = other.host() + (other.defaultPort() ? "" : ":" + other.port());
        siteMap.addLinked(new LogEntry("link", other, new osertsuite.core.HttpMessage(
                ("GET " + path + " HTTP/1.1\r\nHost: " + hostHeader + "\r\n\r\n")
                        .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))));
    }

    private void passiveCrawl(LogEntry e, boolean report) {
        if (!PassiveCrawl.enabled() || e.service() == null) return;
        try {
            osertsuite.core.HttpMessage resp = e.response();
            if (resp == null) return;
            report &= !secondary;
            if (report) PassiveCrawl.responseProcessed(e);
            String mime = e.mimeType();
            if (mime == null || !mime.toLowerCase(java.util.Locale.ROOT).contains("html")) return;
            byte[] body = resp.body();
            if (body == null || body.length == 0 || body.length > LinkFinder.MAX_CHARS) return;
            String html = new String(body, java.nio.charset.StandardCharsets.ISO_8859_1);
            String origin = e.service().url();
            String hostHeader = e.service().host() + (e.service().defaultPort() ? "" : ":" + e.service().port());
            for (String link : LinkFinder.links(e.url(), html)) {
                String path = LinkFinder.pathOn(origin, link);
                if (path == null) {
                    // A link to another site. It is not followed, but it is listed under its own host, as
                    // seen and not requested: what an application points at or depends on is part of the map.
                    linkElsewhere(link);
                    continue;
                }
                LogEntry item = new LogEntry("link", e.service(), new osertsuite.core.HttpMessage(
                        ("GET " + path + " HTTP/1.1\r\nHost: " + hostHeader + "\r\n\r\n")
                                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                if (siteMap.addLinked(item) && report) PassiveCrawl.linkAdded(link, e.url(), e.service().host(), path);
            }
        } catch (RuntimeException ignored) {
            // A response that will not parse adds no links; the exchange itself is already in the map.
        }
    }

    private void buildTree(SiteMap.Node sm, DefaultMutableTreeNode tn) {
        // Crawl paths view drops the folder hierarchy: under each host every page the crawl requested sits under the page
        // whose link first led to it, named by that link's words, so the tree reads as the crawl's way through the site.
        if (crawlPathsView && sm.isHost) {
            java.util.List<SiteMap.Node> leaves = new ArrayList<>();
            collectRequested(sm, leaves);
            for (CrawlPaths.Step step : CrawlPaths.of(leaves)) {
                if (!nodeVisible(step.node())) continue;
                DefaultMutableTreeNode parent = step.from() == null ? tn : treeNodes.getOrDefault(step.from(), tn);
                DefaultMutableTreeNode c = new DefaultMutableTreeNode(step.node());
                treeNodes.put(step.node(), c);
                if (step.linkText() != null) crawlLabels.put(step.node(), step.linkText());
                parent.add(c);
            }
            return;
        }
        java.util.List<SiteMap.Node> kids = new ArrayList<>(sm.children.values());
        kids.sort(TargetTool::treeOrder);   // by name, as the tree is kept as it grows
        for (SiteMap.Node child : kids) {
            if (!nodeVisible(child)) continue;
            DefaultMutableTreeNode c = new DefaultMutableTreeNode(child);
            treeNodes.put(child, c);
            tn.add(c);
            buildTree(child, c);
        }
    }

    /** Every node at or below {@code n} that stands for a request that was made. */
    private void collectRequested(SiteMap.Node n, java.util.List<SiteMap.Node> out) {
        for (SiteMap.Node c : n.children.values()) {
            // The crawl paths view is the scanner's crawl: what a scan's crawl requested, not what was browsed through the proxy.
            if (c.entry != null && c.crawled && !siteMap.isLinked(c.entry)) out.add(c);
            collectRequested(c, out);
        }
    }

    /** Whether any scan's crawl has requested anything, so the crawl paths view has something to list. */
    static boolean anyCrawled(SiteMap.Node n) {
        for (SiteMap.Node c : n.children.values()) if (c.crawled || anyCrawled(c)) return true;
        return false;
    }

    private JPanel crawlPathsCards;
    private JComponent filterRow;

    /** The filter bar under the view switch: hidden with the map while the crawl paths view has nothing to show. */
    private static JComponent buildItemsFilterBarHolder(JPanel stacked) {
        return (JComponent) ((BorderLayout) stacked.getLayout()).getLayoutComponent(BorderLayout.CENTER);
    }

    /** Show the map, or the note that the crawl paths view is empty. */
    private void showCrawlPathsState() {
        if (crawlPathsCards == null) return;
        boolean empty = crawlPathsView && !anyCrawled(siteMap.root());
        ((java.awt.CardLayout) crawlPathsCards.getLayout()).show(crawlPathsCards, empty ? "empty" : "map");
        if (filterRow != null) filterRow.setVisible(!empty);
    }

    /** The "URL view" / "Crawl paths view" switch above the filter bar. */
    private JComponent buildViewSwitch() {
        return Ui.segmented(i -> { crawlPathsView = i == 1; rebuildTree(); showCrawlPathsState(); showDestination(); },
                "URL view", "Crawl paths view");
    }

    /**
     * The "Path to issue" tab: the chain of requests that led to the finding,
     * or a plain note for a passively detected one, which has no chain.
     */
    private JComponent buildPathToIssue() {
        pathToIssue = Ui.note("");
        pathToIssue.setBorder(Ui.pad(10, 12, 10, 12));
        return Ui.scroll(pathToIssue);
    }

    /** The "Log" tab: when the issue was recorded, by what, and against what path. */
    private JComponent buildIssueLog() {
        issueLogModel = new IssueLogModel();
        JTable t = new JTable(issueLogModel);
        Ui.styleTable(t);
        Ui.distributeWidths(t, 150, 90, 160, 300);
        return Ui.scroll(t);
    }

    /** One row per recorded step for the selected issue. */
    private static final class IssueLogModel extends AbstractTableModel {
        private final String[] cols = {"Time", "Source", "Action", "Path"};
        private final java.text.DateFormat fmt = new java.text.SimpleDateFormat("HH:mm:ss d MMM yyyy");
        private java.util.List<Object[]> rows = new ArrayList<>();

        void show(Issue i) {
            rows = new ArrayList<>();
            if (i != null) {
                rows.add(new Object[]{fmt.format(new java.util.Date(i.time())), osertsuite.dashboard.DashboardTool.taskName(i.source()), "Issue recorded", i.path()});
                if (i.request() != null) rows.add(new Object[]{fmt.format(new java.util.Date(i.time())), osertsuite.dashboard.DashboardTool.taskName(i.source()), "Request sent", i.request().startLine()});
            }
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Object getValueAt(int r, int c) { return rows.get(r)[c]; }
    }

    @Override public Tab[] tabs() {
        return new Tab[]{
                new Tab(I18n.t("Site map"), buildSiteMap()),
                new Tab(I18n.t("Scope"), buildScope()),
                new Tab(I18n.t("Issues"), new IssueDefinitionsPanel(ctx::issues)),
        };
    }

    private JComponent buildSiteMap() {
        DefaultMutableTreeNode rootTn = new DefaultMutableTreeNode(siteMap.root());
        treeNodes.clear();
        crawlLabels.clear();
        greyed.clear();
        treeNodes.put(siteMap.root(), rootTn);
        treeModel = new DefaultTreeModel(rootTn);
        tree = new osertsuite.ui.RowTree(treeModel);
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        ((osertsuite.ui.RowTree) tree).setConnectors(true);
        // Hosts carry a padlock (closed for https, open and red for http) and
        // are labelled by host and port, the scheme being what the padlock
        // says; folders and requests get flat icons. Out-of-scope nodes are
        // muted when a scope is set, so the target stands out.
        tree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override public Component getTreeCellRendererComponent(JTree t, Object value,
                    boolean sel, boolean exp, boolean leaf, int row, boolean focus) {
                super.getTreeCellRendererComponent(t, value, sel, exp, leaf, row, focus);
                if (value instanceof DefaultMutableTreeNode tn && tn.getUserObject() instanceof SiteMap.Node n) {
                    boolean muted = greyed.contains(n) || !ctx.scope().isEmpty() && n.service != null
                            && !ctx.scope().isInScope(n.service, n.isHost ? "/" : n.path);
                    if (n.isHost && n.service != null) {
                        setText(n.service.host() + (n.service.defaultPort() ? "" : ":" + n.service.port()));
                        setIcon(SiteIcons.host(n.service.secure(), muted));
                    } else {
                        if (crawlPathsView) {
                            String words = crawlLabels.get(n);
                            setText(words != null ? "\"" + words + "\"" : n.label.startsWith("?") ? n.path + n.label : n.path);
                        }
                        // A cog for a request that takes parameters, a folder for a path with pages under it.
                        boolean takes = false, under = false;
                        for (SiteMap.Node child : n.children.values()) { if (child.label.startsWith("?")) takes = true; else under = true; }
                        try { if (n.entry != null && n.entry.hasParameters()) takes = true; } catch (RuntimeException ignore) { }
                        setIcon(crawlPathsView ? SiteIcons.page(muted) : under || n.folder ? SiteIcons.folder(muted)
                                : takes ? SiteIcons.parameters(muted) : SiteIcons.page(muted));
                    }
                    // An item that was only seen, or a host or folder with nothing under it that was requested.
                    boolean unrequested = n.entry != null ? siteMap.isLinked(n.entry) : onlySeen(n);
                    if (!sel) setForeground(muted || unrequested ? Theme.MUTED : Theme.TEXT);
                }
                return this;
            }
        });

        itemsModel = new ItemsModel();
        itemsTable = new JTable(itemsModel) {
            // An item known only from a link reads in grey until it is requested.
            @Override public Component prepareRenderer(javax.swing.table.TableCellRenderer r, int row, int col) {
                Component c = super.prepareRenderer(r, row, col);
                if (!isRowSelected(row)) {
                    LogEntry e = itemsModel.at(convertRowIndexToModel(row));
                    c.setForeground(siteMap.isLinked(e) ? Theme.MUTED : getForeground());
                }
                return c;
            }
        };
        Ui.styleTable(itemsTable);
        // host, method, URL, params, status code, length, MIME type, title, notes, time requested
        Ui.exactWidths(itemsTable, 186, 73, 186, 73, 121, 73, 111, 186, 186, 113);
        Ui.centerCells(itemsTable);
        itemsTable.getColumnModel().getColumn(3).setCellRenderer(new Ui.TickRenderer());
        // Sorted by status code at first, the items that were only linked to (no status yet) after those that were requested.
        osertsuite.ui.NumberSorter<ItemsModel> itemsSorter = new osertsuite.ui.NumberSorter<>(itemsModel);
        itemsSorter.setComparator(STATUS_COLUMN, ItemsModel.STATUS_ORDER);
        itemsSorter.setSortKeys(java.util.List.of(new RowSorter.SortKey(STATUS_COLUMN, SortOrder.ASCENDING)));
        itemsTable.setRowSorter(itemsSorter);

        reqView = new MessageEditor(ctx, MessageEditor.REQUEST, false);
        respView = new MessageEditor(ctx, MessageEditor.RESPONSE, false);

        tree.addTreeSelectionListener(e -> showTreeSelection());
        // Drawn again only when another request is chosen: the table fills while traffic arrives.
        osertsuite.ui.RowSelection.watch(itemsTable, itemsModel::at, this::showItem);
        installTreeMenu();
        // The Contents table is a history table, so it carries the same right-click
        // menu (send to the tools, engagement tools, add to scope, copy URL, save).
        // Its last items are the site map's own, as in the tree's menu.
        contentsMenu = new osertsuite.proxy.HistoryContextMenu(ctx, itemsTable, itemsModel::at, null).setTail(this::siteMapTail);
        contentsMenu.install();

        itemsFilter.scope = ctx.scope();
        JScrollPane contentsTable = Ui.scroll(itemsTable);
        contentsTable.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER));
        // "Contents", with a search of the rows and the table's layout menu, heading the table.
        JTextField contentsSearch = Ui.searchField(22);
        contentsSearch.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void go() {
                String term = contentsSearch.getText().strip();
                javax.swing.table.TableRowSorter<javax.swing.table.TableModel> sorter;
                if (itemsTable.getRowSorter() instanceof javax.swing.table.TableRowSorter<?> have) {
                    @SuppressWarnings("unchecked") javax.swing.table.TableRowSorter<javax.swing.table.TableModel> s = (javax.swing.table.TableRowSorter<javax.swing.table.TableModel>) have;
                    sorter = s;
                } else {
                    sorter = new osertsuite.ui.NumberSorter<>(itemsTable.getModel());
                    itemsTable.setRowSorter(sorter);
                }
                sorter.setRowFilter(term.isEmpty() ? null : RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(term)));
            }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { go(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { go(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { go(); }
        });
        JButton contentsMenu = osertsuite.ui.Glyphs.menuButton(I18n.t("Table layout"), () -> osertsuite.ui.TableLayoutMenu.build(itemsTable));
        // The search is as wide as its 22 columns; in a pane too narrow for it beside the heading it drops to
        // its shortest rather than lie over the title.
        contentsSearch.setMinimumSize(new Dimension(Ui.em(90), contentsSearch.getPreferredSize().height));
        JPanel contentsTools = new JPanel(new java.awt.GridBagLayout());
        contentsTools.setOpaque(false);
        java.awt.GridBagConstraints at = new java.awt.GridBagConstraints();
        at.gridy = 0; at.weightx = 1;
        contentsTools.add(Box.createHorizontalGlue(), at);
        at.weightx = 0; at.fill = java.awt.GridBagConstraints.HORIZONTAL; at.insets = new Insets(0, 6, 0, 6);
        contentsTools.add(contentsSearch, at);
        at.fill = java.awt.GridBagConstraints.NONE; at.insets = new Insets(0, 0, 0, 0);
        contentsTools.add(contentsMenu, at);
        JPanel contentsHead = new JPanel(new BorderLayout());
        contentsHead.setOpaque(false);
        contentsHead.setBorder(Ui.pad(5, 10, 5, 6));
        contentsHead.add(contentsTools, BorderLayout.CENTER);
        // In the crawl paths view, the chosen page's address and title stand above its contents.
        destinationLine.setBorder(Ui.pad(8, 10, 2, 6));
        destinationLine.setOpaque(false);
        destinationLine.add(Ui.label(I18n.t("Destination URL:")));
        destinationLine.add(destinationUrl);
        destinationLine.add(Box.createHorizontalStrut(Ui.em(40)));
        destinationLine.add(Ui.label(I18n.t("Page title:")));
        destinationLine.add(pageTitle);
        destinationLine.setVisible(false);
        JPanel heads = new JPanel(new BorderLayout());
        heads.setOpaque(false);
        heads.add(destinationLine, BorderLayout.NORTH);
        heads.add(contentsHead, BorderLayout.CENTER);
        JPanel contents = new JPanel(new BorderLayout());
        contents.setOpaque(false);
        contents.add(heads, BorderLayout.NORTH);
        contents.add(contentsTable, BorderLayout.CENTER);

        osertsuite.ui.MessagePair detail = new osertsuite.ui.MessagePair(reqView, respView);
        this.pair = detail;
        JSplitPane center = new JSplitPane(JSplitPane.VERTICAL_SPLIT, contents, detail);
        center.setDividerSize(1);
        Ui.balance(center, 0.273);

        JComponent issuesPanel = buildIssuesPanel();

        // The chosen node's contents and its issues are two tabs, the issues tab saying how many there are.
        rightTabs.setFont(Ui.PLAIN);
        rightTabs.addTab(I18n.t("Contents"), center);
        rightTabs.addTab(I18n.t("Issues"), issuesPanel);
        JScrollPane treeScroll = new JScrollPane(tree);
        treeScroll.setBorder(null);
        treeScroll.getViewport().setBackground(Theme.BG);
        treeScroll.getVerticalScrollBar().setUnitIncrement(16);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, treeScroll, rightTabs);
        split.setDividerSize(1);
        split.setDividerLocation(291 + 23 * Ui.fontGrowth());   // 337 at 13px, as measured

        // The contents table's heading carries its layout menu.
        itemsTable.getTableHeader().addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { pop(e); }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { pop(e); }
            private void pop(java.awt.event.MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                osertsuite.ui.TableLayoutMenu.build(itemsTable).show(e.getComponent(), e.getX(), e.getY());
            }
        });

        // The filter bar spans the tree and the contents,
        // because one filter drives both; above it the view switch, and above
        // that the out-of-scope logging notice when the proxy has stopped
        // recording other sites.
        JPanel top = new JPanel(new BorderLayout());
        top.add(new OutOfScopeBanner(ctx), BorderLayout.NORTH);
        JPanel viewRow = new JPanel(new BorderLayout());
        viewRow.setBorder(Ui.pad(4, 4, 0, 4));
        viewRow.add(buildViewSwitch(), BorderLayout.WEST);
        JPanel stacked = new JPanel(new BorderLayout());
        stacked.add(viewRow, BorderLayout.NORTH);
        stacked.add(buildItemsFilterBar(), BorderLayout.CENTER);
        top.add(stacked, BorderLayout.CENTER);
        // In the crawl paths view, until a scan has crawled, the map and its filter give way to a note on how to fill it.
        filterRow = buildItemsFilterBarHolder(stacked);
        crawlPathsCards = new JPanel(new java.awt.CardLayout());
        crawlPathsCards.add(split, "map");
        JButton newScan = Ui.primaryButton(I18n.t("New scan"), I18n.t("Start a scan; its crawl fills this view"));
        newScan.addActionListener(e -> ctx.openScan(null));
        crawlPathsCards.add(osertsuite.ui.EmptyState.of(osertsuite.ui.EmptyState.art(), 26, I18n.t("Site map crawl paths view is empty"),
                I18n.t("This view lists what a scan's crawl requested, page by page. Run a scan to fill it."), 300, Theme.CONTENT,
                osertsuite.ui.EmptyState.learnMore(), newScan), "empty");
        JPanel page = new JPanel(new BorderLayout());
        page.add(top, BorderLayout.NORTH);
        page.add(crawlPathsCards, BorderLayout.CENTER);
        applyItemsFilter();
        return page;
    }

    private JComponent buildIssuesPanel() {
        DefaultMutableTreeNode iroot = new DefaultMutableTreeNode("Issues");
        issuesTreeModel = new DefaultTreeModel(iroot);
        issuesTree = new JTree(issuesTreeModel);
        issuesTree.setRootVisible(false);
        issuesTree.setShowsRootHandles(true);
        issuesTree.setFont(Ui.PLAIN);
        issuesTree.setRowHeight(18);
        // The same issue badge the lists use, so one finding looks the same
        // whether it is read from the tree or from a table.
        issuesTree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override public Component getTreeCellRendererComponent(JTree t, Object value,
                    boolean sel, boolean exp, boolean leaf, int row, boolean focus) {
                super.getTreeCellRendererComponent(t, value, sel, exp, leaf, row, focus);
                Issue.Severity sev = null;
                Issue.Confidence conf = Issue.Confidence.CERTAIN;
                if (value instanceof DefaultMutableTreeNode n) {
                    Object o = n.getUserObject();
                    if (o instanceof IssueType it) sev = it.severity();
                    else if (o instanceof Issue i) { sev = i.falsePositive() ? Issue.Severity.INFORMATION : i.severity(); conf = i.confidence(); }
                }
                setIcon(sev == null ? null : Ui.issueBadge(sev, conf));
                return this;
            }
        });

        issueAdvisory = osertsuite.ui.Advisory.pane();
        issueAdvisory.setEditable(false);
        issueReq = new MessageEditor(ctx, MessageEditor.REQUEST, false);
        issueResp = new MessageEditor(ctx, MessageEditor.RESPONSE, false);

        issuesTree.addTreeSelectionListener(e -> showIssue());
        osertsuite.ui.Advisory.clickable(issueAdvisory);
        issuesTree.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { pop(e); }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { pop(e); }
            private void pop(java.awt.event.MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                TreePath at = issuesTree.getPathForLocation(e.getX(), e.getY());
                if (at == null) return;
                if (!issuesTree.isPathSelected(at)) issuesTree.setSelectionPath(at);
                java.util.List<Issue> chosen = new ArrayList<>();
                TreePath[] sel = issuesTree.getSelectionPaths();
                if (sel != null) for (TreePath p : sel) collectIssues((DefaultMutableTreeNode) p.getLastPathComponent(), chosen);
                osertsuite.ui.IssueMenu.show(issuesTree, e.getX(), e.getY(), ctx, chosen);
            }
        });

        JPanel top = new JPanel(new BorderLayout());
        top.add(Ui.scroll(issuesTree), BorderLayout.CENTER);

        // One tabbed detail pane: Advisory, Request, Response, Path to issue, Log.
        JTabbedPane detailTabs = new JTabbedPane();
        // A narrow pane scrolls its tabs; it never stacks them over several rows.
        detailTabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        detailTabs.setFont(Ui.PLAIN);
        detailTabs.addTab(I18n.t("Advisory"), Ui.scroll(issueAdvisory));
        detailTabs.addTab(I18n.t("Request"), issueReq);
        detailTabs.addTab(I18n.t("Response"), issueResp);
        detailTabs.addTab(I18n.t("Path to issue"), buildPathToIssue());
        detailTabs.addTab(I18n.t("Log"), buildIssueLog());

        JSplitPane panel = new JSplitPane(JSplitPane.VERTICAL_SPLIT, top, detailTabs);
        panel.setDividerSize(1);
        Ui.balance(panel, 0.4);
        return panel;
    }

    /**
     * Issues for the selected node's host/path, grouped by type into a tree.
     * Each type expands to its distinct locations (path + parameter); the same
     * location never appears twice, matching how the site map dedups.
     */
    /**
     * Whether an issue belongs under a node of the site map: it is of the node's server and, for a node below the host, it
     * was found at an address under the node's. An issue is held once however many addresses it was found at (a header
     * that is missing site-wide, say, or a finding several scans raised), with the first address as its own and the rest
     * as its further locations: every one of them counts, not the first alone, or the issue would show only under the
     * address where it happened to be seen first.
     */
    static boolean issueUnder(Issue i, SiteMap.Node n) {
        if (i.service() == null || n.service == null) return false;
        if (!i.host().equalsIgnoreCase(n.service.host()) || i.service().port() != n.service.port() || i.service().secure() != n.service.secure()) return false;
        if (n.isHost) return true;
        String prefix = n.path == null ? "" : n.path;
        if (prefix.isEmpty()) return true;
        if (at(i.path(), n, prefix)) return true;
        for (String location : i.locations()) {
            // A location is written as its path, with the parameter after it in square brackets when there is one.
            int cut = location.indexOf(" [");
            if (at(cut < 0 ? location : location.substring(0, cut), n, prefix)) return true;
        }
        return false;
    }

    /** Whether an address belongs under a node: anything below a folder; a page's own address, with or without its query. */
    private static boolean at(String path, SiteMap.Node n, String prefix) {
        if (path == null) return false;
        if (n.folder) return path.startsWith(prefix.endsWith("/") ? prefix : prefix + "/") || path.equals(prefix);
        int q = path.indexOf('?');
        String bare = q < 0 ? path : path.substring(0, q);
        // A page that also stands for the folders below it in an older map (a node made before pages and folders were kept apart).
        return bare.equals(prefix) || (!n.children.isEmpty() && n.children.keySet().stream().anyMatch(k -> !k.startsWith("?")) && bare.startsWith(prefix + "/"));
    }

    private void refreshIssues() {
        if (issuesTreeModel == null) return;
        // type -> (locationKey -> issue), insertion-ordered and deduped by location.
        java.util.Map<String, java.util.LinkedHashMap<String, Issue>> grouped = new java.util.LinkedHashMap<>();
        // Which issues to show: everything when the root (a node with no service)
        // is selected or nothing is selected, otherwise the union of issues under
        // all the selected host/path nodes. Selecting all sites shows all issues.
        boolean showAll = selectedNodes == null || selectedNodes.isEmpty();
        if (!showAll) {
            for (SiteMap.Node n : selectedNodes) {
                if (n.service == null) { showAll = true; break; }
            }
        }
        java.util.List<Issue> list = new java.util.ArrayList<>();
        if (showAll) {
            list.addAll(ctx.issues());
        } else {
            for (Issue i : ctx.issues()) {
                for (SiteMap.Node n : selectedNodes) {
                    if (n.service == null || !issueUnder(i, n)) continue;
                    list.add(i);
                    break;
                }
            }
        }
        list.sort(java.util.Comparator.comparingInt(Issue::rank));
        for (Issue i : list) {
            String locKey = i.host() + "\u0000" + i.path() + "\u0000"
                    + (i.param() == null ? "" : i.param());
            grouped.computeIfAbsent(i.title(), k -> new java.util.LinkedHashMap<>())
                   .putIfAbsent(locKey, i);
        }
        int shown = 0;
        for (var g : grouped.values()) shown += g.size();
        int issuesTab = rightTabs.indexOfComponent(rightTabs.getComponentCount() > 1 ? rightTabs.getComponentAt(1) : null);
        if (issuesTab >= 0) rightTabs.setTitleAt(issuesTab, I18n.t("Issues ({0})", shown));
        DefaultMutableTreeNode root = (DefaultMutableTreeNode) issuesTreeModel.getRoot();
        root.removeAllChildren();
        for (var typeEntry : grouped.entrySet()) {
            java.util.Collection<Issue> locs = typeEntry.getValue().values();
            // The group's colour is its most severe location; because the list is
            // rank-sorted the first location is the most severe.
            Issue.Severity sev = locs.isEmpty() || locs.iterator().next().falsePositive()
                    ? Issue.Severity.INFORMATION : locs.iterator().next().severity();
            DefaultMutableTreeNode typeNode = new DefaultMutableTreeNode(
                    new IssueType(typeEntry.getKey(), locs.size(), sev));
            for (Issue i : locs) typeNode.add(new DefaultMutableTreeNode(i));
            root.add(typeNode);
        }
        // Remember what was selected so a newly arriving issue does not drag the
        // advisory away from whatever is being read.
        String previouslySelected = selectionKey(issuesTree.getSelectionPath());

        issuesTreeModel.reload();

        if (root.getChildCount() > 0) {
            TreePath restore = findByKey(root, previouslySelected);
            if (restore != null) {
                issuesTree.setSelectionPath(restore);
                issuesTree.scrollPathToVisible(restore);
            } else {
                // Select the first issue type so the advisory populates, but leave
                // it closed. The type node already shows everything the advisory
                // needs, so expanding it only to select a child is noise; the
                // locations are there when the tester wants them.
                DefaultMutableTreeNode type0 = (DefaultMutableTreeNode) root.getChildAt(0);
                issuesTree.setSelectionPath(new TreePath(type0.getPath()));
            }
        } else {
            issueAdvisory.setText("");
            issueReq.setMessage(null, new HttpMessage(new byte[0]));
            issueResp.setMessage(null, new HttpMessage(new byte[0]));
            if (pathToIssue != null) pathToIssue.setText("");
            if (issueLogModel != null) issueLogModel.show(null);
        }
    }

    /** Issue-type grouping node: title, a count of distinct locations, severity. */
    private record IssueType(String title, int count, Issue.Severity severity) {
        @Override public String toString() { return title + "  [" + count + "]"; }
    }

    /**
     * The issue a selected node should display.
     *
     * <p>Selecting a leaf shows that location. Selecting the type node shows its
     * first location rather than nothing, so clicking a finding's title is
     * enough to read it. Expanding to pick a specific location stays available
     * but is no longer required to see anything.
     */
    private static Issue issueFor(DefaultMutableTreeNode node) {
        if (node == null) return null;
        if (node.getUserObject() instanceof Issue i) return i;
        if (node.getUserObject() instanceof IssueType && node.getChildCount() > 0) {
            DefaultMutableTreeNode first = (DefaultMutableTreeNode) node.getChildAt(0);
            if (first.getUserObject() instanceof Issue i) return i;
        }
        return null;
    }

    /**
     * A stable identifier for a selected node, used to hold the selection
     * steady while the tree is rebuilt.
     */
    private static String selectionKey(TreePath path) {
        if (path == null) return null;
        Object last = path.getLastPathComponent();
        if (!(last instanceof DefaultMutableTreeNode tn)) return null;
        Object o = tn.getUserObject();
        if (o instanceof Issue i) return "issue\0" + i.dedupeKey();
        if (o instanceof IssueType t) return "type\0" + t.title();
        return null;
    }

    /** Find the rebuilt node matching a remembered selection, or null. */
    private static TreePath findByKey(DefaultMutableTreeNode root, String key) {
        if (key == null) return null;
        for (int t = 0; t < root.getChildCount(); t++) {
            DefaultMutableTreeNode typeNode = (DefaultMutableTreeNode) root.getChildAt(t);
            if (key.equals(selectionKey(new TreePath(typeNode.getPath())))) {
                return new TreePath(typeNode.getPath());
            }
            for (int c = 0; c < typeNode.getChildCount(); c++) {
                DefaultMutableTreeNode leaf = (DefaultMutableTreeNode) typeNode.getChildAt(c);
                if (key.equals(selectionKey(new TreePath(leaf.getPath())))) {
                    return new TreePath(leaf.getPath());
                }
            }
        }
        return null;
    }

    /** The findings a node of the issues tree stands for: itself, or every one under its type. */
    private static void collectIssues(DefaultMutableTreeNode tn, java.util.List<Issue> out) {
        if (tn.getUserObject() instanceof Issue i) { if (!out.contains(i)) out.add(i); return; }
        for (int c = 0; c < tn.getChildCount(); c++) collectIssues((DefaultMutableTreeNode) tn.getChildAt(c), out);
    }

    private void showIssue() {
        TreePath path = issuesTree.getSelectionPath();
        if (path == null) return;
        DefaultMutableTreeNode tn = (DefaultMutableTreeNode) path.getLastPathComponent();
        Issue i = issueFor(tn);
        if (i == null) return;
        issueAdvisory.setText(osertsuite.ui.Advisory.render(i));
        issueAdvisory.setCaretPosition(0);
        issueReq.setMessage(i.service(),
                i.request() == null ? new HttpMessage(new byte[0]) : i.request().copy());
        issueResp.setMessage(i.service(),
                i.response() == null ? new HttpMessage(new byte[0]) : i.response().copy(), i.request());
        // Auto-highlight the evidence (the matched text) in the request and
        // response, so the relevant part is obvious.
        osertsuite.ui.IssueMenu.markEvidence(i, issueReq, issueResp);
        if (pathToIssue != null) {
            pathToIssue.setText(i.request() == null
                    ? "No path available\n\nThis issue was detected passively. No altered requests were sent to find it, so there is no chain of requests to show."
                    : "The issue was detected in this request:\n\n" + i.request().startLine()
                      + "\n\nHost: " + (i.service() == null ? i.host() : i.service().url())
                      + (i.param() == null ? "" : "\nParameter: " + i.param()));
            pathToIssue.setCaretPosition(0);
        }
        if (issueLogModel != null) issueLogModel.show(i);
    }




    private JComponent buildScope() {
        // One section set 20px in from the page: help and gear in the gutter,
        // the heading, one sentence, then the editor.
        JButton gear = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.gear(21, Theme.TEXT), I18n.t("Scope settings"), null);
        gear.setBorder(null);
        gear.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            JMenuItem clear = new JMenuItem(I18n.t("Restore defaults"));
            clear.setFont(Ui.PLAIN);
            clear.addActionListener(a -> { ctx.scope().include().clear(); ctx.scope().exclude().clear(); ctx.scopeChanged(); });
            m.add(clear);
            m.show(gear, 0, gear.getHeight());
        });
        JPanel section = osertsuite.ui.Sections.section(I18n.t("Target scope"),
                I18n.t("The hosts and URLs that make up the target of your present work. "
              + "Tools throughout the suite act on what is set here."),
                gear, null, new ScopeEditor(ctx, ctx.scope()));
        section.setBorder(Ui.pad(28, 20, 20, 20));
        return osertsuite.ui.Sections.page(section);
    }

    /** Insert only newly-discovered nodes, preserving expansion and selection. */
    private void syncTree() {
        if (treeModel == null || tree == null) return;
        sync(siteMap.root());
        // With an invisible root, its children (hosts) only show once the root
        // path is expanded; expand it whenever new hosts appear.
        javax.swing.tree.TreeNode rootTn = (javax.swing.tree.TreeNode) treeModel.getRoot();
        tree.expandPath(new TreePath(rootTn));
        // Auto-select the first host so the panes populate when the tab is first viewed.
        if (tree.getSelectionPath() == null && tree.getRowCount() > 0) {
            tree.setSelectionRow(0);
        }
        refreshSelectedItems();
    }

    private void sync(SiteMap.Node sm) {
        DefaultMutableTreeNode tn = treeNodes.get(sm);
        if (tn == null) return;
        for (SiteMap.Node child : sm.children.values()) {
            DefaultMutableTreeNode childTn = treeNodes.get(child);
            boolean visible = nodeVisible(child);
            if (childTn == null) {
                if (!visible) continue;
                childTn = new DefaultMutableTreeNode(child);
                treeNodes.put(child, childTn);
                treeModel.insertNodeInto(childTn, tn, sortedPlace(tn, child));
            } else if (!visible) {
                // A new exchange can take a node out of view (a folder that is
                // now all not-found items, say); a later one can bring it back.
                treeModel.removeNodeFromParent(childTn);
                removeTreeNodes(child);
                continue;
            }
            sync(child);
        }
    }

    /** Where a node goes among those already under its parent in the tree: by name, as the site map lists them. */
    private static int sortedPlace(DefaultMutableTreeNode parent, SiteMap.Node child) {
        int at = 0;
        for (; at < parent.getChildCount(); at++) {
            Object o = ((DefaultMutableTreeNode) parent.getChildAt(at)).getUserObject();
            if (o instanceof SiteMap.Node n && treeOrder(n, child) > 0) break;
        }
        return at;
    }

    /** The order of two nodes under one parent: hosts by address, then names without regard to case, a page before a folder of the same name. */
    static int treeOrder(SiteMap.Node a, SiteMap.Node b) {
        String x = a.isHost && a.service != null ? a.service.url() : a.label, y = b.isHost && b.service != null ? b.service.url() : b.label;
        int c = x.compareToIgnoreCase(y);
        if (c != 0) return c;
        c = x.compareTo(y);
        if (c != 0) return c;
        return Boolean.compare(a.folder, b.folder);
    }

    private void removeTreeNodes(SiteMap.Node n) {
        treeNodes.remove(n);
        for (SiteMap.Node c : n.children.values()) removeTreeNodes(c);
    }

    /**
     * The site map filter bar: a clickable summary that opens the full filter
     * and full-text search, plus a quick URL search, matching the proxy history.
     */
    private JComponent buildItemsFilterBar() {
        itemsFilterButton = Ui.filterButton();
        itemsFilterButton.setText(I18n.t("Site map filter: {0}", itemsFilter.displaySummary()));
        itemsFilterButton.addActionListener(e -> {
            java.awt.Window owner = SwingUtilities.getWindowAncestor(itemsTable);
            new osertsuite.proxy.FilterDialog(owner, I18n.t("Site map filter"),
                    itemsFilter, true, TargetTool.this::applyItemsFilter).setVisible(true);
        });
        JButton help = Ui.helpButton(I18n.t("Site map"),
                I18n.t("The site map records every host, folder and request observed by the suite.") + "\n"
                + I18n.t("The filter above determines which items are shown in the tree and the contents table."));
        help.setIcon(osertsuite.ui.Glyphs.help(21, Theme.TEXT));
        help.setBorder(null);
        help.setVerticalAlignment(SwingConstants.TOP);
        JPanel bar = new JPanel(new BorderLayout(10, 0));
        bar.setOpaque(false);
        itemsFilterButton.setPreferredSize(new Dimension(itemsFilterButton.getPreferredSize().width, Ui.tall(22)));
        bar.add(itemsFilterButton, BorderLayout.CENTER);
        bar.add(help, BorderLayout.EAST);
        // 10px under the bar, then the hairline that closes the page's head.
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER), Ui.pad(5, 10, 10, 12)));
        return bar;
    }

    private void applyItemsFilter() {
        if (itemsModel == null) return;
        itemsModel.setFilter(itemsFilter::test);
        if (itemsFilterButton != null) itemsFilterButton.setText(I18n.t("Site map filter: {0}", itemsFilter.displaySummary()));
        rebuildTree();
    }

    /** The filter travels with the project. */
    @Override public java.io.Serializable saveState() {
        itemsFilter.pinScript(ctx.settings());
        return itemsFilter.copy();
    }

    @Override public void restoreState(java.io.Serializable state) {
        if (!(state instanceof osertsuite.proxy.HistoryFilter f)) return;
        f.scope = ctx.scope();
        if (!itemsFilter.copyFromProject(f, ctx.settings()))
            ctx.alert("target", "This project's site map filter is a script, which was not run because the project was not saved here. To run it, open the filter settings and click Apply.");
        SwingUtilities.invokeLater(this::applyItemsFilter);
    }

    /** Refresh the items table for the selected node without stealing selection. */
    private void refreshSelectedItems() {
        if (tree == null || itemsModel == null) return;
        if (selectedNodes == null || selectedNodes.isEmpty()) return;
        List<LogEntry> now = unionEntries(selectedNodes);
        if (itemsModel.holds(now)) {   // nothing new under the chosen nodes
            if (shownChanged) showItem();
            shownChanged = false;
            return;
        }
        int sel = itemsTable.getSelectedRow();
        LogEntry chosen = chosenItem();
        // While the rows are put back the table clears its selection and makes it again: the viewer is not emptied and
        // filled again for that, only shown afresh if the chosen item is another one afterwards. Done several times a
        // second while a scan runs, that redrawing of one unchanged message held the window.
        keepingChoice = true;
        try {
            itemsModel.setEntries(now);
            // The chosen item stays chosen where the sort puts it; if it has gone, the row in its place. Rows of the table as
            // drawn: the Contents search can hide some of the model's.
            if (!choose(chosen) && sel >= 0 && sel < itemsTable.getRowCount()) {
                itemsTable.setRowSelectionInterval(sel, sel);
            }
        } finally {
            keepingChoice = false;
        }
        if (chosenItem() != shownItem || shownChanged) showItem();
        shownChanged = false;
    }

    /** Set when the exchange the viewer shows came in again with the traffic, so it is shown afresh. */
    private boolean shownChanged;

    /** True while {@link #refreshSelectedItems} puts the rows back, when a passing change of selection is not shown. */
    private boolean keepingChoice;

    /** The item the request and response viewer shows. */
    private LogEntry shownItem;

    /** The right side: the chosen node's Contents, and its Issues with their count. */
    private final JTabbedPane rightTabs = new JTabbedPane();

    private final JPanel destinationLine = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    private final JLabel destinationUrl = Ui.label(I18n.t("Unknown")), pageTitle = Ui.label("");

    /** The crawl paths view's line above the contents: the chosen page's address and title. */
    private void showDestination() {
        destinationLine.setVisible(crawlPathsView);
        LogEntry e = selectedNode == null ? null : selectedNode.entry;
        destinationUrl.setText(e == null ? I18n.t("Unknown") : Untrusted.text(e.url()));
        String title = e == null ? "" : e.title();
        pageTitle.setText(title == null ? "" : Untrusted.text(title));
    }

    private void showTreeSelection() {
        TreePath[] paths = tree.getSelectionPaths();
        java.util.List<SiteMap.Node> before = selectedNodes;
        LogEntry chosen = chosenItem();
        selectedNodes = new java.util.ArrayList<>();
        if (paths != null) {
            for (TreePath p : paths) {
                DefaultMutableTreeNode tn = (DefaultMutableTreeNode) p.getLastPathComponent();
                if (tn.getUserObject() instanceof SiteMap.Node node) selectedNodes.add(node);
            }
        }
        selectedNode = selectedNodes.isEmpty() ? null : selectedNodes.get(selectedNodes.size() - 1);
        showDestination();
        itemsModel.setEntries(unionEntries(selectedNodes));
        // The same nodes again (the tree was refreshed by new traffic): the item the user chose stays chosen. Otherwise the
        // first row; the table's own count, not the model's, as the Contents search can hide every row of this node.
        boolean same = before != null && before.size() == selectedNodes.size() && before.containsAll(selectedNodes);
        if (!(same && choose(chosen)) && itemsTable.getRowCount() > 0) itemsTable.setRowSelectionInterval(0, 0);
        refreshIssues();
    }

    /** The item of the contents row that is chosen, or null. */
    private LogEntry chosenItem() {
        int row = itemsTable == null ? -1 : itemsTable.getSelectedRow();
        return row < 0 ? null : itemsModel.at(itemsTable.convertRowIndexToModel(row));
    }

    /**
     * Choose {@code e}'s row again, wherever the sort has put it now; false when it is not listed. The contents are sorted
     * by status code, so new traffic can come in above it: keeping the row's place would choose, and load, another item.
     */
    private boolean choose(LogEntry e) {
        if (e == null) return false;
        for (int m = 0; m < itemsModel.getRowCount(); m++) {
            if (itemsModel.at(m) != e) continue;
            int v = itemsTable.convertRowIndexToView(m);
            if (v < 0) return false;
            itemsTable.setRowSelectionInterval(v, v);
            return true;
        }
        return false;
    }

    /** Deduplicated union of the request entries under all the given nodes. */
    private java.util.List<LogEntry> unionEntries(java.util.List<SiteMap.Node> nodes) {
        java.util.LinkedHashMap<String, LogEntry> union = new java.util.LinkedHashMap<>();
        for (SiteMap.Node n : nodes) {
            for (LogEntry e : n.entries()) {
                // Read from what the entry keeps in memory: the request itself may be in the project file on disk.
                if (e.service() == null || !e.hasRequest()) continue;
                String k = e.service().url() + "|" + e.method() + " " + e.pathAndQuery();
                union.putIfAbsent(k, e);
            }
        }
        return new java.util.ArrayList<>(union.values());
    }

    private void showItem() {
        if (keepingChoice) return;
        int row = itemsTable.getSelectedRow();
        // A row as drawn: sorted or searched, the model holds it elsewhere.
        shownItem = row < 0 ? null : itemsModel.at(itemsTable.convertRowIndexToModel(row));
        pair.show(shownItem);
    }

    private void installTreeMenu() {
        tree.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e)  { maybe(e); }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { maybe(e); }
            private void maybe(java.awt.event.MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                TreePath p = tree.getPathForLocation(e.getX(), e.getY());
                if (p == null) return;
                // A right-click inside a selection of several keeps it: the menu then acts on all of them.
                if (!tree.isPathSelected(p)) tree.setSelectionPath(p);
                DefaultMutableTreeNode tn = (DefaultMutableTreeNode) p.getLastPathComponent();
                SiteMap.Node node = (SiteMap.Node) tn.getUserObject();
                java.util.List<SiteMap.Node> chosen = new ArrayList<>();
                TreePath[] sel = tree.getSelectionPaths();
                if (sel != null) for (TreePath sp : sel) {
                    Object o = ((DefaultMutableTreeNode) sp.getLastPathComponent()).getUserObject();
                    if (o instanceof SiteMap.Node n && n.service != null) chosen.add(n);
                }
                (chosen.size() > 1 ? buildManyMenu(chosen) : buildNodeMenu(node)).show(tree, e.getX(), e.getY());
            }
        });
    }

    /** The menu for several hosts, folders or items chosen together: each action covers all of them. */
    private JPopupMenu buildManyMenu(java.util.List<SiteMap.Node> nodes) {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem t = new JMenuItem(nodes.size() + " items selected");
        t.setEnabled(false);
        menu.add(t);
        menu.addSeparator();
        addItem(menu, "Add to scope", () -> {
            for (SiteMap.Node n : nodes) ctx.scope().includeUrl(n.service, n.path, n.isHost);
            ctx.scopeChanged();
        });
        addItem(menu, "Remove from scope", () -> {
            for (SiteMap.Node n : nodes) ctx.scope().removeUrl(n.service, n.path, n.isHost);
            ctx.scopeChanged();
        });
        menu.addSeparator();
        java.util.function.Predicate<Issue> under = i -> {
            for (SiteMap.Node n : nodes) if (n.service != null && issueUnder(i, n)) return true;
            return false;
        };
        addItem(menu, "Report issues", () -> {
            java.util.List<Issue> found = new java.util.ArrayList<>();
            for (Issue i : ctx.issues()) if (under.test(i)) found.add(i);
            osertsuite.report.Export.reportDialog(ctx.frame(), found, "osertsuite-report");
        });
        addItem(menu, "Delete issues", () -> ctx.removeIssuesWhere(under));
        menu.addSeparator();
        final java.util.List<LogEntry> ents = new java.util.ArrayList<>(), requested = new java.util.ArrayList<>();
        for (SiteMap.Node n : nodes) for (LogEntry e : n.entries()) if (!ents.contains(e)) {
            ents.add(e);
            if (!siteMap.isLinked(e) && e.request() != null) requested.add(e);
        }
        if (ctx.canScan()) {
            addItem(menu, "Passively scan selected items", () -> sendToScanner(requested, "passive")).setEnabled(!requested.isEmpty());
            addItem(menu, "Actively scan selected items", () -> sendToScanner(requested, null)).setEnabled(!requested.isEmpty());
            menu.addSeparator();
        }
        addItem(menu, "Delete selected items", () -> {
            boolean any = false;
            for (SiteMap.Node n : nodes) {
                java.util.List<LogEntry> gone = n.entries();
                if (n.entry != null) gone.add(n.entry);
                if (siteMap.remove(n)) { any = true; forget(gone); }
            }
            if (any) rebuildTree();
        });
        addItem(menu, "Copy URLs in selected items", () -> {
            StringBuilder sb = new StringBuilder();
            for (LogEntry e : ents) sb.append(e.url()).append('\n');
            osertsuite.ui.MessageActions.clip(sb.toString().trim());
        });
        addItem(menu, "Save selected items", () -> osertsuite.report.Export.saveItemsDialog(ctx.frame(), requested)).setEnabled(!requested.isEmpty());
        return menu;
    }

    private JPopupMenu buildNodeMenu(SiteMap.Node node) {
        JPopupMenu menu = new JPopupMenu();
        // The heading is the address in bold behind the host's padlock.
        String address = node.isHost ? node.service.url() + "/"
                : node.entry != null && node.children.isEmpty() ? node.entry.url() : node.path;
        JLabel t = new JLabel(Ui.truncate(address, 60));
        t.setFont(Ui.BOLD);
        t.setForeground(Theme.TAB_TEXT_ON);
        if (node.service != null) t.setIcon(SiteIcons.host(node.service.secure(), false));
        t.setIconTextGap(Ui.em(8));
        t.setBorder(Ui.pad(5, 10, 5, 14));
        menu.add(t);
        menu.addSeparator();
        // One item that reads as the opposite of the node's state:
        // a node already in scope offers to leave it.
        boolean inScope = node.service != null
                && ctx.scope().isInScope(node.service, node.isHost ? "/" : node.path);
        if (inScope) {
            addItem(menu, "Remove from scope", () -> {
                ctx.scope().removeUrl(node.service, node.path, node.isHost);
                ctx.scopeChanged();
            });
        } else {
            addItem(menu, "Add to scope", () -> {
                ctx.scope().includeUrl(node.service, node.path, node.isHost);
                ctx.scopeChanged();
            });
        }
        menu.addSeparator();
        final String word = node.isHost ? "host" : "branch";
        final String url = node.service == null ? null
                : node.isHost ? node.service.url() : node.service.url() + node.path;
        // What was really requested at or under this node: only that is ever sent to a scan.
        final java.util.List<LogEntry> ents = node.entries();
        final java.util.List<LogEntry> requested = new java.util.ArrayList<>();
        for (LogEntry e : ents) if (!siteMap.isLinked(e) && e.request() != null) requested.add(e);
        final LogEntry le = node.entry;
        final boolean single = le != null && node.children.isEmpty();

        javax.swing.tree.TreePath here = tree.getSelectionPath();
        if (here != null && tree.isExpanded(here)) addItem(menu, "Collapse branch", () -> tree.collapsePath(here));
        addItem(menu, "Expand branch", () -> expandBranch(node));
        addItem(menu, "Expand requested items", () -> expandRequested(node));
        menu.addSeparator();

        if (node.service != null) {
            final String host = node.service.host();
            addItem(menu, "Report issues", () -> {
                java.util.List<Issue> hostIssues = new java.util.ArrayList<>();
                for (Issue i : ctx.issues()) if (i.host().equalsIgnoreCase(host)) hostIssues.add(i);
                osertsuite.report.Export.reportDialog(ctx.frame(), hostIssues, "osertsuite-report-" + host);
            });
            addItem(menu, "Delete issues", () -> ctx.removeIssuesWhere(i -> i.host().equalsIgnoreCase(host)));
            menu.addSeparator();
        }

        // Scan opens the scan window on this address; the two beneath it work on what is already in the map.
        if (url != null && ctx.canScan()) {
            addItem(menu, "Scan", () -> ctx.openScan(url));
            JMenuItem passive = addItem(menu, single ? "Passively scan this item" : "Passively scan this " + word,
                    () -> sendToScanner(requested, "passive"));
            JMenuItem active = addItem(menu, single ? "Actively scan this item" : "Actively scan this " + word,
                    () -> sendToScanner(requested, null));
            passive.setEnabled(!requested.isEmpty());
            active.setEnabled(!requested.isEmpty());
            menu.addSeparator();
        }
        if (node.service != null) {
            // Locate: what else in the project points at this host, folder or page.
            JMenu locate = new JMenu(I18n.t("Locate"));
            locate.setFont(Ui.PLAIN);
            String where = node.service.url() + (node.isHost ? "/" : node.path);
            JMenuItem refs = new JMenuItem(I18n.t("References"));
            refs.setFont(Ui.PLAIN);
            refs.addActionListener(e -> osertsuite.locator.ReferencesWindow.open(tree, ctx, where));
            locate.add(refs);
            menu.add(locate);
        }

        if (single) {
            // One request: the send-to tools for an item.
            for (String tool : ctx.sinkNames()) {
                if (osertsuite.ui.Engagement.isEngagement(tool) || "scanner".equals(tool)) continue;
                final String to = tool; final LogEntry e = le;
                addItem(menu, I18n.t("Send to {0}", Ui.sentence(to)), () -> ctx.sendTo(to, e.service(),
                        e.request() == null ? null : e.request().copy(),
                        e.response() == null ? null : e.response().copy(), null, e.durationMillis()));
            }
            if (le.response() != null) {
                addItem(menu, "Show response in browser", () -> osertsuite.ui.MessageActions.openResponseInBrowser(
                        ctx.frame(), ctx, le.service(), le.request(), le.response()));
            }
            if (le.request() != null) {
                addItem(menu, "Request in browser",
                        () -> osertsuite.ui.MessageActions.openRequestInBrowser(ctx.frame(), le.service(), le.request()));
            }
            addItem(menu, "Record an issue", () -> osertsuite.ui.ManualIssue.record(ctx.frame(), ctx,
                    le.service(), le.request(), le.response()));
        }
        LogEntry rep = le != null ? le : ents.isEmpty() ? null : ents.get(0);
        JMenu extensions = osertsuite.ui.ExtensionMenus.menu(ctx,
                osertsuite.core.ExtensionHooks.MenuContext.ofItems("target", single ? java.util.List.of(le) : requested));
        if (extensions != null) menu.add(extensions);
        addEngagementSubmenu(menu, rep, single);
        menu.addSeparator();

        addItem(menu, "Delete item", () -> deleteNode(node));
        if (single) {
            addItem(menu, "Copy URL", () -> osertsuite.ui.MessageActions.clip(le.url()));
            if (le.request() != null) {
                addItem(menu, "Copy as curl command (bash)",
                        () -> osertsuite.ui.MessageActions.clip(osertsuite.ui.MessageActions.curl(le.service(), le.request())));
            }
            JMenuItem links = addItem(menu, "Copy links",
                    () -> osertsuite.ui.MessageActions.clip(osertsuite.ui.MessageActions.linksIn(le.response(), le.url())));
            links.setEnabled(le.response() != null);
            addItem(menu, "Save item", () -> osertsuite.report.Export.saveItemsDialog(ctx.frame(), java.util.List.of(le)));
        } else {
            JMenuItem urls = addItem(menu, "host".equals(word) ? "Copy URLs in this host" : "Copy URLs in this branch", () -> {
                StringBuilder sb = new StringBuilder();
                for (LogEntry e : ents) sb.append(e.url()).append('\n');
                osertsuite.ui.MessageActions.clip(sb.toString().trim());
            });
            JMenuItem links = addItem(menu, "host".equals(word) ? "Copy links in this host" : "Copy links in this branch", () -> {
                java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();
                for (LogEntry e : ents) if (e.response() != null) {
                    String t2 = osertsuite.ui.MessageActions.linksIn(e.response(), e.url());
                    if (!t2.isEmpty()) java.util.Collections.addAll(found, t2.split("\n"));
                }
                osertsuite.ui.MessageActions.clip(String.join("\n", found));
            });
            JMenuItem save = addItem(menu, "Save items", () -> osertsuite.report.Export.saveItemsDialog(ctx.frame(), requested));
            urls.setEnabled(!ents.isEmpty());
            links.setEnabled(!requested.isEmpty());
            save.setEnabled(!requested.isEmpty());
        }
        menu.addSeparator();

        siteMapTail(menu);
        withIcons(menu);
        return menu;
    }

    /** The marks beside a node menu's scope, delete, copy and save rows, as the history's menu has them. */
    static void withIcons(JPopupMenu menu) {
        for (java.awt.Component c : menu.getComponents()) {
            if (!(c instanceof JMenuItem mi) || c instanceof JMenu || mi.getText() == null) continue;
            Object k = mi.getClientProperty("osertsuite.menuKey");
            String t = k instanceof String s ? s : mi.getText();
            Icon icon = t.startsWith("Add to scope") || t.startsWith("Add selection to scope") ? Glyphs.plusRing(17, Theme.TEXT)
                    : t.startsWith("Remove from scope") ? Glyphs.minusRing(17, Theme.TEXT)
                    : t.startsWith("Delete item") || t.startsWith("Delete selected") ? Glyphs.trash(17, Theme.TEXT)
                    : t.startsWith("Copy ") ? Glyphs.copy(17, Theme.TEXT)
                    : t.startsWith("Save item") ? Glyphs.save(17, Theme.TEXT) : null;
            if (icon != null) mi.setIcon(icon);
        }
    }

    /** The right-click menu of the contents table's rows: a request's own menu, ending as the tree's does. */
    osertsuite.proxy.HistoryContextMenu contentsMenu;

    /** The site map's last items, under the tree's menu and under a contents row's: compare, view, a new window, the documentation. */
    private void siteMapTail(JPopupMenu menu) {
        addItem(menu, "Compare site maps", () -> CompareSiteMaps.open(ctx, siteMap));
        menu.addSeparator();

        // View: how the request and response below the table are laid out.
        JMenu view = new JMenu(I18n.t("View"));
        view.setFont(Ui.PLAIN);
        String[] modes = {"Left/right split", "Top/bottom split", "Tabs"};
        for (int i = 0; i < modes.length; i++) {
            final int mode = i;
            JMenuItem mi = new JMenuItem(I18n.t(modes[i]));
            mi.setFont(Ui.PLAIN);
            mi.addActionListener(e -> { if (pair != null) pair.setMode(mode); });
            view.add(mi);
        }
        menu.add(view);
        addItem(menu, "Show new site map window", this::newWindow);
        menu.addSeparator();
        addItem(menu, "Site map documentation", () -> osertsuite.ui.AboutDialog.open(osertsuite.ui.Unbuilt.DOCS_URL));
    }

    /** The deepest node that stands for exactly this item. */
    private static SiteMap.Node nodeOf(SiteMap.Node from, LogEntry le) {
        for (SiteMap.Node c : from.children.values()) {
            SiteMap.Node deeper = nodeOf(c, le);
            if (deeper != null) return deeper;
            if (c.entry == le) return c;
        }
        return null;
    }

    /** Hand what was requested under a node to the scanner as one task: looked at only ({@code "passive"}) or audited. */
    private void sendToScanner(java.util.List<LogEntry> requested, String how) {
        for (LogEntry e : requested) ctx.sendTo("scanner", e.service(), e.request().copy(), null, how);
    }

    /** Take a host, branch or item out of the site map. The proxy history keeps its record. */
    private void deleteNode(SiteMap.Node node) {
        java.util.List<LogEntry> gone = node.entries();
        if (node.entry != null) gone.add(node.entry);
        if (!siteMap.remove(node)) return;
        forget(gone);
        rebuildTree();
    }

    /** Mark deleted items so they stay out of the map when the project is opened again. */
    private void forget(java.util.List<LogEntry> gone) {
        for (LogEntry e : gone) {
            if (e.offSiteMap()) continue;
            e.setOffSiteMap(true);
            if (!"link".equals(e.tool())) ctx.store().updated(e);
        }
    }

    /** Open the branch only as far as there is something that was requested. */
    private void expandRequested(SiteMap.Node node) {
        DefaultMutableTreeNode tn = treeNodes.get(node);
        if (tn != null) expandRequested(new TreePath(tn.getPath()));
    }

    private boolean expandRequested(TreePath path) {
        DefaultMutableTreeNode tn = (DefaultMutableTreeNode) path.getLastPathComponent();
        SiteMap.Node n = (SiteMap.Node) tn.getUserObject();
        boolean any = n.entry != null && !siteMap.isLinked(n.entry);
        boolean under = false;
        for (int i = 0; i < tn.getChildCount(); i++) under |= expandRequested(path.pathByAddingChild(tn.getChildAt(i)));
        if (under) tree.expandPath(path);
        return any || under;
    }

    /** A second site map in its own window, kept up to date like the first and filtered on its own. */
    private void newWindow() {
        TargetTool other = new TargetTool();
        other.secondary = true;
        other.init(ctx);
        JFrame f = new JFrame(I18n.t("Site map"));
        f.setIconImages(osertsuite.ui.AppIcon.images());
        f.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        f.getContentPane().add(other.buildSiteMap());
        other.reloadSiteMap(ctx.store().all());
        f.setSize(1100, 700);
        f.setLocationRelativeTo(ctx.frame());
        f.setVisible(true);
    }

    /** True for a site map shown in its own window: it mirrors the first and reports nothing of its own. */
    private boolean secondary;

    /** Expand the whole subtree under the node the context menu was raised on. */
    private void expandBranch(SiteMap.Node node) {
        javax.swing.tree.TreePath sel = tree.getSelectionPath();
        if (sel != null) expandAll(sel);
    }

    private void expandAll(javax.swing.tree.TreePath path) {
        javax.swing.tree.TreeNode n = (javax.swing.tree.TreeNode) path.getLastPathComponent();
        for (int i = 0; i < n.getChildCount(); i++) {
            expandAll(path.pathByAddingChild(n.getChildAt(i)));
        }
        tree.expandPath(path);
    }

    /**
     * The engagement-tools submenu. {@code includeRequestTools} false drops the
     * tools that need a single specific request (a CSRF PoC), leaving the ones
     * that work from a path (content discovery), for a host or folder node.
     */
    private void addEngagementSubmenu(JPopupMenu menu, LogEntry le, boolean includeRequestTools) {
        if (le == null || le.request() == null) return;
        java.util.List<String> eng = new java.util.ArrayList<>();
        for (String tool : ctx.sinkNames()) {
            if (!osertsuite.ui.Engagement.isEngagement(tool)) continue;
            if (!includeRequestTools && osertsuite.ui.Engagement.needsRequest(tool)) continue;
            eng.add(tool);
        }
        if (eng.isEmpty()) return;
        JMenu sub = new JMenu(I18n.t("Engagement tools"));
        sub.setFont(Ui.PLAIN);
        for (String tool : eng) {
            final String to = tool; final LogEntry e = le;
            JMenuItem mi = new JMenuItem(osertsuite.ui.Engagement.label(to));
            mi.setFont(Ui.PLAIN);
            mi.addActionListener(ev -> ctx.sendTo(to, e.service(),
                    e.request() == null ? null : e.request().copy(),
                    e.response() == null ? null : e.response().copy(), null, e.durationMillis()));
            sub.add(mi);
        }
        menu.add(sub);
    }

    private JMenuItem addItem(JPopupMenu menu, String label, Runnable r) {
        String key = Ui.sentence(label);
        JMenuItem mi = new JMenuItem(I18n.t(key));
        mi.putClientProperty("osertsuite.menuKey", key);
        mi.setFont(Ui.PLAIN);
        mi.addActionListener(e -> r.run());
        menu.add(mi);
        return mi;
    }

    static class ItemsModel extends AbstractTableModel {
        private final String[] cols = {"Host", "Method", "URL", "Params", "Status code", "Length", "MIME type", "Title",
                "Notes", "Time requested"};

        /** Status codes in number order, an item with none (only linked to, not requested) after every one that has one. */
        static final java.util.Comparator<Object> STATUS_ORDER = (a, b) -> {
            boolean na = a == null || String.valueOf(a).isBlank(), nb = b == null || String.valueOf(b).isBlank();
            if (na || nb) return na == nb ? 0 : na ? 1 : -1;
            return osertsuite.ui.NumberSorter.NATURAL.compare(a, b);
        };
        private final java.text.SimpleDateFormat stamp = new java.text.SimpleDateFormat("HH:mm:ss d MMM yyyy");
        private List<LogEntry> all = new ArrayList<>();
        private List<LogEntry> entries = new ArrayList<>();
        private java.util.function.Predicate<LogEntry> filter = e -> true;

        void setEntries(List<LogEntry> e) { this.all = new ArrayList<>(e); reapply(); }

        /** Whether the rows were made from these very entries, in this order. */
        boolean holds(List<LogEntry> e) {
            if (e.size() != all.size()) return false;
            for (int i = 0; i < e.size(); i++) if (e.get(i) != all.get(i)) return false;
            return true;
        }

        void setFilter(java.util.function.Predicate<LogEntry> f) {
            this.filter = f == null ? e -> true : f;
            reapply();
        }

        private void reapply() {
            entries = new ArrayList<>();
            for (LogEntry e : all) if (filter.test(e)) entries.add(e);
            fireTableDataChanged();
        }

        LogEntry at(int r) { return (r >= 0 && r < entries.size()) ? entries.get(r) : null; }

        @Override public int getRowCount() { return entries.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) { return c == 3 ? Boolean.class : String.class; }

        @Override public Object getValueAt(int r, int c) {
            LogEntry e = entries.get(r);
            return switch (c) {
                case 0 -> e.service().url();
                case 1 -> e.request() == null || "link".equals(e.tool()) ? "" : e.request().method();
                case 2 -> e.pathAndQuery();
                case 3 -> e.request() != null && e.request().hasParameters();
                case 4 -> e.status() == 0 ? "" : String.valueOf(e.status());
                case 5 -> e.responseLen() == 0 ? "" : String.valueOf(e.responseLen());
                case 6 -> e.mimeType();
                case 7 -> e.title();
                case 8 -> e.notes() == null ? "" : e.notes();
                default -> e.time() == null || "link".equals(e.tool()) ? "" : stamp.format(e.time());
            };
        }
    }
}
