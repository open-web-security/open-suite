package osertsuite.target;

import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.awt.Component;

/**
 * The Target tab's Issues pane is the one place every finding shows, from the live audit and from every scan: an issue shows
 * under each address it was found at, not only the first.
 */
public final class TargetIssuesTest {

    private static Issue issue(String title, HttpService service, String path, String source) {
        Issue i = new Issue(title, Issue.Severity.LOW, Issue.Confidence.FIRM, service, path, "", "detail", "background", "remediation", null, null);
        i.setSource(source);
        return i;
    }

    private static SiteMap.Node node(HttpService service, String path) {
        SiteMap.Node n = new SiteMap.Node(path == null ? service.host() : path, path == null);
        n.service = service;
        // A path ending in a slash stands for a folder, as the site map makes one.
        boolean folder = path != null && path.length() > 1 && path.endsWith("/");
        n.folder = folder;
        n.path = path == null ? "" : folder ? path.substring(0, path.length() - 1) : path;
        return n;
    }

    private static String path(java.util.Random r, String[] parts) {
        StringBuilder b = new StringBuilder();
        for (int k = 1 + r.nextInt(4); k > 0; k--) {
            String part = parts[r.nextInt(parts.length)];
            if (part.startsWith("?")) { b.append(part); break; }
            b.append('/').append(part);
        }
        return b.toString();
    }

    /** Let what the window was handed, and what that in turn hands it, run. */
    private static void settle() throws Exception {
        for (int i = 0; i < 4; i++) { javax.swing.SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(150); }
    }

    /** The site map's row for a host, or null when it is not in view. */
    private static javax.swing.tree.DefaultMutableTreeNode hostRow(javax.swing.JTree tree, String host) {
        javax.swing.tree.DefaultMutableTreeNode root = (javax.swing.tree.DefaultMutableTreeNode) tree.getModel().getRoot();
        for (int i = 0; i < root.getChildCount(); i++) {
            javax.swing.tree.DefaultMutableTreeNode n = (javax.swing.tree.DefaultMutableTreeNode) root.getChildAt(i);
            if (n.getUserObject() instanceof SiteMap.Node sn && sn.service != null && sn.service.host().equals(host)) return n;
        }
        return null;
    }

