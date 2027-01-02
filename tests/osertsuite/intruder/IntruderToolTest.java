package osertsuite.intruder;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JCheckBox;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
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

/** The Intruder's tabs and menu: an attack started and repeated from its screens, and a configuration carried to another tab, a file or the library. */
public final class IntruderToolTest {

    /** An application that writes down what it is asked for. */
    static final class App implements AutoCloseable {
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());
        final List<String> hosts = Collections.synchronizedList(new ArrayList<>());
        private final HttpServer server;
        private final ExecutorService threads = Executors.newCachedThreadPool();

        App() throws java.io.IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(threads);
            server.createContext("/", e -> {
                asked.add(e.getRequestURI().toString());
                hosts.add(e.getRequestHeaders().getFirst("Host"));
                byte[] body = ("you asked for " + e.getRequestURI()).getBytes();
                e.getResponseHeaders().add("Set-Cookie", "seen=1; Path=/");
                e.sendResponseHeaders(e.getRequestURI().toString().contains("admin") ? 403 : 200, body.length);
                e.getResponseBody().write(body);
                e.close();
            });
            server.start();
        }

        HttpService service() { return new HttpService("127.0.0.1", server.getAddress().getPort(), false); }
        List<String> asked() { synchronized (asked) { List<String> out = new ArrayList<>(asked); Collections.sort(out); return out; } }
        @Override public void close() { server.stop(0); threads.shutdownNow(); }
    }

    private interface Visit { void to(SuiteContext ctx, IntruderTool tool, JTabbedPane tabs, App app, Path home) throws Exception; }

    private static void intruder(Visit visit) {
        String home = System.getProperty("user.home");
        try (App app = new App()) {
            Path dir = Files.createTempDirectory("ot-intruder").toRealPath();
            System.setProperty("user.home", dir.toString());
            SuiteContext ctx = new SuiteContext();
            ResultsWindow.live().clear();   // another suite's windows are not this one's attacks
            try {
                IntruderTool tool = new IntruderTool(ctx);
                tool.init(ctx);
                JTabbedPane tabs = Screen.onEdt(() -> Screen.first(tool.tabs()[0].component(), JTabbedPane.class));
                visit.to(ctx, tool, tabs, app, dir);
            } finally {
                Screen.onEdt(() -> { for (ResultsWindow w : ResultsWindow.live()) w.dispose(); ResultsWindow.live().clear(); return null; });
                System.setProperty("user.home", home);
                try (var all = Files.walk(dir)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
            }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Send a request with two marked values here, as another tool does, and set up a pitchfork attack on it: alice/one, admin/two. */
    private static Container pitchfork(SuiteContext ctx, JTabbedPane tabs, HttpService svc) {
        int before = Screen.onEdt(tabs::getTabCount);
        ctx.sendTo("intruder", svc, new HttpMessage(Bytes.bytes("GET /?user=\u00a7x\u00a7&pass=\u00a7y\u00a7 HTTP/1.1\r\nHost: elsewhere.test\r\n\r\n")), null, "login");
        Screen.await("the tab", () -> tabs.getTabCount() > before);
        Container tab = front(tabs);
        Screen.onEdt(() -> { Screen.first(tab, PositionsPanel.class).setAttackType(AttackType.PITCHFORK); return null; });
        fill(tab, 0, "alice", "admin");
        fill(tab, 1, "one", "two");
        return tab;
    }

    private static Container front(JTabbedPane tabs) { return (Container) Screen.onEdt(tabs::getSelectedComponent); }

    private static void fill(Container tab, int set, String... payloads) {
        PayloadSet s = Screen.onEdt(() -> Screen.first(tab, PayloadsPanel.class).activeSets().get(set));
        for (String p : payloads) {
            Screen.onEdt(() -> { Screen.first(s, JTextField.class).setText(p); return null; });
            Screen.press(s, "Add");
        }
    }

    /** What a tab would attack with: its type, and the payloads of each set. */
    private static String setUp(Container tab) {
        return Screen.onEdt(() -> {
            StringBuilder sb = new StringBuilder(Screen.first(tab, PositionsPanel.class).attackType().name());
            for (PayloadSet s : Screen.first(tab, PayloadsPanel.class).activeSets()) sb.append(' ').append(s.payloads(""));
            return sb.toString();
        });
    }

    private static final String BOTH = "PITCHFORK [alice, admin] [one, two]";

    /** An item of the Intruder menu, which is made afresh when it opens: the words of each menu on the way to it. */
    private static JMenuItem item(IntruderTool tool, String... way) {
        JMenu menu = tool.menus()[0];
        for (int i = 0; i < way.length; i++) {
            JMenuItem found = null;
            for (int k = 0; k < menu.getItemCount(); k++) if (menu.getItem(k) != null && way[i].equalsIgnoreCase(menu.getItem(k).getText())) found = menu.getItem(k);
            if (found == null) throw new AssertionError("no \"" + way[i] + "\" in the menu");
            if (i == way.length - 1) return found;
            menu = (JMenu) found;
        }
        throw new AssertionError();
    }

    private static void menu(IntruderTool tool, String... way) { Screen.onEdt(() -> { item(tool, way).doClick(0); return null; }); }

    private static void menuInDialog(IntruderTool tool, Consumer<Container> work, String... way) {
        Screen.inDialog(String.join(" > ", way), (Runnable) () -> item(tool, way).doClick(0), work);
    }

    private static void pick(Container picker, Path file, String press) {
        Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(1).setText(file.toString()); return null; });
        Screen.press(picker, press);
    }

    private static ResultsWindow attack(int nth) {
        Screen.await("attack " + nth, () -> ResultsWindow.live().size() == nth);
        ResultsWindow w = ResultsWindow.live().get(nth - 1);
        Screen.await("attack " + nth + " to finish", () -> Screen.text(w.getContentPane()).contains("Finished"));
        return w;
    }

    public void run() {
        Harness.suite("intruder tabs and menu");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("an attack started from a tab sends each pair of payloads, and Repeat sends the same again", () -> intruder((ctx, tool, tabs, app, home) -> {
            Container tab = pitchfork(ctx, tabs, app.service());
            Screen.press(Screen.onEdt(() -> Screen.first(tab, PositionsPanel.class)), "Start attack");
            ResultsWindow first = attack(1);
            List<String> pairs = List.of("/?user=admin&pass=two", "/?user=alice&pass=one", "/?user=x&pass=y");
            Expect.equal(app.asked(), pairs, "the request as it is, then the pairs");
            Expect.equal(new java.util.HashSet<>(app.hosts).toString(), "[127.0.0.1:" + app.service().port() + "]", "the Host header names the target");
            JTable table = Screen.first(first.getContentPane(), JTable.class);
            Expect.equal(table.getModel().getRowCount(), 3, "a result for each");
            app.asked.clear();
            Screen.onEdt(() -> { Screen.press(first.getContentPane(), "Attack"); Screen.choose("Repeat"); return null; });
            attack(2);
            Expect.equal(app.asked(), pairs, "the same again");
        }));

        Harness.test("payload processing rules go with an attack that is repeated, and with its configuration", () -> intruder((ctx, tool, tabs, app, home) -> {
            Container tab = pitchfork(ctx, tabs, app.service());
            PayloadProcessor rules = Screen.onEdt(() -> Screen.first(Screen.first(tab, PayloadsPanel.class).activeSets().get(0), PayloadProcessor.class));
            Screen.inDialog(rules, "Add", dialog -> {
                Screen.onEdt(() -> { Screen.first(dialog, javax.swing.JComboBox.class).setSelectedItem(PayloadProcessor.Kind.SUFFIX); return null; });
                Screen.onEdt(() -> { Screen.all(dialog, JTextField.class).stream().filter(JTextField::isShowing).findFirst().orElseThrow().setText("-shop"); return null; });
                Screen.press(dialog, "OK");
            });
            menu(tool, "Start attack");
            List<String> pairs = List.of("/?user=admin-shop&pass=two", "/?user=alice-shop&pass=one", "/?user=x&pass=y");
            ResultsWindow first = attack(1);
            Expect.equal(app.asked(), pairs, "the attack");
            app.asked.clear();
            Screen.onEdt(() -> { Screen.press(first.getContentPane(), "Attack"); Screen.choose("Repeat"); return null; });
            attack(2);
            Expect.equal(app.asked(), pairs, "repeated");
            menu(tool, "Copy attack config", "To a new tab");
            PayloadProcessor copied = Screen.onEdt(() -> Screen.first(Screen.first(front(tabs), PayloadsPanel.class).activeSets().get(0), PayloadProcessor.class));
            Expect.equal(Screen.onEdt(() -> copied.process("bob")), "bob-shop", "in another tab");
        }));

        Harness.test("what is wrong with an attack is said before anything is sent", () -> intruder((ctx, tool, tabs, app, home) -> {
            ctx.sendTo("intruder", app.service(), new HttpMessage(Bytes.bytes("GET /plain HTTP/1.1\r\nHost: a\r\n\r\n")), null, "plain");
            Screen.await("the tab", () -> tabs.getTitleAt(tabs.getSelectedIndex()).equals("plain"));
            for (String answer : new String[]{"back", "ignore"}) {
                menuInDialog(tool, notice -> Screen.onEdt(() -> {
                    List<javax.swing.JButton> buttons = Screen.all(notice, javax.swing.JButton.class);
                    javax.swing.JButton ignore = buttons.stream().filter(b -> b.getText() != null && b.getText().toLowerCase().contains("ignore")).findFirst().orElseThrow();
                    (answer.equals("ignore") ? ignore : buttons.stream().filter(b -> b != ignore && b.getText() != null && !b.getText().isBlank()).findFirst().orElseThrow()).doClick(0);
                    return null;
                }), "Start attack");
                if (answer.equals("back")) Expect.equal(ResultsWindow.live().size(), 0, "nothing is started");
            }
            attack(1);
            Expect.isTrue(new java.util.HashSet<>(app.asked()).equals(java.util.Set.of("/plain")), "started regardless: " + app.asked());
        }));

        Harness.test("Duplicate tab copies the whole attack: request, target, type, payloads and settings", () -> intruder((ctx, tool, tabs, app, home) -> {
            Container tab = pitchfork(ctx, tabs, app.service());
            Screen.onEdt(() -> { for (JCheckBox b : Screen.all(Screen.first(tab, OptionsPanel.class), JCheckBox.class)) if (b.isEnabled()) { b.doClick(0); break; } return null; });
            int before = Screen.onEdt(tabs::getTabCount);
            Screen.onEdt(() -> {
                Screen.button(tool.tabMenu(tab), "Duplicate tab").doClick(0);
                return null;
            });
            Expect.equal(Screen.onEdt(tabs::getTabCount), before + 1, "one more tab");
            Container copy = front(tabs);
            Expect.isTrue(copy != tab, "in front");
            Expect.equal(Screen.onEdt(() -> Screen.first(copy, PositionsPanel.class).markedText()), Screen.onEdt(() -> Screen.first(tab, PositionsPanel.class).markedText()), "the marked request");
            Expect.equal(Screen.onEdt(() -> Screen.first(copy, TargetPanel.class).text()), app.service().url(), "the target");
            Expect.equal(setUp(copy), BOTH, "type and payloads");
            Expect.equal(Screen.onEdt(() -> osertsuite.ui.FormState.capture(Screen.first(copy, OptionsPanel.class))),
                    Screen.onEdt(() -> osertsuite.ui.FormState.capture(Screen.first(tab, OptionsPanel.class))), "settings");
            Expect.isTrue(Screen.text(Screen.onEdt(() -> Screen.first(copy, PayloadsPanel.class))).contains("Request count:\n2\n"), "and the count of its requests");
            fill(copy, 0, "mallory");
            Expect.equal(setUp(tab), BOTH, "the first is not changed with the copy");
        }));

        Harness.test("tabs are closed from a tab's menu, never the last", () -> intruder((ctx, tool, tabs, app, home) -> {
            for (String name : new String[]{"a", "b", "c", "d"}) {
                ctx.sendTo("intruder", app.service(), new HttpMessage(Bytes.bytes("GET /" + name + " HTTP/1.1\r\n\r\n")), null, name);
                Screen.await("tab " + name, () -> tabs.getTitleAt(tabs.getSelectedIndex()).equals(name));
            }
            Expect.equal(names(tabs), List.of("1", "a", "b", "c", "d"), "the tabs");
            close(tool, tabs, "b", "Close tabs to the left");
            Expect.equal(names(tabs), List.of("b", "c", "d"), "left of b");
            close(tool, tabs, "c", "Close tabs to the right");
            Expect.equal(names(tabs), List.of("b", "c"), "right of c");
            close(tool, tabs, "c", "Close other tabs");
            Expect.equal(names(tabs), List.of("c"), "the others");
            Expect.isFalse(Screen.onEdt(() -> Screen.button(tool.tabMenu(tabs.getComponentAt(0)), "Close tab").isEnabled()), "the last one stays");
        }));

        Harness.test("a configuration goes to another tab, to a file and back, and to the library and back", () -> intruder((ctx, tool, tabs, app, home) -> {
            pitchfork(ctx, tabs, app.service());
            Path file = home.resolve("attack.properties");
            menuInDialog(tool, picker -> pick(picker, file, "Save"), "Save attack config", "To file");
            menuInDialog(tool, ask -> {
                Screen.onEdt(() -> { Screen.first(ask, JTextField.class).setText("logins"); return null; });
                Screen.press(ask, javax.swing.UIManager.getString("OptionPane.okButtonText"));
            }, "Save attack config", "To configuration library");
            Expect.equal(osertsuite.ui.LibraryDialog.names("intruder-attack"), List.of("logins"), "in the library");
            String marked = "GET /?a=\u00a71\u00a7&b=\u00a72\u00a7 HTTP/1.1\r\n\r\n";
            ctx.sendTo("intruder", app.service(), new HttpMessage(Bytes.bytes(marked)), null, "other");
            Screen.await("the other tab", () -> tabs.getTitleAt(tabs.getSelectedIndex()).equals("other"));
            Container other = front(tabs);
            Expect.equal(setUp(other), "SNIPER []", "as it starts");
            menuInDialog(tool, picker -> pick(picker, file, "Open"), "Load attack config", "From file");
            Expect.equal(setUp(other), BOTH, "from the file");
            Files.writeString(file, "");
            menuInDialog(tool, picker -> {
                pick(picker, file, "Open");
                Screen.press(Screen.dialogSaying("does not contain an attack configuration"), javax.swing.UIManager.getString("OptionPane.okButtonText"));
            }, "Load attack config", "From file");
            Expect.equal(setUp(other), BOTH, "an empty file changes nothing");
            Screen.onEdt(() -> { tabs.setSelectedIndex(1); return null; });
            fill(front(tabs), 0, "mallory");
            menu(tool, "Copy attack config", "To tab other");
            Expect.equal(setUp(other), "PITCHFORK [alice, admin, mallory] [one, two]", "from the tab in front");
        }));

        Harness.test("Send to Repeater sends the request without its markers", () -> intruder((ctx, tool, tabs, app, home) -> {
            pitchfork(ctx, tabs, app.service());
            String[] got = new String[1];
            ctx.registerSink("repeater", (svc, req, resp, cap) -> got[0] = svc.url() + " " + req.startLine());
            menu(tool, "Send to Repeater");
            Expect.equal(got[0], app.service().url() + " GET /?user=x&pass=y HTTP/1.1", "what arrives there");
        }));
    }

    private static List<String> names(JTabbedPane tabs) {
        return Screen.onEdt(() -> {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < tabs.getTabCount(); i++) if (!tabs.getTitleAt(i).equals("+")) out.add(tabs.getTitleAt(i));
            return out;
        });
    }

    private static void close(IntruderTool tool, JTabbedPane tabs, String tab, String how) {
        Screen.onEdt(() -> { Screen.button(tool.tabMenu(tabs.getComponentAt(tabs.indexOfTab(tab))), how).doClick(0); return null; });
    }
}
