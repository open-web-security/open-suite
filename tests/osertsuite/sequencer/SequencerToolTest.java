package osertsuite.sequencer;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JComboBox;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Container;
import java.awt.Frame;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** The Sequencer's screens: a live capture takes the token from where it is told to, and ends when it is told to; loaded tokens are analysed. */
public final class SequencerToolTest {

    private static final String OK = UIManager.getString("OptionPane.okButtonText");
    private static final String START = "Start live capture", STOP = "Stop live capture";

    /** An application that gives a new token each time: 16 characters in a cookie, 8 in a form field, 12 in its text. */
    private static final class App implements AutoCloseable {
        final HttpServer server;
        final Map<String, AtomicInteger> asked = new ConcurrentHashMap<>();
        final CountDownLatch letGo = new CountDownLatch(1);   // what /slow waits for
        private final AtomicInteger n = new AtomicInteger();
        private final java.util.concurrent.ExecutorService threads = Executors.newCachedThreadPool();

        App() throws java.io.IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(threads);
            server.createContext("/", e -> {
                String path = e.getRequestURI().getPath();
                asked(path).incrementAndGet();
                if (path.equals("/slow")) try { letGo.await(); } catch (InterruptedException gone) { return; }
                int i = n.incrementAndGet();
                e.getResponseHeaders().add("Set-Cookie", "sid=" + String.format("%016x", i * 0x9E3779B97F4A7C15L) + "; Path=/");
                byte[] body = page(i).getBytes();
                e.sendResponseHeaders(200, body.length);
                e.getResponseBody().write(body);
                e.close();
            });
            server.start();
        }

        static String page(int i) {
            return "<form><input type=hidden name=csrf value=" + String.format("%08x", i * 0x9E3779B9) + "></form>nonce:" + String.format("%012x", i * 7919L) + ";";
        }

        AtomicInteger asked(String path) { return asked.computeIfAbsent(path, p -> new AtomicInteger()); }
        HttpService service() { return new HttpService("127.0.0.1", server.getAddress().getPort(), false); }

