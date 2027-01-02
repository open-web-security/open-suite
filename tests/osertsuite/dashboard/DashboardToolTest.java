package osertsuite.dashboard;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.core.ScanTask;
import osertsuite.core.SiteProgress;
import osertsuite.core.SuiteContext;
import osertsuite.engine.ZapEngine;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.Window;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The Dashboard worked as a person does: its tasks and their menus, a task in a window of its own, its issues, and starting scans. */
public final class DashboardToolTest {

    private static final String OK = UIManager.getString("OptionPane.okButtonText"), CANCEL = UIManager.getString("OptionPane.cancelButtonText");
    private static final HttpService SHOP = new HttpService("shop.test", 80, false), PAY = new HttpService("pay.test", 8443, true);

    private static DashboardTool latest;   // the one that is open
    private static final List<String> ENGINE_ASKED = new java.util.concurrent.CopyOnWriteArrayList<>();   // what its engine was asked for
    private static volatile boolean crawls;   // its engine takes a scan as far as the start of its crawl

    private interface Visit { void to(SuiteContext ctx, Container screen) throws Exception; }

    /** Show a Dashboard in a window, with an engine that starts and then refuses every scan. */
    private static void open(Visit visit) {
        HttpServer engine = null;
        JFrame[] frame = new JFrame[1];
        DashboardTool[] tool = new DashboardTool[1];
        try {
            engine = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            ENGINE_ASKED.clear();
            crawls = false;
            engine.createContext("/", x -> {
                String sent = new String(x.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                ENGINE_ASKED.add(java.net.URLDecoder.decode(x.getRequestURI().getRawPath() + "?" + (sent.isEmpty() ? x.getRequestURI().getRawQuery() : sent), java.nio.charset.StandardCharsets.UTF_8));
                byte[] b = (x.getRequestURI().getPath().contains("/view/version") ? "{\"version\":\"1\"}"
                        : crawls && !x.getRequestURI().getPath().contains("/spider/action/scan") ? "{\"Result\":\"OK\",\"contextId\":\"1\"}"
                        : "{\"code\":\"no\",\"message\":\"not today\"}").getBytes();
                x.sendResponseHeaders(200, b.length);
                x.getResponseBody().write(b);
                x.close();
            });
            engine.start();
            ZapEngine attached = ZapEngine.attach("http://127.0.0.1:" + engine.getAddress().getPort(), "");
            SuiteContext ctx = new SuiteContext();
            Screen.onEdt(() -> {
                tool[0] = new DashboardTool(() -> attached);
                latest = tool[0];
                tool[0].browserReady = again -> true;   // without one the suite offers to download it
                tool[0].init(ctx);
                frame[0] = new JFrame("Dashboard");
                frame[0].add(tool[0].tabs()[0].component());
                frame[0].setSize(1300, 850);
                frame[0].setVisible(true);
                return null;
            });
            visit.to(ctx, frame[0].getContentPane());
        } catch (Exception e) { throw new RuntimeException(e); }
        finally {
            Screen.closeMenu();
            Screen.onEdt(() -> {
                if (tool[0] != null) tool[0].shutdown();
                for (Window w : Window.getWindows()) if (w == frame[0] || w instanceof JFrame f && f.getTitle().matches("\\d+\\. .*")) w.dispose();
                return null;
            });
            if (engine != null) engine.stop(0);
        }
    }

    private static ScanTask scan(SuiteContext ctx, String title) {
        ScanTask t = new ScanTask(ScanTask.Type.AUDIT, title, "Audit - Balanced");
        t.setState(ScanTask.State.RUNNING);
        ctx.addTask(t);
        return t;
    }

    /** The card of the task of this title as it is now, or null: a card is made again whenever its task changes. */
    private static Container card(Container screen, String title) {
        for (Component c : Screen.all(screen, Component.class))
            if (c.getClass().getSimpleName().equals("TaskCard") && c.isShowing() && c.getWidth() > 0 && Screen.text(c).contains(title)) return (Container) c;
        return null;
    }

    private static void awaitCard(Container screen, String title, String says) {
        Screen.await("the card of " + title + " to say " + says, () -> { Container c = card(screen, title); return c != null && Screen.text(c).contains(says); });
    }

    /** Open a task's menu and choose from it, in one go: a window that opens or closes in between would close the menu. False when it is not there yet. */
    private static boolean chosen(Container screen, String title, String item) {
        Container c = card(screen, title);
        if (c != null) Screen.click(Screen.tipped(c, "Task actions"));
        // A click just after a menu closed is taken for the one that closed it, and a test is quicker than a hand.
        if (javax.swing.MenuSelectionManager.defaultManager().getSelectedPath().length == 0) return false;
        Screen.choose(item);
        return true;
    }

    private static void choose(Container screen, String title, String item) {
        Screen.await(item + " in the menu of " + title, () -> chosen(screen, title, item));
    }

    /** The same for what opens a dialog. */
    private static void inDialog(Container screen, String title, String item, java.util.function.Consumer<Container> work) {
        Screen.inDialog(item, (java.util.function.BooleanSupplier) () -> chosen(screen, title, item), work);
    }

    private static void select(Container screen, String title) { choose(screen, title, "View task details"); }

    private static JTable table(Container in, String... columns) {
        for (JTable t : Screen.all(in, JTable.class)) {
            List<String> has = new ArrayList<>();
            for (int c = 0; c < t.getColumnCount(); c++) has.add(t.getColumnName(c));
            if (has.containsAll(Arrays.asList(columns))) return t;
        }
        throw new AssertionError("no table with " + Arrays.toString(columns));
    }

    private static void cell(JTable t, int row, int column, boolean right) {
        Rectangle r = Screen.onEdt(() -> t.getCellRect(row, column, true));
        Screen.mouse(t, (int) r.getCenterX(), (int) r.getCenterY(), right);
    }

    private static Issue issue(String title, Issue.Severity severity, HttpService at, String source) {
        Issue i = new Issue(title, severity, Issue.Confidence.FIRM, at, "/p", "q", "detail of " + title, "", "",
                new HttpMessage(("GET /p HTTP/1.1\r\nHost: " + at.host() + "\r\n\r\n").getBytes()), new HttpMessage("HTTP/1.1 200 OK\r\n\r\n".getBytes()));
        i.setSource(source);
        return i;
    }

    private static List<String> column(JTable t, int c) {
        return Screen.onEdt(() -> {
            List<String> out = new ArrayList<>();
            for (int r = 0; r < t.getRowCount(); r++) out.add(String.valueOf(t.getValueAt(r, c)));
            java.util.Collections.sort(out);
            return out;
        });
    }

    private static boolean seen(Container screen, String words) {
        return Screen.onEdt(() -> {
            for (javax.swing.JLabel l : Screen.all(screen, javax.swing.JLabel.class)) if (l.isShowing() && String.valueOf(l.getText()).contains(words)) return true;
            return false;
        });
    }

    public void run() {
        Harness.suite("dashboard");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a task is paused, resumed, renamed and deleted from its menu", () -> open((ctx, screen) -> {
            ScanTask t = scan(ctx, "Audit of shop.test");
            choose(screen, "Audit of shop.test", "Pause task");
            Expect.equal(t.state(), ScanTask.State.PAUSED, "paused");
            awaitCard(screen, "Audit of shop.test", "Paused");
            choose(screen, "Audit of shop.test", "Resume task");
            Expect.equal(t.state(), ScanTask.State.RUNNING, "running again");
            for (String[] c : new String[][]{ {"  ", OK, "Audit of shop.test"}, {"Other", CANCEL, "Audit of shop.test"}, {" The shop ", OK, "The shop"} }) {
                inDialog(screen, t.title(), "Rename task", form -> {
                    Screen.onEdt(() -> { Screen.first(form, JTextField.class).setText(c[0]); return null; });
                    Screen.press(form, c[1]);
                });
                Expect.equal(t.title(), c[2], "after \"" + c[0] + "\" and " + c[1]);
            }
            for (String button : new String[]{CANCEL, OK}) {
                inDialog(screen, "The shop", "Delete", sure -> Screen.press(sure, button));
                Expect.equal(ctx.tasks().contains(t), button.equals(CANCEL), "listed after " + button);
                Expect.equal(t.cancelled(), button.equals(OK), "its scan is stopped after " + button);
            }
        }));

        Harness.test("a task that is finished offers neither pause nor resume", () -> open((ctx, screen) -> {
            ScanTask t = scan(ctx, "Audit of shop.test");
            t.setState(ScanTask.State.FINISHED);
            ctx.taskChanged(t);
            awaitCard(screen, "Audit of shop.test", "Audit finished");
            List<String> offered = new ArrayList<>();
            Screen.await("its menu", () -> {
                Container c = card(screen, "Audit of shop.test");
                if (c != null) Screen.click(Screen.tipped(c, "Task actions"));
                if (javax.swing.MenuSelectionManager.defaultManager().getSelectedPath().length == 0) return false;
                for (javax.swing.AbstractButton b : Screen.all(Screen.menu(), javax.swing.AbstractButton.class)) offered.add(b.getText());
                return true;
            });
            Expect.equal(offered, List.of("View task details", "Open in new window", "Rename task", "Settings", "Delete"), "what its menu offers");
            Screen.closeMenu();

            ScanTask ends = scan(ctx, "Audit of pay.test");   // it ends while its menu is open
            Screen.await("its menu", () -> {
                Container c = card(screen, "Audit of pay.test");
                if (c != null) Screen.click(Screen.tipped(c, "Task actions"));
                if (javax.swing.MenuSelectionManager.defaultManager().getSelectedPath().length == 0) return false;
                ends.setState(ScanTask.State.FINISHED);
                Screen.choose("Pause task");
                return true;
            });
            Expect.equal(ends.state(), ScanTask.State.FINISHED, "a task that has ended stays ended");
        }));

        Harness.test("pausing everything pauses the live tasks with the scans, and resuming brings them all back", () -> open((ctx, screen) -> {
            scan(ctx, "Audit of shop.test");
            ctx.pauseAllTasks();
            Screen.await("all to pause", () -> ctx.tasks().stream().allMatch(t -> t.state() == ScanTask.State.PAUSED));
            Expect.isFalse(osertsuite.target.PassiveCrawl.enabled(), "the passive crawl is off as well");
            ctx.resumeAllTasks();
            Screen.await("all to run", () -> ctx.tasks().stream().allMatch(t -> t.state() == ScanTask.State.RUNNING));
            Expect.isTrue(osertsuite.target.PassiveCrawl.enabled(), "and on again");
        }));

        Harness.test("a task opened in a window of its own leaves word of it on the Dashboard until it is attached again", () -> open((ctx, screen) -> {
            ScanTask t = scan(ctx, "Audit of shop.test"), other = scan(ctx, "Audit of pay.test");
            choose(screen, "Audit of shop.test", "Open in new window");
            Expect.isTrue(seen(screen, "Task is in detached view"), "at first");
            t.setNote("Paused: the site stopped answering");
            t.setState(ScanTask.State.PAUSED);
            ctx.taskChanged(t);
            awaitCard(screen, "Audit of shop.test", "stopped answering");   // the whole Dashboard is refreshed with the card
            Expect.isTrue(seen(screen, "Task is in detached view"), "and after the task has moved on");
            JFrame window = windowOf(t);
            // The window is painted whole, and what is painted is not one flat colour: the task's view is in it.
            java.awt.image.BufferedImage picture = Screen.onEdt(() -> {
                java.awt.Container c = window.getContentPane();
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(Math.max(1, c.getWidth()), Math.max(1, c.getHeight()), java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = img.createGraphics();
                try { c.paint(g); } finally { g.dispose(); }
                return img;
            });
            java.util.Set<Integer> colours = new java.util.HashSet<>();
            for (int y = 0; y < picture.getHeight(); y += 3) for (int x = 0; x < picture.getWidth(); x += 3) colours.add(picture.getRGB(x, y));
            Expect.isTrue(picture.getWidth() > 200 && picture.getHeight() > 100 && colours.size() > 3,
                    "the task's window paints its view: " + picture.getWidth() + "x" + picture.getHeight() + ", " + colours.size() + " colours");
            JTextField name = Screen.first(window.getContentPane(), JTextField.class);
            Screen.onEdt(() -> { name.setText("The shop"); name.postActionEvent(); return null; });
            Expect.equal(t.title() + " | " + window.getTitle(), "The shop | " + t.number + ". The shop", "renamed in its window");
            Screen.press(screen, "Re-attach tab");
            Expect.isFalse(window.isShowing(), "the window is gone");
            Expect.isFalse(seen(screen, "Task is in detached view"), "and so is the word of it");
            Expect.isTrue(Screen.first(screen, JTabbedPane.class).isShowing(), "the tabs are back");

            choose(screen, "The shop", "Open in new window");
            scan(ctx, "Audit of new.test");
            awaitCard(screen, "Audit of new.test", "new.test");
            Expect.isTrue(windowOf(t).isShowing() && seen(screen, "Task is in detached view"), "a scan that begins leaves the window as it is");
            JTextField search = Screen.all(screen, JTextField.class).stream().filter(JTextField::isShowing).findFirst().orElseThrow();
            Screen.onEdt(() -> { search.setText("pay"); return null; });
            Expect.isTrue(windowOf(t).isShowing(), "so does a search that leaves its card out");
            Screen.onEdt(() -> { search.setText(""); return null; });
            select(screen, "Audit of pay.test");
            Expect.isTrue(Screen.first(screen, JTabbedPane.class).isShowing(), "another task that is selected is shown on the Dashboard");
            choose(screen, "Audit of pay.test", "Open in new window");
            Expect.isTrue(windowOf(other).isShowing(), "and can have the window in its turn");
            JFrame last = windowOf(other);
            Screen.onEdt(() -> { ctx.removeTask(other); return null; });   // as opening another project does
            Screen.await("the window of a task that is gone to go too", () -> !last.isShowing());
            Expect.isTrue(Screen.first(screen, JTabbedPane.class).isShowing(), "and the tabs to be back");
        }));

        Harness.test("the live crawl stops and starts with its task, wherever that is paused", () -> open((ctx, screen) -> {
            ScanTask live = ctx.tasks().stream().filter(t -> t.title().startsWith("Live passive crawl")).findFirst().orElseThrow();
            choose(screen, live.title(), "Open in new window");
            Container window = windowOf(live).getContentPane();
            for (boolean on : new boolean[]{false, true}) {
                Screen.click(Screen.tipped(window, "Pause or resume the task"));
                Expect.equal(live.state(), on ? ScanTask.State.RUNNING : ScanTask.State.PAUSED, "the task");
                Expect.equal(osertsuite.target.PassiveCrawl.enabled(), on, "and the crawl itself");
            }
        }));

        Harness.test("a host scanned over http and https is two sites, and either can be shown alone", () -> open((ctx, screen) -> {
            ScanTask t = scan(ctx, "Crawl and audit of 2 sites");
            HttpService safe = new HttpService("shop.test", 443, true);
            for (HttpService s : new HttpService[]{SHOP, safe}) t.sites().add(s.url(), s.url() + "/");
            ctx.addIssue(issue("Plain", Issue.Severity.LOW, SHOP, "Scan " + t.number));
            ctx.addIssue(issue("Safe", Issue.Severity.LOW, safe, "Scan " + t.number));
            select(screen, "Crawl and audit of 2 sites");
            JTable sites = table(screen, "Site", "Locations");
            Screen.await("the sites and their issues", () -> sites.getRowCount() == 2
                    && "1".equals(String.valueOf(sites.getValueAt(0, 4))) && "1".equals(String.valueOf(sites.getValueAt(1, 4))));
            Expect.equal(column(sites, 0), List.of("http://shop.test", "https://shop.test"), "told apart");
            JTabbedPane tabs = Screen.first(screen, JTabbedPane.class);
            JTable list = table((Container) tabs.getComponentAt(tabs.indexOfTab("Issues")), "Severity", "Confidence");
            Expect.equal(Screen.onEdt(() -> treeOf(t)).size(), 2, "both are in the tree of what was found");
            JComboBox<?> box = Screen.all(screen, JComboBox.class).stream().filter(b -> b.isShowing() && b.getItemCount() == 3).findFirst().orElseThrow();
            for (int i = 1; i <= 2; i++) {
                int pick = i;
                Screen.onEdt(() -> { box.setSelectedIndex(pick); return null; });
                Expect.equal(column(list, 2), List.of(i == 1 ? "Plain" : "Safe"), "the issues at choice " + i);
            }
            // With every task deleted the list keeps its last rows, out of sight; pointing at one is harmless.
            Screen.onEdt(() -> { for (ScanTask each : ctx.tasks()) ctx.removeTask(each); return null; });
            Screen.await("the cards to go", () -> card(screen, "Crawl and audit of 2 sites") == null);
            Rectangle r = Screen.onEdt(() -> sites.getCellRect(0, 0, true));
            Screen.onEdt(() -> sites.getToolTipText(new java.awt.event.MouseEvent(sites, java.awt.event.MouseEvent.MOUSE_MOVED, 0, 0, (int) r.getCenterX(), (int) r.getCenterY(), 0, false)));
        }));

        for (String language : new String[]{"en", "zh_CN"}) {
            Harness.test("a finding clicked in the summary is opened in the Issues tab, in " + language, () -> in(language, () -> open((ctx, screen) -> {
                ScanTask t = scan(ctx, "Audit of shop.test");
                ctx.addIssue(issue("Weak cookie", Issue.Severity.LOW, SHOP, "Scan " + t.number));
                ctx.addIssue(issue("SQL injection", Issue.Severity.HIGH, SHOP, "Scan " + t.number));
                awaitCard(screen, "shop.test", "shop.test");
                Screen.onEdt(() -> { Screen.click(Screen.first(card(screen, "shop.test"), javax.swing.JTextArea.class)); return null; });
                JTabbedPane tabs = Screen.first(screen, JTabbedPane.class);
                JTable summary = Screen.onEdt(() -> Screen.all(tabs.getComponentAt(0), JTable.class).stream().filter(x -> x.isShowing() && x.getColumnCount() == 3).findFirst().orElseThrow());
                Screen.await("the findings", () -> summary.getRowCount() == 2);
                int row = "SQL injection".equals(Screen.onEdt(() -> String.valueOf(summary.getValueAt(0, 0)))) ? 0 : 1;
                cell(summary, row, 0, false);
                Expect.equal(tabs.getTitleAt(tabs.getSelectedIndex()), osertsuite.i18n.I18n.t("Issues"), "the tab in front");
                Expect.isTrue(Screen.text(tabs.getSelectedComponent()).contains("SQL injection"), "the finding that was clicked");
            })));
        }

        Harness.test("the issues are narrowed by severity, and a column that was hidden is brought back", () -> open((ctx, screen) -> {
            ctx.addIssue(issue("Weak cookie", Issue.Severity.LOW, SHOP, "Manual"));
            ctx.addIssue(issue("SQL injection", Issue.Severity.HIGH, PAY, "Manual"));
            JTabbedPane tabs = Screen.first(screen, JTabbedPane.class);
            select(screen, "Live audit from Proxy");
            Screen.onEdt(() -> { tabs.setSelectedIndex(tabs.indexOfTab("Issues")); return null; });
            Container issues = (Container) tabs.getSelectedComponent();
            JTable list = table(issues, "Severity", "Confidence");
            Screen.await("the issues", () -> list.getRowCount() == 2);
            Screen.onEdt(() -> { Screen.press(issues, "Filter"); Screen.press(Screen.menu(), "Low"); Screen.closeMenu(); return null; });
            Expect.equal(column(list, 2), List.of("SQL injection"), "without the low ones");
            Screen.onEdt(() -> { Screen.press(issues, "Filter"); Screen.press(Screen.menu(), "Low"); Screen.closeMenu(); return null; });
            Expect.equal(list.getRowCount(), 2, "with them again");
            javax.swing.JButton more = (javax.swing.JButton) Screen.tipped(issues, "More actions");
            Screen.onEdt(() -> { more.doClick(0); Screen.choose(list.getColumnName(4)); return null; });
            Expect.equal(Screen.onEdt(() -> list.getColumnModel().getColumn(4).getWidth() + list.getColumnModel().getColumn(4).getMaxWidth()), 0, "a column that is switched off takes no room");
            Screen.onEdt(() -> { more.doClick(0); Screen.choose("Restore default layout"); return null; });
            Expect.isTrue(Screen.onEdt(() -> list.getColumnModel().getColumn(4).getPreferredWidth()) > 0, "and has it back");
        }));

        Harness.test("a scan of two sites is narrowed to one, and a site is skipped", () -> open((ctx, screen) -> {
            ScanTask t = scan(ctx, "Crawl and audit of 2 sites");
            t.sites().add(SHOP.url(), SHOP.url() + "/");
            t.sites().add(PAY.url(), PAY.url() + "/");
            t.sites().set(SHOP.url(), SiteProgress.Status.CRAWLING);
            ctx.addIssue(issue("Weak cookie", Issue.Severity.LOW, SHOP, "Scan " + t.number));
            ctx.addIssue(issue("SQL injection", Issue.Severity.HIGH, PAY, "Scan " + t.number));
            select(screen, "Crawl and audit of 2 sites");
            JTable sites = table(screen, "Site", "Locations");
            Screen.await("the sites and their issues", () -> sites.getRowCount() == 2 && "1".equals(String.valueOf(sites.getValueAt(1, 4))));
            Expect.equal(column(sites, 0), List.of("pay.test:8443", "shop.test"), "each with its port when it is not the usual one");
            Screen.onEdt(() -> { cell(sites, 1, 0, true); Screen.choose("Show only pay.test:8443"); return null; });
            JTabbedPane tabs = Screen.first(screen, JTabbedPane.class);
            JTable list = table((Container) tabs.getComponentAt(tabs.indexOfTab("Issues")), "Severity", "Confidence");
            Expect.equal(column(list, 2), List.of("SQL injection"), "the issues at that site");
            JComboBox<?> box = Screen.all(screen, JComboBox.class).stream().filter(b -> b.isShowing() && "pay.test:8443".equals(b.getSelectedItem())).findFirst().orElseThrow();
            Screen.onEdt(() -> { box.setSelectedItem("shop.test"); return null; });
            Expect.equal(column(list, 2), List.of("Weak cookie"), "at the other");
            Screen.onEdt(() -> { cell(sites, 0, 0, true); Screen.choose("Show all sites"); return null; });
            Expect.equal(list.getRowCount(), 2, "at both");
            Screen.onEdt(() -> { cell(sites, 1, 0, true); Screen.choose("Skip pay.test:8443"); return null; });
            Expect.equal(t.sites().get(PAY.url()).status(), SiteProgress.Status.SKIPPED, "the site that had not begun is skipped");
        }));

        Harness.test("a scan is started for its sites once each, tells what stopped it, and can be run again with the same settings", () -> open((ctx, screen) -> {
            ctx.launchScan("http://shop.test:8081/app", true, "Lightweight", null, null);
            ScanTask t = started(ctx, 1).get(0);
            Expect.equal(t.title() + " | " + t.configuration() + " | " + t.scope(),
                    "Crawl and audit of shop.test:8081 | Crawl and audit - Lightweight | http://shop.test:8081", "what it says of itself");
            Screen.await("the engine's refusal", () -> t.state() == ScanTask.State.FINISHED);
            Expect.isTrue(String.join("\n", t.logLines()).contains("not today"), "why, in its log: " + t.logLines());
            choose(screen, t.number + ".", "Scan again");
            Expect.equal(started(ctx, 2).get(1).configuration(), t.configuration(), "the second run");
            inDialog(screen, t.number + ".", "Settings", form -> {
                Expect.isTrue(Screen.text(form).contains("Lightweight") && Screen.text(form).contains("Injection points:"), "its configuration: " + Screen.text(form));
                Screen.press(form, "Close");
            });
            Expect.isTrue(ctx.knowsScanConfiguration("Lightweight") && !ctx.knowsScanConfiguration("No such"), "the configurations it knows");
        }));

        Harness.test("requests sent to the scanner together are one task, and a passive one says it is", () -> open((ctx, screen) -> {
            for (String path : new String[]{"/a", "/b"})
                ctx.sendTo("scanner", SHOP, new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: shop.test\r\n\r\n").getBytes()), null, "active");
            ctx.sendTo("scanner", PAY, new HttpMessage("GET /c?x=1 HTTP/1.1\r\nHost: pay.test\r\n\r\n".getBytes()), null, "passive");
            List<String> titles = started(ctx, 2).stream().map(x -> x.title() + " | " + x.scope()).sorted().toList();
            Expect.equal(titles, List.of("Audit of 2 requests to shop.test | 2 requests", "Passive scan of pay.test/c | https://pay.test:8443/c?x=1"), "the tasks");
        }));

        Harness.test("a crawl starts from the address it was given, with its query", () -> open((ctx, screen) -> {
            crawls = true;
            for (String[] a : new String[][]{ {"http://shop.test/item?id=5&back=%2Fhome", "http://shop.test/item?id=5&back=%2Fhome"}, {"https://pay.test:8443?q=1#top", "https://pay.test:8443/?q=1"},
                    {"http://shop.test", "http://shop.test/"}, {"http://shop.test/a%20b/", "http://shop.test/a%20b/"} }) {
                ENGINE_ASKED.clear();
                Screen.onEdt(() -> { ctx.launchScan(a[0], false); return null; });
                for (String how : new String[]{"/JSON/core/action/accessUrl", "/JSON/spider/action/scan"}) Screen.await(how + " of " + a[1],
                        () -> ENGINE_ASKED.stream().anyMatch(q -> q.startsWith(how) && ("&" + q.substring(q.indexOf('?') + 1)).contains("&url=" + a[1]) && (a[1].contains("?") || !q.contains("url=" + a[1] + "?"))));
            }
        }));
    }

    /** The scans that were started, once there are this many: what is listed besides the two live tasks. */
    private static List<ScanTask> started(SuiteContext ctx, int many) {
        List<ScanTask> out = new ArrayList<>();
        Screen.await(many + " scans", () -> {
            out.clear();
            for (ScanTask t : ctx.tasks()) if (t.type() != ScanTask.Type.LIVE_PASSIVE) out.add(t);
            return out.size() >= many;
        });
        out.sort(java.util.Comparator.comparingInt(t -> t.number));
        return out;
    }

    /** The tree of the Live crawl view: a line for each site. */
    private static java.util.Map<?, ?> treeOf(ScanTask t) {
        try {
            java.lang.reflect.Method m = DashboardTool.class.getDeclaredMethod("siteTreeOf", ScanTask.class);
            m.setAccessible(true);
            return (java.util.Map<?, ?>) m.invoke(latest, t);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    private static JFrame windowOf(ScanTask t) {
        for (Window w : Window.getWindows()) if (w.isShowing() && w instanceof JFrame f && f.getTitle().startsWith(t.number + ". ")) return f;
        throw new AssertionError("no window for task " + t.number);
    }

    /** Do this with the suite in another language. */
    private static void in(String language, Runnable what) {
        String was = System.getProperty(osertsuite.i18n.I18n.PROP_KEY);
        System.setProperty(osertsuite.i18n.I18n.PROP_KEY, language);
        osertsuite.i18n.I18n.init();
        try { what.run(); }
        finally {
            if (was == null) System.clearProperty(osertsuite.i18n.I18n.PROP_KEY); else System.setProperty(osertsuite.i18n.I18n.PROP_KEY, was);
            osertsuite.i18n.I18n.init();
        }
    }
}
