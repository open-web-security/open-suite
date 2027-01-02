package osertsuite.repeater;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpMode;
import osertsuite.core.HttpService;
import osertsuite.core.RepeaterControl;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Repeater's tabs as a person works them: what a copy, a reopened tab and a project keep, sending them all, groups made and changed in their window, and a tab's history. */
public final class RepeaterToolTest {

    private static final class App implements AutoCloseable {
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());
        private final HttpServer server;
        private final ExecutorService threads = Executors.newCachedThreadPool();

        App() throws java.io.IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(threads);
            server.createContext("/", e -> {
                asked.add(e.getRequestURI().toString());
                byte[] body = ("answer to " + e.getRequestURI()).getBytes();
                e.sendResponseHeaders(200, body.length);
                e.getResponseBody().write(body);
                e.close();
            });
            server.start();
        }

        HttpService service() { return new HttpService("127.0.0.1", server.getAddress().getPort(), false); }
        List<String> asked() { synchronized (asked) { List<String> out = new ArrayList<>(asked); Collections.sort(out); return out; } }
        @Override public void close() { server.stop(0); threads.shutdownNow(); }
    }

    /** Repeater in a suite of its own, in a window, with its strip of tabs. */
    private record Repeater(SuiteContext ctx, RepeaterTool tool, JTabbedPane strip, javax.swing.JFrame window) {
        static Repeater make() {
            SuiteContext ctx = new SuiteContext();
            return Screen.onEdt(() -> {
                RepeaterTool tool = new RepeaterTool();
                tool.init(ctx);
                javax.swing.JFrame window = new javax.swing.JFrame();
                window.setContentPane((Container) tool.tabs()[0].component());
                window.setSize(1000, 600);
                window.setVisible(true);
                return new Repeater(ctx, tool, Screen.first(window.getContentPane(), JTabbedPane.class), window);
            });
        }

        void close() { Screen.onEdt(() -> { window.dispose(); return null; }); }

        List<RepeaterControl.TabInfo> tabs() { return Screen.onEdt(() -> ctx.repeaterControl().tabs()); }
        RepeaterControl.TabInfo front() { return tabs().stream().filter(RepeaterControl.TabInfo::selected).findFirst().orElseThrow(); }
        List<String> titles() { return tabs().stream().map(RepeaterControl.TabInfo::title).toList(); }

        /** Send a request here from another tool, and give back its tab. */
        Component open(HttpService svc, String path, String title) {
            ctx.sendTo("repeater", svc, request(path), null, title);
            Screen.await("the tab " + title, () -> front().title().equals(title));
            return Screen.onEdt(strip::getSelectedComponent);
        }

        void menu(Component tab, String item) {
            Screen.onEdt(() -> { Screen.button(tabMenu(tab), item).doClick(0); return null; });
        }

        /** The menu of a tab, or of a group's block. */
        JPopupMenu tabMenu(Component tab) { return tool.tabMenu(tab); }

        /** An item of the Repeater menu, by the words on the way to it. */
        JMenuItem item(String... way) {
            JMenu menu = tool.menus()[0];
            menu.getPopupMenu();
            for (javax.swing.event.MenuListener l : menu.getMenuListeners()) l.menuSelected(new javax.swing.event.MenuEvent(menu));
            for (int i = 0; ; i++) {
                JMenuItem found = null;
                for (int k = 0; k < menu.getItemCount(); k++) if (menu.getItem(k) != null && way[i].equalsIgnoreCase(menu.getItem(k).getText())) found = menu.getItem(k);
                if (found == null) throw new AssertionError("no \"" + way[i] + "\" in the menu");
                if (i == way.length - 1) return found;
                menu = (JMenu) found;
            }
        }
        void choose(String... way) { Screen.onEdt(() -> { item(way).doClick(0); return null; }); }
        boolean ticked(String... way) { return Screen.onEdt(() -> item(way).isSelected()); }

        /** Choose the HTTP version of the tab in front from its gear. */
        void version(Component tab, String words) {
            Screen.onEdt(() -> {   // all at once: a menu closes when its window is moved or loses the focus
                ((AbstractButton) Screen.tipped((Container) tab, "Repeater settings for this tab")).doClick(0);
                JPopupMenu m = Screen.menu();
                JMenu version = (JMenu) Screen.button(m, "HTTP version");
                javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath();
                Screen.button(version.getPopupMenu(), words).doClick(0);
                return null;
            });
        }
    }

    private static HttpMessage request(String path) { return new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")); }

    private interface Visit { void to(Repeater r, App app) throws Exception; }

    private static void repeater(Visit visit) {
        Repeater r = Repeater.make();
        try (App app = new App()) { visit.to(r, app); }
        catch (Exception e) { throw new RuntimeException(e); }
        finally { r.close(); }
    }

    private static String answer(RepeaterControl.TabInfo t) { return t.response() == null ? "" : t.response().bodyText(); }

    /** What is set for the tab in front alone: its HTTP version and two of its options. */
    private static String settings(Repeater r) {
        return r.front().mode() + (r.ticked("Update Content-Length") ? "" : ", length left alone") + (r.ticked("Follow redirections", "Always") ? ", follows redirections" : "");
    }

    private static final String SET = "HTTP/2, length left alone, follows redirections";

    /** Open a tab and give it settings of its own. */
    private static Component setUp(Repeater r, HttpService svc) {
        Component tab = r.open(svc, "/mine", "mine");
        r.version(tab, "HTTP/2");
        r.choose("Update Content-Length");
        r.choose("Follow redirections", "Always");
        Expect.equal(settings(r), SET, "as set");
        return tab;
    }

    public void run() {
        Harness.suite("repeater tabs at work");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a duplicate has the settings of the tab it was made from, and they are its own", () -> repeater((r, app) -> {
            Component tab = setUp(r, app.service());
            r.menu(tab, "Duplicate tab");
            Expect.equal(settings(r), SET, "the copy");
            Expect.equal(r.front().request().startLine(), "GET /mine HTTP/1.1", "its request");
            r.choose("Follow redirections", "Never");
            Screen.onEdt(() -> { r.strip().setSelectedComponent(tab); return null; });
            Expect.equal(settings(r), SET, "the first is as it was");
        }));

        Harness.test("a closed tab is reopened with its name and its settings", () -> repeater((r, app) -> {
            Component tab = setUp(r, app.service());
            r.open(app.service(), "/other", "other");
            r.menu(tab, "Close tab");
            Expect.equal(r.titles(), List.of("other"), "closed");
            r.choose("Reopen closed tab");
            Expect.equal(r.front().title(), "mine", "its name");
            Expect.equal(settings(r), SET, "its settings");
        }));

        Harness.test("a project keeps each tab's settings, but for one that is not trusted only the version", () -> repeater((r, app) -> {
            setUp(r, app.service());
            r.open(app.service(), "/plain", "plain");
            java.io.Serializable saved = Screen.onEdt(r.tool()::saveState);
            for (boolean trusted : new boolean[]{true, false}) reopened(saved, trusted, later -> {
                Expect.equal(later.titles(), List.of("mine", "plain"), "the tabs");
                Expect.equal(settings(later), "HTTP/1", "the second, with none of its own");
                Screen.onEdt(() -> { later.strip().setSelectedIndex(0); return null; });
                Expect.equal(settings(later), trusted ? SET : "HTTP/2", "the first, trusted: " + trusted);
            });
        }));

        Harness.test("values in a project that Repeater would not have written are left out, and the rest is opened", () -> repeater((r, app) -> {
            for (String t : new String[]{"one", "two", "three"}) r.open(app.service(), "/" + t, t);
            List<?> saved = (List<?>) Screen.onEdt(r.tool()::saveState);
            java.util.Map<Object, Object> bad = new java.util.HashMap<>();
            bad.put(RepeaterSettingsPanel.FOLLOW, 7);
            bad.put(RepeaterSettingsPanel.UPDATE_LENGTH, "perhaps");
            bad.put(RepeaterSettingsPanel.STREAM_TIMEOUT, "-1");
            bad.put(RepeaterSettingsPanel.UNPACK, "false");
            bad.put("proxy.port", "1");
            set(saved.get(1), "overrides", bad);
            set(saved.get(1), "mode", "HTTP_9");
            set(saved.get(2), "overrides", null);
            reopened((java.io.Serializable) saved, true, later -> {
                Expect.equal(later.titles(), List.of("one", "two", "three"), "every tab");
                Screen.onEdt(() -> { later.strip().setSelectedIndex(1); return null; });
                Expect.equal(settings(later), "HTTP/1", "the usual settings");
                Expect.isFalse(later.ticked("Unpack compressed responses"), "and the one that can be used");
            });
        }));

        Harness.test("a server that speaks HTTP/2 is sent it unless a version was chosen, even while the server is being asked", () -> repeater((r, app) -> {
            java.util.concurrent.CountDownLatch answer = new java.util.concurrent.CountDownLatch(1), asked = new java.util.concurrent.CountDownLatch(1);
            osertsuite.core.NetworkConfig.setHttp2Probe(svc -> {
                if (!svc.host().startsWith("slow.")) return true;
                asked.countDown();
                try { return answer.await(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { return false; }
            });
            try {
                r.open(new HttpService("fast.test", 443, true), "/", "fast");
                Screen.await("the version its server speaks", () -> r.front().mode() == HttpMode.HTTP_2);
                Component slow = r.open(new HttpService("slow.test", 443, true), "/", "slow");
                asked.await(10, java.util.concurrent.TimeUnit.SECONDS);
                r.version(slow, "HTTP/2");
                r.version(slow, "HTTP/1");
                answer.countDown();
                Screen.await("the question to be over", () -> Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("repeater-http2-default")));
                Expect.equal(r.front().mode(), HttpMode.HTTP_1, "as chosen");
            } finally { osertsuite.core.NetworkConfig.setHttp2Probe(null); }
        }));

        Harness.test("Send all in parallel sends each tab once, whatever its group's Send does, and asks nothing of an empty one", () -> repeater((r, app) -> {
            List<Component> made = new ArrayList<>();
            for (String p : new String[]{"/a", "/b", "/c", "/d"}) made.add(r.open(app.service(), p, p));
            Screen.onEdt(() -> {
                r.tool().createGroup("one", Color.RED, List.of(made.get(0), made.get(1))).mode = RepeaterTool.SendMode.SEQUENCE_SEPARATE;
                r.tool().createGroup("two", Color.BLUE, List.of(made.get(2), made.get(3))).mode = RepeaterTool.SendMode.PARALLEL;
                return null;
            });
            r.ctx().sendTo("repeater", new HttpService("", 80, false), new HttpMessage(new byte[0]), null, "empty");
            Screen.await("the empty tab", () -> r.front().title().equals("empty"));
            r.choose("Send all tabs in parallel");
            Screen.await("four answers", () -> r.tabs().stream().filter(t -> answer(t).startsWith("answer to /")).count() == 4);
            Thread.sleep(300);   // and no more after them
            Expect.equal(app.asked(), List.of("/a", "/b", "/c", "/d"), "what was sent");
        }));

        Harness.test("Send all in sequence sends the tabs in their order", () -> repeater((r, app) -> {
            for (String p : new String[]{"/1", "/2", "/3"}) r.open(app.service(), p, "tab " + p);
            r.choose("Send all tabs in sequence (separate connections)");
            Screen.await("three answers", () -> r.tabs().stream().filter(t -> answer(t).startsWith("answer to /")).count() == 3);
            Expect.equal(List.copyOf(app.asked), List.of("/1", "/2", "/3"), "one after another");
        }));

        Harness.test("a group is made in its window, changed there, and closed with its tabs, which are then let go", () -> repeater((r, app) -> {
            Component a = r.open(app.service(), "/a", "a"), b = r.open(app.service(), "/b", "b"), c = r.open(app.service(), "/c", "c");
            group(r, a, "New tab group", form -> {
                Expect.isTrue(box(form, "a").isSelected() && !box(form, "b").isSelected(), "the tab it was opened from is ticked");
                name(form, "Login");
                box(form, "b").doClick(0);
                Screen.press(form, "Create");
            });
            Expect.equal(groups(r), "a=Login b=Login c=null", "made");
            Component block = Screen.onEdt(() -> r.tool().groups().get(0).headerBody);
            group(r, c, "New tab group", form -> {
                name(form, "login");
                Screen.press(form, "Create");
                refused("There is already a tab group called");
            });
            Expect.equal(groups(r), "a=Login b=Login c=null", "a second of the same name is refused");
            edit(r, block, form -> {
                name(form, "Sign in");
                box(form, "a").doClick(0);
                box(form, "c").doClick(0);
                Screen.press(form, "Save");
            });
            Expect.equal(groups(r), "b=Sign in c=Sign in a=null", "changed, the tab that left standing after the group");
            edit(r, block, form -> { name(form, "never"); Screen.press(form, "Cancel"); });
            edit(r, block, form -> { for (String t : new String[]{"b", "c"}) box(form, t).doClick(0); Screen.press(form, "Save"); refused("Tick at least one tab"); });
            Expect.equal(groups(r), "b=Sign in c=Sign in a=null", "as it was");
            r.menu(block, "Collapse group");
            Expect.equal(r.titles(), List.of("b", "c", "a"), "folded away, and still there");
            r.menu(block, "Close group");
            Expect.equal(r.titles(), List.of("a"), "closed");
            Expect.isTrue(Screen.onEdt(() -> r.tool().groupOfTab(b) == null && r.tool().groupOfTab(c) == null && r.tool().groups().isEmpty()), "nothing holds on to its tabs");
            r.choose("Reopen closed tab");
            r.choose("Reopen closed tab");
            Expect.equal(r.titles(), List.of("a", "c", "b"), "the last closed first");
        }));

        Harness.test("Ungroup puts folded tabs back in the strip, and Close all leaves one empty tab", () -> repeater((r, app) -> {
            Component a = r.open(app.service(), "/a", "a"), b = r.open(app.service(), "/b", "b");
            RepeaterTool.TabGroup g = Screen.onEdt(() -> r.tool().createGroup("g", Color.RED, List.of(a, b)));
            r.open(app.service(), "/c", "c");
            r.menu(g.headerBody, "Collapse group");
            Expect.isTrue(Screen.onEdt(() -> r.strip().indexOfComponent(a)) < 0, "folded away");
            r.menu(g.headerBody, "Ungroup tabs");
            Expect.equal(groups(r), "a=null b=null c=null", "on their own, in their order");
            Expect.isTrue(Screen.onEdt(() -> r.strip().indexOfComponent(a)) >= 0, "and to be seen");
            Screen.onEdt(() -> { r.tool().createGroup("h", Color.RED, List.of(a)); r.tool().closeAllTabs(); return null; });
            Expect.isTrue(r.tabs().size() == 1 && r.front().request().raw().length == 0, "one, with nothing in it: " + r.titles());
        }));

        Harness.test("a tab's history is walked with its arrows and their lists, and saved to a file", () -> repeater((r, app) -> {
            Component tab = r.open(app.service(), "/1", "t");
            for (int i = 1; i <= 3; i++) {
                int id = r.front().id(), n = i;
                Screen.onEdt(() -> r.ctx().repeaterControl().edit(id, null, "GET /" + n + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", null, null));
                Screen.press((Container) tab, "Send");
                Screen.await("answer " + n, () -> answer(r.front()).equals("answer to /" + n));
            }
            Expect.equal(r.front().sends(), 3, "three sent");
            List<osertsuite.ui.SplitButton> arrows = Screen.onEdt(() -> Screen.all(tab, osertsuite.ui.SplitButton.class));
            Path file = Files.createTempFile("ot-history", ".txt").toRealPath();
            Files.delete(file);
            try {
                Screen.inDialog("Save entire history", (Runnable) () -> save(tab), picker -> {
                    Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(1).setText(file.toString()); return null; });
                    Screen.press(picker, "Save");
                });
                String all = Files.readString(file);
                Expect.isTrue(all.indexOf("GET /1 ") < all.indexOf("answer to /1") && all.indexOf("answer to /1") < all.indexOf("GET /2 ") && all.contains("answer to /3"), "each request, then its answer: " + all);
            } finally { Files.deleteIfExists(file); }
            Expect.equal(arrows.size(), 2, "back and forward");
            press(arrows.get(0), false);
            Expect.equal(r.front().request().startLine() + ", " + answer(r.front()), "GET /2 HTTP/1.1, answer to /2", "one back");
            press(arrows.get(1), false);
            Expect.equal(answer(r.front()), "answer to /3", "and forward");
            Screen.onEdt(() -> { press(arrows.get(0), true); Screen.choose("1. GET /1 HTTP/1.1"); return null; });
            Expect.equal(answer(r.front()), "answer to /1", "from the list, two back");
        }));
    }

    /** Open a saved state in another Repeater, as the project's own opening does. */
    private static void reopened(java.io.Serializable saved, boolean trusted, Consumer<Repeater> look) throws Exception {
        java.io.Serializable read = osertsuite.core.ProjectObjectFilter.copyForSnapshot(saved);
        Repeater later = Repeater.make();
        try {
            later.ctx().setProjectTrusted(trusted);
            Screen.onEdt(() -> { later.tool().restoreState(read); return null; });
            look.accept(later);
        } finally { later.close(); }
    }

    private static void set(Object row, String field, Object value) throws ReflectiveOperationException {
        java.lang.reflect.Field f = row.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(row, value);
    }

    private static void save(Component tab) {
        try {
            java.lang.reflect.Method m = tab.getClass().getDeclaredMethod("saveEntireHistory");
            m.setAccessible(true);
            m.invoke(tab);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    /** Press one of the history arrows, or the part of it that opens its list. */
    private static void press(osertsuite.ui.SplitButton arrow, boolean list) {
        Screen.onEdt(() -> { arrow.setSize(arrow.getPreferredSize()); return null; });
        Screen.mouse(arrow, list ? arrow.getWidth() - 3 : 4, arrow.getHeight() / 2, false);
    }

    private static void group(Repeater r, Component tab, String item, Consumer<Container> work) {
        Screen.inDialog(item, (Runnable) () -> {
            JMenu join = (JMenu) Screen.button(r.tabMenu(tab), "Add tab to group");
            Screen.button(join.getPopupMenu(), item).doClick(0);
        }, work);
    }

    private static void edit(Repeater r, Component block, Consumer<Container> work) {
        Screen.inDialog("Edit group", (Runnable) () -> Screen.button(r.tabMenu(block), "Edit group").doClick(0), work);
    }

    private static void refused(String words) { Screen.press(Screen.dialogSaying(words), javax.swing.UIManager.getString("OptionPane.okButtonText")); }
    private static JCheckBox box(Container form, String tab) { return Screen.all(form, JCheckBox.class).stream().filter(b -> b.getText().equalsIgnoreCase(tab)).findFirst().orElseThrow(); }
    private static void name(Container form, String words) { Screen.onEdt(() -> { Screen.first(form, JTextField.class).setText(words); return null; }); }

    /** Each tab and the group it is in, in order. */
    private static String groups(Repeater r) {
        StringBuilder sb = new StringBuilder();
        for (RepeaterControl.TabInfo t : r.tabs()) sb.append(t.title()).append('=').append(t.group()).append(' ');
        return sb.toString().trim();
    }
}