    public void run() {
        Harness.suite("the Target tab's issues");

        Harness.test("the site map's answer to 'any finding under here?' from the findings' addresses is the same as asking each finding", () -> {
            java.util.Random r = new java.util.Random(5);
            String[] parts = {"a", "b", "api", "v1", "x.php", "?q=1", "?q=/x", "c d", ""};
            HttpService shop = HttpService.of("shop.test", 443, true), other = HttpService.of("shop.test", 80, false);
            for (int round = 0; round < 300; round++) {
                java.util.List<Issue> issues = new java.util.ArrayList<>();
                for (int k = r.nextInt(6); k > 0; k--) {
                    Issue i = issue("t" + k, r.nextInt(5) == 0 ? other : shop, path(r, parts), "Scan");
                    for (int m = r.nextInt(3); m > 0; m--) i.addLocation(path(r, parts), r.nextBoolean() ? "" : "p");
                    issues.add(i);
                }
                TargetTool.Addresses index = new TargetTool.Addresses(shop, issues);
                for (int k = 0; k < 20; k++) {
                    String p = r.nextInt(8) == 0 ? null : path(r, parts) + (r.nextInt(3) == 0 ? "/" : "");
                    SiteMap.Node n = node(shop, p);
                    boolean asked = false;
                    for (Issue i : issues) asked |= TargetTool.issueUnder(i, n);
                    Expect.equal(index.under(n), asked, "round " + round + ", " + (n.folder ? "folder " : "page ") + n.path + " over " + issues.stream().map(i -> i.service().port() + i.path() + i.locations()).toList());
                }
            }
        });

        Harness.test("an issue found at several addresses shows under each of them, not only where it was seen first", () -> {
            HttpService shop = HttpService.of("shop.test", 443, true);
            Issue header = issue("Content Security Policy (CSP) Header Not Set", shop, "/", "Live audit");
            header.addLocation("/api/v1/payments/search", "");
            header.addLocation("/account/settings", "theme");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, null)), "under the host");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, "/")), "under the address it was first seen at");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, "/api/v1/payments/search")), "under a later address");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, "/api/")), "under a folder above a later address");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, "/account/settings")), "under a later address that came with a parameter");
            Expect.isFalse(TargetTool.issueUnder(header, node(shop, "/other")), "not under an address it was never found at");
        });

        Harness.test("a not-found page the filter hides comes into view when a finding is raised there later", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                javax.swing.SwingUtilities.invokeAndWait(() -> { osertsuite.ui.Theme.install(); target.init(ctx); target.tabs(); });
                HttpService shop = HttpService.of("shop.test", 80, false);
                java.util.function.Consumer<String[]> visit = r -> {
                    osertsuite.core.LogEntry e = new osertsuite.core.LogEntry("proxy", shop, new osertsuite.core.HttpMessage(
                            ("GET " + r[0] + " HTTP/1.1\r\nHost: shop.test\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                    e.setResponse(new osertsuite.core.HttpMessage(("HTTP/1.1 " + r[1] + " X\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nhi").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                    ctx.store().add(e);
                    ctx.siteMapChanged(e);
                };
                java.util.function.Supplier<java.util.List<String>> shown = () -> {
                    java.util.List<String> out = new java.util.ArrayList<>();
                    try {
                        javax.swing.SwingUtilities.invokeAndWait(() -> { try {
                            java.lang.reflect.Field tf = TargetTool.class.getDeclaredField("tree");
                            tf.setAccessible(true);
                            javax.swing.tree.DefaultMutableTreeNode host = hostRow((javax.swing.JTree) tf.get(target), "shop.test");
                            for (int i = 0; i < host.getChildCount(); i++)
                                out.add(((SiteMap.Node) ((javax.swing.tree.DefaultMutableTreeNode) host.getChildAt(i)).getUserObject()).label);
                        } catch (ReflectiveOperationException x) { throw new RuntimeException(x); } });
                    } catch (Exception x) { throw new RuntimeException(x); }
                    return out;
                };
                ctx.addIssue(issue("Missing header", shop, "/", "Live audit"));
                visit.accept(new String[]{"/", "200"});
                visit.accept(new String[]{"/gone", "404"});
                settle();
                // Asked several times with no finding there: the page stays out of view.
                for (String p : new String[]{"/a", "/b", "/c"}) { visit.accept(new String[]{p, "200"}); settle(); }
                Expect.isFalse(shown.get().contains("gone"), "no finding there yet: the not-found page is hidden: " + shown.get());
                ctx.addIssue(issue("Backup file", shop, "/gone", "Scan 1"));
                visit.accept(new String[]{"/d", "200"});
                settle();
                Expect.isTrue(shown.get().contains("gone"), "with a finding there it is in view: " + shown.get());
            } catch (Exception x) { throw new RuntimeException(String.valueOf(x.getCause() == null ? x : x.getCause().getMessage()), x); }
        });

        Harness.test("with the default filter, a page it hides stays in the tree greyed; a not-found page goes", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                javax.swing.SwingUtilities.invokeAndWait(() -> { osertsuite.ui.Theme.install(); target.init(ctx); target.tabs(); });
                HttpService shop = HttpService.of("shop.test", 80, false);
                for (String[] r : new String[][]{{"/", "200"}, {"/account", "403"}, {"/gone", "404"}}) {
                    osertsuite.core.LogEntry e = new osertsuite.core.LogEntry("proxy", shop, new osertsuite.core.HttpMessage(
                            ("GET " + r[0] + " HTTP/1.1\r\nHost: shop.test\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                    e.setResponse(new osertsuite.core.HttpMessage(("HTTP/1.1 " + r[1] + " X\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nhi").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                    ctx.store().add(e);
                    ctx.siteMapChanged(e);
                }
                settle();
                java.util.List<String> shown = new java.util.ArrayList<>();
                javax.swing.SwingUtilities.invokeAndWait(() -> { try {
                    java.lang.reflect.Field tf = TargetTool.class.getDeclaredField("tree");
                    tf.setAccessible(true);
                    javax.swing.JTree tree = (javax.swing.JTree) tf.get(target);
                    javax.swing.tree.DefaultMutableTreeNode host = hostRow(tree, "shop.test");
                    for (int i = 0; i < host.getChildCount(); i++)
                        shown.add(((SiteMap.Node) ((javax.swing.tree.DefaultMutableTreeNode) host.getChildAt(i)).getUserObject()).label);
                } catch (ReflectiveOperationException x) { throw new RuntimeException(x); } });
                javax.swing.SwingUtilities.invokeAndWait(() -> { try {
                    java.lang.reflect.Field cp = TargetTool.class.getDeclaredField("crawlPathsView");
                    cp.setAccessible(true);
                    cp.setBoolean(target, true);
                    java.lang.reflect.Field tf = TargetTool.class.getDeclaredField("tree");
                    tf.setAccessible(true);
                    javax.swing.JTree tree = (javax.swing.JTree) tf.get(target);
                    javax.swing.tree.DefaultMutableTreeNode host = hostRow(tree, "shop.test");
                    javax.swing.tree.DefaultMutableTreeNode home = null;
                    for (int i = 0; i < host.getChildCount(); i++)
                        if ("/".equals(((SiteMap.Node) ((javax.swing.tree.DefaultMutableTreeNode) host.getChildAt(i)).getUserObject()).path)) home = (javax.swing.tree.DefaultMutableTreeNode) host.getChildAt(i);
                    tree.setSelectionPath(new javax.swing.tree.TreePath(home.getPath()));
                    java.lang.reflect.Field du = TargetTool.class.getDeclaredField("destinationUrl");
                    du.setAccessible(true);
                    java.lang.reflect.Field dl = TargetTool.class.getDeclaredField("destinationLine");
                    dl.setAccessible(true);
                    Expect.isTrue(((java.awt.Component) dl.get(target)).isVisible(), "the crawl paths view shows the destination line");
                    Expect.equal(((javax.swing.JLabel) du.get(target)).getText(), "http://shop.test/", "the chosen page's address");
                } catch (ReflectiveOperationException x) { throw new RuntimeException(x); } });
                javax.swing.SwingUtilities.invokeAndWait(() -> { try {
                    java.lang.reflect.Field rt = TargetTool.class.getDeclaredField("rightTabs");
                    rt.setAccessible(true);
                    javax.swing.JTabbedPane tabs = (javax.swing.JTabbedPane) rt.get(target);
                    Expect.equal(tabs.getTitleAt(0), "Contents", "the first tab");
                    Expect.isTrue(tabs.getTitleAt(1).startsWith("Issues ("), "the second tab counts the issues: " + tabs.getTitleAt(1));
                } catch (ReflectiveOperationException x) { throw new RuntimeException(x); } });
                Expect.isTrue(shown.contains("account"), "the 403 page stays in view: " + shown);
                Expect.isFalse(shown.contains("gone"), "the 404 page goes, as the filter hides not-found items: " + shown);
            } catch (Exception x) { throw new RuntimeException(String.valueOf(x.getCause() == null ? x : x.getCause().getMessage()), x); }
        });

        Harness.test("a host's menu offers Delete item and Locate, with marks beside scope, delete, copy and save", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                javax.swing.SwingUtilities.invokeAndWait(() -> { osertsuite.ui.Theme.install(); target.init(ctx); target.tabs(); });
                HttpService shop = HttpService.of("shop.test", 80, false);
                osertsuite.core.LogEntry e = new osertsuite.core.LogEntry("proxy", shop, new osertsuite.core.HttpMessage(
                        "GET /cart HTTP/1.1\r\nHost: shop.test\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                e.setResponse(new osertsuite.core.HttpMessage("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                ctx.store().add(e);
                ctx.siteMapChanged(e);
                settle();
                javax.swing.SwingUtilities.invokeAndWait(() -> { try {
                    java.lang.reflect.Field tf = TargetTool.class.getDeclaredField("tree");
                    tf.setAccessible(true);
                    javax.swing.JTree tree = (javax.swing.JTree) tf.get(target);
                    SiteMap.Node host = (SiteMap.Node) hostRow(tree, "shop.test").getUserObject();
                    java.lang.reflect.Method build = TargetTool.class.getDeclaredMethod("buildNodeMenu", SiteMap.Node.class);
                    build.setAccessible(true);
                    javax.swing.JPopupMenu menu = (javax.swing.JPopupMenu) build.invoke(target, host);
                    java.util.Map<String, javax.swing.JMenuItem> rows = new java.util.HashMap<>();
                    for (Component c : menu.getComponents()) if (c instanceof javax.swing.JMenuItem m) rows.put(m.getText(), m);
                    Expect.isTrue(rows.containsKey("Delete item") && !rows.containsKey("Delete host"), "Delete item: " + rows.keySet());
                    Expect.isTrue(rows.containsKey("Locate"), "Locate: " + rows.keySet());
                    for (String marked : new String[]{"Add to scope", "Delete item", "Save items"})
                        Expect.isTrue(rows.get(marked) != null && rows.get(marked).getIcon() != null, marked + " has its mark");
                } catch (ReflectiveOperationException x) { throw new RuntimeException(x); } });
            } catch (Exception x) { throw new RuntimeException(String.valueOf(x.getCause() == null ? x : x.getCause().getMessage()), x); }
        });

        Harness.test("an issue is of its own server: not another host's, another port's, or the same host over the other scheme", () -> {
            HttpService shop = HttpService.of("shop.test", 443, true);
            Issue one = issue("X", shop, "/a", "Scan 1");
            Expect.isFalse(TargetTool.issueUnder(one, node(HttpService.of("other.test", 443, true), null)), "another host");
            Expect.isFalse(TargetTool.issueUnder(one, node(HttpService.of("shop.test", 8443, true), null)), "another port");
            Expect.isFalse(TargetTool.issueUnder(one, node(HttpService.of("shop.test", 443, false), null)), "the other scheme");
            Expect.isTrue(TargetTool.issueUnder(one, node(HttpService.of("SHOP.test", 443, true), "/a")), "its own, whatever the case of the name");
        });

        Harness.test("a host whose every page the filter hides is still listed, and shows its findings when chosen", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                javax.swing.SwingUtilities.invokeAndWait(() -> { osertsuite.ui.Theme.install(); target.init(ctx); target.tabs(); });
                HttpService addons = HttpService.of("addons.test", 443, true);
                // Its only exchange is one the default filter hides: an error page. Told as the proxy tells it, off the window's thread.
                osertsuite.core.LogEntry e = new osertsuite.core.LogEntry("proxy", addons, new osertsuite.core.HttpMessage(
                        "GET /firefox/downloads HTTP/1.1\r\nHost: addons.test\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                e.setResponse(new osertsuite.core.HttpMessage("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                ctx.store().add(e);
                ctx.siteMapChanged(e);
                settle();
                java.lang.reflect.Field tf = TargetTool.class.getDeclaredField("tree");
                tf.setAccessible(true);
                javax.swing.JTree tree = (javax.swing.JTree) tf.get(target);
                boolean[] before = { false };
                javax.swing.SwingUtilities.invokeAndWait(() -> before[0] = hostRow(tree, "addons.test") != null);
                Expect.isTrue(before[0], "a host the traffic went to is listed even when the filter hides every page of it");
                ctx.addIssue(issue("Cross-Domain Misconfiguration", addons, "/firefox/downloads", "Live audit"));
                settle();
                int[] shown = { -1 };
                boolean[] after = { false };
                javax.swing.SwingUtilities.invokeAndWait(() -> { try {
                    javax.swing.tree.DefaultMutableTreeNode row = hostRow(tree, "addons.test");
                    after[0] = row != null;
                    if (row == null) return;
                    tree.setSelectionPath(new javax.swing.tree.TreePath(row.getPath()));
                    java.lang.reflect.Method refresh = TargetTool.class.getDeclaredMethod("refreshIssues");
                    refresh.setAccessible(true);
                    refresh.invoke(target);
                    java.lang.reflect.Field mf = TargetTool.class.getDeclaredField("issuesTreeModel");
                    mf.setAccessible(true);
                    shown[0] = ((javax.swing.tree.DefaultMutableTreeNode) ((javax.swing.tree.DefaultTreeModel) mf.get(target)).getRoot()).getChildCount();
                } catch (ReflectiveOperationException x) { throw new RuntimeException(x); } });
                Expect.isTrue(after[0], "with a finding, its host is in the site map");
                Expect.equal(shown[0], 1, "and chosen, it shows its finding");
            } catch (Exception x) { throw new RuntimeException(String.valueOf(x.getCause() == null ? x : x.getCause().getMessage()), x); }
        });

        Harness.test("the site map lists / as a page, keeps a page and a folder of one name apart, and sorts by name", () -> {
            SiteMap m = new SiteMap();
            HttpService shop = HttpService.of("shop.test", 80, false);
            for (String p : new String[] { "/search?q=x", "/products?cat=1", "/products/item?id=7", "/", "/Admin/", "/api/items", "/login" }) {
                m.add(new osertsuite.core.LogEntry("proxy", shop, new osertsuite.core.HttpMessage(("GET " + p + " HTTP/1.1\r\nHost: shop.test\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))));
            }
            SiteMap.Node host = m.root().children.values().iterator().next();
            Expect.isTrue(host.children.containsKey("/") && !host.children.get("/").folder, "/ is a page under the host");
            SiteMap.Node page = host.children.get("products"), folder = host.children.get("products/");
            Expect.isTrue(page != null && !page.folder && page.children.keySet().stream().allMatch(k -> k.startsWith("?")), "products the page, with its queries under it");
            Expect.isTrue(folder != null && folder.folder && folder.children.containsKey("item"), "products the folder, with item under it");
            Expect.isTrue(host.children.get("Admin/").folder, "a path ending in a slash is a folder");
            java.util.List<SiteMap.Node> kids = new java.util.ArrayList<>(host.children.values());
            kids.sort(TargetTool::treeOrder);
            java.util.List<String> names = new java.util.ArrayList<>();
            for (SiteMap.Node k : kids) names.add(k.label + (k.folder ? "/" : ""));
            Expect.equal(names, java.util.List.of("/", "Admin/", "api/", "login", "products", "products/", "search"), "by name, whatever the case, the page before the folder");
            // A finding at the page is under the page and not under the folder of the same name, and the other way round.
            Issue atPage = issue("X", shop, "/products?cat=1", "Live audit"), atItem = issue("Y", shop, "/products/item?id=7", "Live audit"), atRoot = issue("Z", shop, "/", "Live audit");
            Expect.isTrue(TargetTool.issueUnder(atPage, page) && !TargetTool.issueUnder(atPage, folder), "the page's finding");
            Expect.isTrue(TargetTool.issueUnder(atItem, folder) && !TargetTool.issueUnder(atItem, page), "the folder's finding");
            Expect.isTrue(TargetTool.issueUnder(atRoot, host.children.get("/")) && !TargetTool.issueUnder(atItem, host.children.get("/")), "/ has its own findings only");
        });

        Harness.test("the crawl paths view lists what a scan's crawl requested, not what was browsed, and is empty until a crawl", () -> {
            SiteMap m = new SiteMap();
            HttpService shop = HttpService.of("shop.test", 80, false);
            m.add(new osertsuite.core.LogEntry("proxy", shop, new osertsuite.core.HttpMessage("GET /browsed HTTP/1.1\r\nHost: shop.test\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))));
            Expect.isFalse(TargetTool.anyCrawled(m.root()), "browsing alone leaves it empty");
            m.add(new osertsuite.core.LogEntry("crawl", shop, new osertsuite.core.HttpMessage("GET /found?x=1 HTTP/1.1\r\nHost: shop.test\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))));
            Expect.isTrue(TargetTool.anyCrawled(m.root()), "a scan's crawl fills it");
            SiteMap.Node host = m.root().children.values().iterator().next();
            Expect.isFalse(host.children.get("browsed").crawled, "what was browsed is not a crawl path");
            Expect.isTrue(host.children.get("found").crawled, "what the crawl requested is");
        });

        Harness.test("the contents are sorted by status code at first, an item never requested after the rest", () -> {
            java.util.List<Object> codes = new java.util.ArrayList<>(java.util.List.of("302", "", "200", "500", "404", "200"));
            codes.sort(TargetTool.ItemsModel.STATUS_ORDER);
            Expect.equal(codes, java.util.List.of("200", "200", "302", "404", "500", ""), "numbers in order, the blank last");
            try {
                TargetTool target = new TargetTool();
                javax.swing.SwingUtilities.invokeAndWait(() -> { osertsuite.ui.Theme.install(); target.init(new SuiteContext()); target.tabs(); });
                java.lang.reflect.Field it = TargetTool.class.getDeclaredField("itemsTable");
                it.setAccessible(true);
                java.util.List<? extends javax.swing.RowSorter.SortKey> keys = ((javax.swing.JTable) it.get(target)).getRowSorter().getSortKeys();
                Expect.isTrue(!keys.isEmpty() && keys.get(0).getColumn() == TargetTool.STATUS_COLUMN && keys.get(0).getSortOrder() == javax.swing.SortOrder.ASCENDING,
                        "the table starts sorted by status code, low to high: " + keys);
            } catch (Exception x) { throw new RuntimeException(String.valueOf(x.getCause() == null ? x : x.getCause().getMessage()), x); }
        });

        Harness.test("a row of the site map's contents has the request's own menu, ending with the site map's items, and nothing else opens on the click", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                TargetTool target = new TargetTool();
                javax.swing.SwingUtilities.invokeAndWait(() -> { osertsuite.ui.Theme.install(); target.init(ctx); target.tabs(); });
                HttpService shop = HttpService.of("shop.test", 80, false);
                osertsuite.core.LogEntry e = new osertsuite.core.LogEntry("proxy", shop, new osertsuite.core.HttpMessage(
                        "GET /cart?id=1 HTTP/1.1\r\nHost: shop.test\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                e.setResponse(new osertsuite.core.HttpMessage("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nhi".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
                ctx.store().add(e);
                ctx.siteMapChanged(e);
                settle();
                java.util.List<String> items = new java.util.ArrayList<>();
                int[] own = { 0 };
                javax.swing.SwingUtilities.invokeAndWait(() -> { try {
                    java.lang.reflect.Field tf = TargetTool.class.getDeclaredField("tree");
                    tf.setAccessible(true);
                    javax.swing.JTree tree = (javax.swing.JTree) tf.get(target);
                    tree.setSelectionPath(new javax.swing.tree.TreePath(hostRow(tree, "shop.test").getPath()));
                    java.lang.reflect.Field it = TargetTool.class.getDeclaredField("itemsTable");
                    it.setAccessible(true);
                    javax.swing.JTable table = (javax.swing.JTable) it.get(target);
                    table.setRowSelectionInterval(0, 0);
                    for (Component c : target.contentsMenu.menuForSelection().getComponents()) if (c instanceof javax.swing.JMenuItem m) items.add(m.getText());
                    for (java.awt.event.MouseListener l : table.getMouseListeners()) if (l.getClass().getName().startsWith(TargetTool.class.getName())) own[0]++;
                } catch (ReflectiveOperationException x) { throw new RuntimeException(x); } });
                Expect.isTrue(items.contains("Save item") && items.contains("Copy URL") && items.contains("Highlight"), "the request's own items: " + items);
                Expect.isTrue(items.contains("Compare site maps") && items.contains("Site map documentation"), "ending as the site map's menu does: " + items);
                Expect.isFalse(items.contains("Add to site map") || items.contains("Proxy history documentation"), "not the history's last items");
                Expect.isFalse(items.contains("Expand branch"), "and not the tree's host menu");
                Expect.equal(own[0], 0, "no other handler of the site map's opens a second menu on the same click");
            } catch (Exception x) { throw new RuntimeException(String.valueOf(x.getCause() == null ? x : x.getCause().getMessage()), x); }
        });

        Harness.test("what the live audit and several scans find is one list, each finding kept once with everyone who found it", () -> {
            SuiteContext ctx = new SuiteContext();
            HttpService shop = HttpService.of("shop.test", 443, true);
            ctx.addIssue(issue("Cookie without Secure flag", shop, "/login", "Live audit"));
            ctx.addIssue(issue("Cookie without Secure flag", shop, "/login", "Scan 1"));
            ctx.addIssue(issue("Cross Site Scripting (Reflected)", shop, "/search", "Scan 2"));
            Expect.equal(ctx.issues().size(), 2, "two findings, the one raised twice kept once");
            Issue cookie = ctx.issues().get(0);
            Expect.isTrue(cookie.foundBy("Live audit") && cookie.foundBy("Scan 1"), "found by the live audit and by the scan");
            SiteMap.Node login = node(shop, "/login"), search = node(shop, "/search"), host = node(shop, null);
            int underLogin = 0, underSearch = 0, underHost = 0;
            for (Issue i : ctx.issues()) { if (TargetTool.issueUnder(i, login)) underLogin++; if (TargetTool.issueUnder(i, search)) underSearch++; if (TargetTool.issueUnder(i, host)) underHost++; }
            Expect.equal(underLogin, 1, "the live audit's finding shows under its address");
            Expect.equal(underSearch, 1, "the scan's under its own");
            Expect.equal(underHost, 2, "and both under the host");
        });
    }
}
