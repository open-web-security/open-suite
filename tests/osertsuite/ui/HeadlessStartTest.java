package osertsuite.ui;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * OSERT Suite started with no window: the same tools, proxy, REST API and
 * project, and nothing that needs a screen.
 */
public final class HeadlessStartTest {

    private static String get(String url) throws Exception {
        java.net.http.HttpResponse<String> r = java.net.http.HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        return r.statusCode() + " " + r.body();
    }

    private static int repeaterTabs(HeadlessMain.Running run) {
        for (osertsuite.core.ToolModule m : run.context().tools())
            if (m.name().equals("repeater")) return m.saveState() instanceof List<?> tabs ? tabs.size() : 0;
        throw new AssertionError("no Repeater");
    }

    public void run() {
        Harness.suite("headless start");

        check("the suite starts with no frame, its tools set up, and a proxy that records into the project", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("ot-headless"));
            String oldHome = System.getProperty("user.home");
            System.setProperty("user.home", dir.toString());   // the proxy keeps its CA under the home folder
            Settings seed = new Settings();
            seed.setBool("rest.running", true);
            seed.set("rest.url", "http://127.0.0.1:0");
            seed.setBool("rest.noKey", true);
            HttpServer target = null;
            HeadlessMain.Running run = null;
            try {
                target = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                target.createContext("/", x -> {
                    byte[] b = "hello from the target".getBytes(StandardCharsets.UTF_8);
                    x.getResponseHeaders().add("Content-Type", "text/plain");
                    x.sendResponseHeaders(200, b.length);
                    x.getResponseBody().write(b);
                    x.close();
                });
                target.start();
                int targetPort = target.getAddress().getPort();
                Path project = dir.resolve("work.osertsuite");
                run = HeadlessMain.start(new String[] { project.toString() }, dir.resolve(".osertsuite"));
                SuiteContext ctx = run.context();

                Expect.isNull(ctx.frame(), "there is no window");
                Expect.isTrue(ctx.tools().size() >= 14, "the tools are registered: " + ctx.tools().size());
                Expect.equal(ctx.projectFile().getName(), "work.osertsuite", "the project named on the command line is the one in use");

                int proxy = ctx.proxyPort();
                Expect.isTrue(proxy > 0, "the proxy listens");
                try (Socket s = new Socket(InetAddress.getLoopbackAddress(), proxy)) {
                    s.setSoTimeout(10000);
                    s.getOutputStream().write(("GET http://127.0.0.1:" + targetPort + "/page HTTP/1.1\r\nHost: 127.0.0.1:" + targetPort
                            + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    s.getOutputStream().flush();
                    // The reply is read until the page is in it: a proxy may keep the connection open after answering.
                    StringBuilder got = new StringBuilder();
                    byte[] buf = new byte[4096];
                    try {
                        int n;
                        while (!got.toString().contains("hello from the target") && (n = s.getInputStream().read(buf)) > 0)
                            got.append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
                    } catch (java.net.SocketTimeoutException timeout) { /* judged below, with what did arrive */ }
                    Expect.isTrue(got.toString().contains("hello from the target"), "the page came back through the proxy: " + got);
                }
                waitFor(() -> ctx.store().size() >= 1);
                Expect.isTrue(ctx.store().size() >= 1, "the exchange is in the history");

                int rest = ctx.restApi().port();
                Expect.isTrue(rest > 0, "the REST API listens, as the saved settings say");
                String history = get("http://127.0.0.1:" + rest + "/v0.1/history");
                Expect.isTrue(history.startsWith("200 ") && history.contains("/page"), "the REST API reads the history: " + history);

                run.stop();
                run.stop();   // a second stop is harmless
                SuiteContext again = new SuiteContext();
                int n = StateIO.restore(again, project.toFile());
                Expect.isTrue(n >= 1, "the project was saved with the exchange in it: " + n);
            } finally {
                if (run != null) run.stop();
                if (target != null) target.stop(0);
                seed.remove("rest.running");
                seed.remove("rest.noKey");
                seed.remove("rest.url");
                System.setProperty("user.home", oldHome);
            }
        });

        check("with no project named, the session is a temporary one and nothing is written", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("ot-headless-tmp"));
            String oldHome = System.getProperty("user.home");
            System.setProperty("user.home", dir.toString());
            HeadlessMain.Running run = null;
            try {
                run = HeadlessMain.start(new String[0], dir.resolve(".osertsuite"));
                Expect.isNull(run.context().projectFile(), "no project file");
                Expect.isTrue(run.context().proxyPort() > 0, "the proxy still listens");
            } finally {
                if (run != null) run.stop();
                System.setProperty("user.home", oldHome);
            }
        });

        check("the tools are built on the event thread, where their timers and listeners run, as they are with a window", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("ot-headless-edt"));
            String oldHome = System.getProperty("user.home");
            System.setProperty("user.home", dir.toString());
            // A change to a component asks the repaint manager for a repaint, on the thread that made the change.
            java.util.Set<String> elsewhere = java.util.concurrent.ConcurrentHashMap.newKeySet();
            java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
            Thread starting = Thread.currentThread();
            javax.swing.RepaintManager usual = javax.swing.RepaintManager.currentManager(null);
            javax.swing.RepaintManager.setCurrentManager(new javax.swing.RepaintManager() {
                @Override public void addDirtyRegion(javax.swing.JComponent c, int x, int y, int w, int h) {
                    asked.incrementAndGet();
                    if (Thread.currentThread() == starting) elsewhere.add(StackWalker.getInstance()
                            .walk(f -> f.map(StackWalker.StackFrame::getClassName).filter(n -> n.startsWith("osertsuite.") && !n.contains("HeadlessStartTest")).findFirst().orElse("?")));
                    super.addDirtyRegion(c, x, y, w, h);
                }
            });
            HeadlessMain.Running run = null;
            try {
                run = HeadlessMain.start(new String[0], dir.resolve(".osertsuite"));
                Expect.isTrue(asked.get() > 0, "building the tools was seen");
                Expect.equal(new java.util.TreeSet<>(elsewhere).toString(), "[]", "components built on the thread that starts the suite");
            } finally {
                if (run != null) run.stop();
                javax.swing.RepaintManager.setCurrentManager(usual);
                System.setProperty("user.home", oldHome);
            }
        });

        check("what was sent to a tool just before the stop is in the saved project", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("ot-headless-sent"));
            String oldHome = System.getProperty("user.home");
            System.setProperty("user.home", dir.toString());
            HeadlessMain.Running run = null;
            try {
                String[] project = { dir.resolve("sent.osertsuite").toString() };
                run = HeadlessMain.start(project, dir.resolve(".osertsuite"));
                int before = repeaterTabs(run), sent = 40;
                for (int i = 0; i < sent; i++) run.context().sendTo("repeater", new osertsuite.core.HttpService("example.test", 80, false),
                        new osertsuite.core.HttpMessage(("GET /" + i + " HTTP/1.1\r\nHost: example.test\r\n\r\n").getBytes(StandardCharsets.US_ASCII)), null, "tab " + i);
                run.stop();
                run = HeadlessMain.start(project, dir.resolve(".osertsuite"));
                javax.swing.SwingUtilities.invokeAndWait(() -> { });
                Expect.equal(repeaterTabs(run), before + sent, "the tabs in the project");
            } finally {
                if (run != null) run.stop();
                System.setProperty("user.home", oldHome);
            }
        });

        check("a name that is not a project file is an error, never a session that saves nowhere", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("ot-headless-name"));
            String oldHome = System.getProperty("user.home");
            System.setProperty("user.home", dir.toString());
            try {
                boolean refused = false;
                try { HeadlessMain.start(new String[] { dir.resolve("engagement").toString() }, dir.resolve(".osertsuite")); }
                catch (IllegalArgumentException e) { refused = e.getMessage().contains(".osertsuite"); }
                Expect.isTrue(refused, "refused with a message that names the extension");
                Expect.isNull(HeadlessMain.projectNamed(new String[] { "--debug" }), "a flag is not a name");
            } finally {
                System.setProperty("user.home", oldHome);
            }
        });

        check("a project named on the command line that does not exist yet is created", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("ot-headless-new"));
            String oldHome = System.getProperty("user.home");
            System.setProperty("user.home", dir.toString());
            HeadlessMain.Running run = null;
            try {
                Path project = dir.resolve("fresh.osertsuite");
                Expect.isFalse(Files.exists(project), "not there yet");
                run = HeadlessMain.start(new String[] { project.toString() }, dir.resolve(".osertsuite"));
                run.stop();
                Expect.isTrue(Files.exists(project), "created and saved");
            } finally {
                if (run != null) run.stop();
                System.setProperty("user.home", oldHome);
            }
        });

        check("the real program started with --headless needs no display, listens, and saves the project when stopped", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("ot-headless-jvm"));
            Path project = dir.resolve("child.osertsuite");
            String java = Path.of(System.getProperty("java.home"), "bin", osertsuite.core.Os.WINDOWS ? "java.exe" : "java").toString();
            ProcessBuilder pb = new ProcessBuilder(java,
                    "-Duser.home=" + dir, "-Dosertsuite.fontSize=11", "-Dosertsuite.test.inMemorySettings=true",
                    "-Djava.util.prefs.PreferencesFactory=osertsuite.testkit.MemoryPreferences",
                    "-Dosertsuite.port=" + freePort(),
                    "-cp", System.getProperty("java.class.path"),
                    "osertsuite.ui.Main", "--headless", project.toString());
            pb.redirectErrorStream(true);
            Process p = unchecked(pb::start);
            List<String> out = new ArrayList<>();
            String ready = null;
            try {
                BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                Thread reader = new Thread(() -> {
                    try { String l; while ((l = in.readLine()) != null) synchronized (out) { out.add(l); } }
                    catch (java.io.IOException ignore) {}
                }, "headless-test-reader");
                reader.setDaemon(true);
                reader.start();
                long end = System.nanoTime() + 90_000_000_000L;
                while (ready == null && System.nanoTime() < end && p.isAlive()) {
                    synchronized (out) { for (String l : out) if (l.startsWith("osertsuite-headless-ready")) ready = l; }
                    if (ready == null) Thread.sleep(100);
                }
                Expect.notNull(ready, "it said it was ready; it printed: " + out);
                Expect.isTrue(ready.contains("headless=true"), "AWT is headless without being told on the command line: " + ready);
                int proxy = Integer.parseInt(ready.replaceAll(".*proxy=(\\d+).*", "$1"));
                try (Socket s = new Socket(InetAddress.getLoopbackAddress(), proxy)) {
                    Expect.isTrue(s.isConnected(), "the proxy accepts connections");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                p.destroy();   // SIGTERM where there is one: the shutdown hook saves the project
                unchecked(() -> p.waitFor(60, TimeUnit.SECONDS));
                if (p.isAlive()) p.destroyForcibly();
            }
            // Windows ends a process with no chance to run its shutdown hook, so there this only shows that the file was made at start.
            Expect.isTrue(Files.exists(project), "the project file exists after it was stopped; it printed: " + out);
        });
    }

    private interface Body { void run() throws Exception; }

    /** A test whose body may throw what the code under test throws. */
    private static void check(String name, Body body) {
        Harness.test(name, () -> {
            try { body.run(); }
            catch (RuntimeException | Error e) { throw e; }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static int freePort() {
        try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { return s.getLocalPort(); }
        catch (java.io.IOException e) { throw new RuntimeException(e); }
    }

    private interface Thrower<T> { T get() throws Exception; }
    private static <T> T unchecked(Thrower<T> t) { try { return t.get(); } catch (Exception e) { throw new RuntimeException(e); } }

    private static void waitFor(java.util.function.BooleanSupplier done) {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!done.getAsBoolean() && System.nanoTime() < end) {
            try { Thread.sleep(20); } catch (InterruptedException ex) { throw new RuntimeException(ex); }
        }
    }
}
