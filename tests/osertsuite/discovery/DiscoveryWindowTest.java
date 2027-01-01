package osertsuite.discovery;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JCheckBox;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.Container;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** The content discovery window: what it asks the site for, what it lists, and how a run ends. */
public final class DiscoveryWindowTest {

    private static final int TARGET = 0, EXTENSIONS = 1, THREADS = 2, THROTTLE = 3;

    /** A site of a few pages. It lists what it was asked for, and can hold its answers back. */
    private static final class Site implements AutoCloseable {
        final HttpServer server;
        final List<String> asked = new CopyOnWriteArrayList<>();
        final Map<String, String> pages = Map.of("/shop/", "<a href='/linked'>x</a>", "/linked", "here", "/admin", "a", "/admin.bak", "b");
        volatile CountDownLatch gate = new CountDownLatch(0);

        Site() throws Exception {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "site"); t.setDaemon(true); return t; }));
            server.createContext("/", x -> {
                asked.add(x.getRequestURI().toString());
                try { gate.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { return; }
                byte[] b = pages.getOrDefault(x.getRequestURI().getPath(), "").getBytes();
                x.getResponseHeaders().set("Content-Type", "text/html");
                x.sendResponseHeaders(b.length == 0 ? 404 : 200, b.length == 0 ? -1 : b.length);
                if (b.length > 0) x.getResponseBody().write(b);
                x.close();
            });
            server.start();
        }

        String address() { return "127.0.0.1:" + server.getAddress().getPort(); }
        @Override public void close() { gate.countDown(); server.stop(0); }
    }

    private interface Visit { void to(Site site, SuiteContext ctx, Container screen, List<JTextField> fields, JTable found) throws Exception; }

    private static void open(Visit visit) {
        try (Site site = new Site()) {
            SuiteContext ctx = new SuiteContext();
            DiscoveryWindow w = Screen.onEdt(() -> new DiscoveryWindow(ctx, new HttpService("127.0.0.1", site.server.getAddress().getPort(), false)));
            try {
                Container screen = w.getContentPane();
                Screen.onEdt(() -> { Screen.first(screen, JTextArea.class).setText("admin\n# a remark\nmissing"); return null; });
                visit.to(site, ctx, screen, Screen.all(screen, JTextField.class), Screen.first(screen, JTable.class));
            } finally { Screen.onEdt(() -> { w.dispose(); return null; }); }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void type(JTextField field, String text) { Screen.onEdt(() -> { field.setText(text); return null; }); }

    private static List<String> paths(JTable found) {
        return Screen.onEdt(() -> {
            TreeSet<String> out = new TreeSet<>();
            for (int r = 0; r < found.getRowCount(); r++) out.add(found.getValueAt(r, 0) + " " + found.getValueAt(r, 1));
            return List.copyOf(out);
        });
    }

    public void run() {
        Harness.suite("content discovery window");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a run tries the words with each extension and, without following links, nothing else", () -> open((site, ctx, screen, fields, found) -> {
            Expect.equal(fields.get(TARGET).getText(), "http://" + site.address(), "opened for the chosen site");
            type(fields.get(EXTENSIONS), "bak, ,.old");
            Screen.onEdt(() -> { Screen.first(screen, JCheckBox.class).setSelected(false); return null; });
            Screen.press(screen, "start");
            Screen.await("the end of the run", () -> Screen.text(screen).contains("finished - 2 found"));
            Expect.equal(paths(found), List.of("/admin 200", "/admin.bak 200"), "what it found");
            Expect.equal(List.copyOf(new TreeSet<>(site.asked)), List.of("/admin", "/admin.bak", "/admin.old", "/missing", "/missing.bak", "/missing.old"), "what it asked for");
            Expect.equal(ctx.store().all().size(), 2, "the pages it found are in the history");
            Expect.isTrue(Screen.button(screen, "start").isEnabled() && !Screen.button(screen, "stop").isEnabled(), "another run can be started");
        }));

        Harness.test("following links begins at the path typed after the host, and the scheme can be left out", () -> open((site, ctx, screen, fields, found) -> {
            type(fields.get(TARGET), " " + site.address() + "/shop/ ");
            type(fields.get(EXTENSIONS), "");
            type(fields.get(THREADS), "many");       // not numbers: the usual ones are used
            type(fields.get(THROTTLE), "none");
            Screen.press(screen, "start");
            Screen.await("the end of the run", () -> Screen.text(screen).contains("finished"));
            Expect.equal(paths(found), List.of("/admin 200", "/linked 200", "/shop/ 200"), "the page it began at, and the one that links to");
        }));

        Harness.test("a target that is no address starts nothing and says so", () -> open((site, ctx, screen, fields, found) -> {
            for (String bad : List.of("", "http://", "   ")) {
                type(fields.get(TARGET), bad);
                Screen.press(screen, "start");
                Expect.isTrue(Screen.text(screen).contains("enter a valid target"), "for \"" + bad + "\"");
                Expect.isTrue(Screen.button(screen, "start").isEnabled(), "it can be put right and started");
            }
            Expect.equal(site.asked.size(), 0, "nothing was asked of the site");
        }));

        Harness.test("a run that is stopped lists nothing that arrives later, and the next one starts from an empty list", () -> open((site, ctx, screen, fields, found) -> {
            site.gate = new CountDownLatch(1);
            Screen.press(screen, "start");
            Screen.await("the first questions", () -> !site.asked.isEmpty());
            Screen.press(screen, "stop");
            Expect.isTrue(Screen.text(screen).contains("stopped"), "it says so");
            site.gate.countDown();
            Thread.sleep(200);
            Expect.equal(paths(found), List.of(), "late answers are not listed");
            Screen.press(screen, "start");
            Screen.await("the end of the second run", () -> Screen.text(screen).contains("finished"));
            Expect.isTrue(paths(found).contains("/admin 200"), "the second run is listed");
        }));
    }
}