        @Override public void close() { letGo.countDown(); server.stop(0); threads.shutdownNow(); }
    }

    private interface Visit { void to(SequencerTool tool, SuiteContext ctx, Container capture, App app) throws Exception; }

    private static void capture(Visit visit) {
        try (App app = new App()) {
            SuiteContext ctx = new SuiteContext();
            SequencerTool tool = Screen.onEdt(() -> { SequencerTool t = new SequencerTool(); t.init(ctx); return t; });
            try { visit.to(tool, ctx, (Container) Screen.onEdt(() -> tool.tabs()[0].component()), app); }
            finally {
                tool.shutdown();
                Screen.onEdt(() -> { for (Frame f : analyses()) f.dispose(); return null; });
            }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Send a request here as another tool does, with the response it had there, and wait until it is the one selected. */
    private static void send(SuiteContext ctx, Container screen, HttpService svc, String path, String response) {
        int before = Screen.onEdt(() -> Screen.first(screen, JTable.class).getRowCount());
        ctx.sendTo("sequencer", svc, new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")),
                response == null ? null : new HttpMessage(Bytes.bytes(response)), null);
        Screen.await(path + " to be listed", () -> Screen.first(screen, JTable.class).getRowCount() == before + 1);
    }

    private static String response() { return "HTTP/1.1 200 OK\r\nSet-Cookie: sid=0011223344556677; Path=/\r\n\r\n" + App.page(1); }

    private static List<Frame> analyses() {
        List<Frame> out = new ArrayList<>();
        for (Frame f : Frame.getFrames()) if (f.isDisplayable() && f.getTitle().startsWith("sequencer [")) out.add(f);
        return out;
    }

    private static String analysis() { return Screen.text(Screen.onEdt(() -> analyses().get(analyses().size() - 1))); }

    private static int tokens(Container screen) {
        var m = java.util.regex.Pattern.compile("\\((\\d+) tokens\\)").matcher(Screen.text(screen));
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** Capture some tokens, stop, and expect them all to have been analysed, each of this length. */
    private static void captured(Container screen, int length, String from) {
        Screen.press(screen, START);
        Screen.await("tokens from " + from, () -> tokens(screen) >= 25);
        Screen.press(screen, STOP);
        int all = tokens(screen);
        Screen.await("all " + all + " tokens from " + from + " to be analysed", () -> analysis().contains("tokens analysed : " + all + "\n"));
        String said = analysis();
        Expect.isTrue(said.contains("shortest token  : " + length + "\n") && said.contains("longest token   : " + length + "\n"),
                "the token is the " + from + ", " + length + " characters: " + said.lines().filter(l -> l.contains("token ")).toList());
        Screen.onEdt(() -> { for (Frame f : analyses()) f.dispose(); return null; });
    }

    public void run() {
        Harness.suite("sequencer screens");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a capture takes the cookie, the form field or the marked place, whichever is chosen", () -> capture((tool, ctx, screen, app) -> {
            send(ctx, screen, app.service(), "/login", response());
            Screen.press(screen, "Cookie:");
            captured(screen, 16, "cookie");
            Screen.press(screen, "Form field:");
            captured(screen, 8, "form field");
            Screen.press(screen, "Custom location:");
            Screen.inDialog(screen, "Configure", form -> {
                Screen.onEdt(() -> {
                    Screen.all(form, JTextField.class).get(0).setText("nonce:");
                    Screen.all(form, JTextField.class).get(1).setText(";");
                    return null;
                });
                Screen.press(form, OK);
            });
            captured(screen, 12, "marked place");
        }));

        Harness.test("the place that was chosen is kept for every request that has it, and only for those", () -> capture((tool, ctx, screen, app) -> {
            for (String place : new String[]{"Cookie:", "Form field:"}) {
                send(ctx, screen, app.service(), "/login", response());
                Screen.press(screen, place);
                send(ctx, screen, app.service(), "/plain", "HTTP/1.1 200 OK\r\n\r\nhello");
                Expect.isFalse(Screen.button(screen, place).isEnabled(), place + " is not in this one");
                Expect.isTrue(Screen.button(screen, "Custom location:").isSelected(), "so the place is the one to be marked");
                send(ctx, screen, app.service(), "/none", null);
                Expect.isTrue(Screen.button(screen, "Custom location:").isSelected(), "nor in one with no response");
                Screen.onEdt(() -> { Screen.first(screen, JTable.class).setRowSelectionInterval(0, 0); return null; });
                Expect.isTrue(Screen.button(screen, place).isSelected(), place + " again, back at the first");
                Screen.press(screen, "Clear");
                send(ctx, screen, app.service(), "/login", response());
                Expect.isTrue(Screen.button(screen, place).isSelected(), place + " again, for the same request sent anew");
                Screen.press(screen, "Clear");
            }
        }));

        Harness.test("of two fields with one name the one that is chosen is taken, and the count goes on where there is none", () -> {
            HttpMessage two = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nSet-Cookie: a=1\r\n\r\n<input name=csrf value=one><input name=csrf value=two>"));
            Expect.equal(new SequencerTool.Place(null, "csrf", 0, "", "").tokenIn(two), "one", "the first");
            Expect.equal(new SequencerTool.Place(null, "csrf", 1, "", "").tokenIn(two), "two", "the second");
            Expect.isNull(new SequencerTool.Place(null, "csrf", 2, "", "").tokenIn(two), "a third");
            Expect.isNull(new SequencerTool.Place("b", null, 0, "", "").tokenIn(two), "a cookie it does not set");
            capture((tool, ctx, screen, app) -> {
                send(ctx, screen, app.service(), "/login", "HTTP/1.1 200 OK\r\n\r\n<input name=csrf value=one><input name=csrf value=two>");
                Screen.press(screen, "Form field:");
                Screen.onEdt(() -> { Screen.all(screen, JComboBox.class).get(1).setSelectedIndex(1); return null; });
                Screen.press(screen, START);   // the live page has one such field, not two
                Screen.await("the requests to be counted", () -> Screen.text(screen).matches("(?s).*\\(0 tokens\\)   requests: [1-9].*"));
                Screen.press(screen, STOP);
            });
        });

        Harness.test("a capture can be stopped when its request is no longer in the list", () -> {
            for (String gone : new String[]{"Remove", "Clear"}) capture((tool, ctx, screen, app) -> {
                send(ctx, screen, app.service(), "/login", response());
                Screen.press(screen, "Cookie:");
                Screen.press(screen, START);
                Screen.await("the first tokens", () -> tokens(screen) > 0);
                Screen.press(screen, gone);
                Expect.isTrue(Screen.button(screen, STOP).isEnabled(), "after " + gone + ", while requests are still being sent");
                Screen.press(screen, STOP);
                Expect.isFalse(Screen.button(screen, START).isEnabled(), "and then there is nothing to start");
                Screen.await("its threads to end", () -> Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().startsWith("sequencer-capture-")));
                int sent = app.asked("/login").get();
                Thread.sleep(300);
                Expect.equal(app.asked("/login").get(), sent, "nothing more is sent");
            });
        });

        Harness.test("a capture that was stopped does not go on inside the next one", () -> capture((tool, ctx, screen, app) -> {
            send(ctx, screen, app.service(), "/slow", response());
            Screen.press(screen, "Cookie:");
            Screen.press(screen, START);
            Screen.await("its five threads to be waiting for an answer", () -> app.asked("/slow").get() == 5);
            Screen.press(screen, STOP);
            send(ctx, screen, app.service(), "/login", response());
            Screen.press(screen, "Form field:");
            Screen.press(screen, START);
            Screen.await("the next capture to be under way", () -> tokens(screen) > 5);
            app.letGo.countDown();
            int now = tokens(screen);
            Screen.await("more of it", () -> tokens(screen) > now + 200);
            Screen.press(screen, STOP);
            Expect.equal(app.asked("/slow").get(), 5, "requests sent for the capture that was stopped");
        }));

        Harness.test("loaded tokens are counted, analysed once there are enough of them, and cleared", () -> capture((tool, ctx, capture, app) -> {
            Container screen = (Container) Screen.onEdt(() -> tool.tabs()[1].component());
            Path file = Files.createTempFile("ot-tokens", ".txt").toRealPath();
            try {
                Files.writeString(file, "abcd\n\n" + "abcdef\n".repeat(98));
                load(screen, file);
                Expect.equal(Screen.first(screen, JTable.class).getRowCount(), 99, "a token for each line with something on it");
                Expect.isTrue(Screen.text(screen).contains("99\nShortest:\n4\nLongest:\n6\n"), "the counts: " + Screen.text(screen));
                Screen.inDialog(screen, "Analyze now", refusal -> {
                    Expect.isTrue(Screen.text(refusal).contains("At least 100 tokens"), "one too few");
                    Screen.press(refusal, OK);
                });
                Files.writeString(file, "abcdef\n");
                load(screen, file);
                Screen.press(screen, "Analyze now");
                Screen.await("the analysis", () -> analysis().contains("tokens analysed : 100\n"));
                String said = analysis();
                Expect.isTrue(said.contains("quality grade : extremely poor") && said.contains("reliability   : poor"), "the same token over and over");
                for (String part : new String[]{"Character count analysis", "Character transition analysis", "distinct characters observed : 7", "FIPS monobit test",
                        "FIPS poker test", "FIPS runs test", "FIPS long run test", "Spectral test", "Chi-square", "Serial correlation", "Compression"})
                    Expect.isTrue(said.contains(part), part);
                Screen.press(screen, "Clear");
                Expect.equal(Screen.first(screen, JTable.class).getRowCount(), 0, "none left");
            } finally { Files.deleteIfExists(file); }
        }));
    }

    private static void load(Container screen, Path file) {
        Screen.inDialog(screen, "Load ...", picker -> {
            Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(1).setText(file.toString()); return null; });
            Screen.press(picker, "Open");
        });
    }
}
