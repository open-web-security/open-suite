package osertsuite.proxy;


import osertsuite.i18n.I18n;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Launches a Chromium-based browser preconfigured for the proxy.
 *
 * The browser runs in its own isolated profile, routes all traffic through the
 * proxy, and trusts the OSERT Suite CA through the SPKI-list flag, so there is no
 * certificate to install and no manual proxy setup. Only certificates under the
 * OSERT Suite CA are trusted, so this is safe.
 */
public final class EmbeddedBrowser {
    private EmbeddedBrowser() {}

    /** Candidate browser binaries, in order of preference. */
    private static final String[] CANDIDATES = {
        "/usr/bin/chromium",
        "/usr/bin/chromium-browser",
        "/usr/bin/google-chrome",
        "/usr/bin/google-chrome-stable",
        "/usr/bin/brave-browser",
        "/snap/bin/chromium",
        "/Applications/Chromium.app/Contents/MacOS/Chromium",
        "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
        "/Applications/Brave Browser.app/Contents/MacOS/Brave Browser"
    };

    /** Where a Chromium-family browser is installed on this system, most preferred first. */
    private static java.util.List<String> systemBrowsers() {
        if (!osertsuite.core.Os.WINDOWS) return java.util.List.of(CANDIDATES);
        java.util.List<String> out = new ArrayList<>();
        for (String var : new String[]{"ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"}) {
            String base = System.getenv(var);
            if (base == null || base.isBlank()) continue;
            out.add(base + "\\Chromium\\Application\\chrome.exe");
            out.add(base + "\\Google\\Chrome\\Application\\chrome.exe");
            out.add(base + "\\BraveSoftware\\Brave-Browser\\Application\\brave.exe");
        }
        return out;
    }

    private static volatile Process running;
    private static final java.util.Set<Path> openProfiles = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The throwaway profile of the running browser, removed when it ends; null when the profile is kept. */
    private static volatile Path throwaway;

    /**
     * Whether a program file is there to be run. Windows has no execute bit, and
     * what Java asks instead is refused on some network and shared folders though
     * the program starts from them, so there the file being present is the test.
     */
    static boolean runnable(File f) {
        return osertsuite.core.Os.WINDOWS ? f.isFile() : f.canExecute();
    }

    /** The Chromium bundled in the product's browser/ folder, or null. */
    static File bundledBrowser() {
        for (File root : productDirs()) {
            File[] cands = {
                new File(root, "browser/chrome-linux/chrome"),      // plain Chromium snapshot
                new File(root, "browser/chrome-linux64/chrome"),    // Chrome for Testing layout
                new File(root, "browser/chrome-mac/Chromium.app/Contents/MacOS/Chromium"),   // macOS snapshot
                new File(root, "browser/chrome-win/chrome.exe"),     // Windows snapshot
                new File(root, "browser/chrome"),
            };
            for (File f : cands) if (runnable(f)) return f;
        }
        return null;
    }

    /** Likely locations of the product directory (where dist/ and browser/ live). */
    private static java.util.List<File> productDirs() {
        java.util.List<File> dirs = new ArrayList<>();
        // Next to the running jar: <product>/dist/osertsuite.jar -> <product>.
        try {
            // Through Path, not new File(URI): started from a network or shared folder
            // the location names a server (file://server/share/...), which File refuses
            // outright, and the browser beside the jar was then not found.
            File jar = java.nio.file.Path.of(EmbeddedBrowser.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI()).toFile();
            if (jar.isFile()) {
                File d = jar.getParentFile();                 // dist/ or build/
                if (d != null) dirs.add(d.getParentFile());   // product root
                dirs.add(d);
            } else if (jar.isDirectory()) {
                dirs.add(jar);                                 // running from build/
                if (jar.getParentFile() != null) dirs.add(jar.getParentFile());
            }
        } catch (Exception ignored) {}
        File home = new File(System.getProperty("user.home"));
        dirs.add(fetchedRoot(home));
        dirs.add(new File(System.getProperty("user.dir")));
        return dirs;
    }

    /** The folder a fetched browser's {@code browser/} lives in: inside the application's own hidden folder. */
    static File fetchedRoot(File home) {
        return new File(new File(home, ".osertsuite"), "bundled");
    }

    /**
     * The chromedriver matching the bundled or system Chromium, for ZAP's AJAX
     * spider. Prefers the one shipped in {@code browser/}, then the system path.
     * Returns null if none is found (the AJAX crawl is then skipped).
     */
    public static String findDriver() {
        for (File root : productDirs()) {
            File[] cands = {
                new File(root, "browser/chromedriver"),
                new File(root, "browser/chromedriver.exe"),
                new File(root, "browser/chrome-linux/chromedriver"),
                new File(root, "browser/chrome-linux64/chromedriver"),
            };
            for (File f : cands) if (runnable(f)) return f.getAbsolutePath();
        }
        for (String c : new String[]{
                "/usr/bin/chromedriver", "/usr/local/bin/chromedriver", "/opt/homebrew/bin/chromedriver",
                "/snap/bin/chromium.chromedriver"}) {
            if (new File(c).canExecute()) return c;
        }
        try {
            Process p = new ProcessBuilder("which", "chromedriver").start();
            if (p.waitFor() == 0) {
                String out = new String(p.getInputStream().readAllBytes()).trim();
                if (!out.isEmpty() && new File(out).canExecute()) return out;
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** Said by {@link #launch} when there is no browser at all; the caller then offers to fetch one. */
    public static final String NO_BROWSER = "No browser is installed yet.";

    /**
     * Where the browser is fetched to: {@code browser/} in the product folder
     * when that can be written, else {@code ~/.osertsuite/bundled/browser} (a
     * packaged copy is read-only). Both are places {@link #findBinary} looks.
     */
    public static File installDir() {
        File home = new File(System.getProperty("user.home"));
        for (File root : productDirs()) {
            if (root == null || !root.isDirectory()) continue;
            if (!new File(root, "dist").isDirectory() && !new File(root, "browser").isDirectory()) continue;
            // Never into a macOS app bundle: anything added there breaks its signature.
            if (root.canWrite() && !root.getPath().contains(".app/")) return new File(root, "browser");
        }
        return new File(fetchedRoot(home), "browser");
    }

    /** True if a Chromium-family browser can be found. */
    public static boolean available() { return findBinary() != null; }

    /** A scan's browser crawl needs both the browser and the driver that steers it. */
    public static boolean readyForScans() { return findBinary() != null && findDriver() != null; }

    private static volatile Boolean sandboxWorks;

    /**
     * Whether the browser can start with its sandbox on this system, found by
     * starting it once without a window. Some Linux systems refuse the feature
     * the sandbox relies on, and the browser then ends as it starts.
     */
    public static boolean sandboxWorks() {
        Boolean known = sandboxWorks;
        if (known != null) return known;
        // Only Linux systems are known to refuse it; elsewhere the question is not asked.
        if (osertsuite.core.Os.WINDOWS || osertsuite.core.Os.MAC) return sandboxWorks = true;
        boolean works = true;
        String binary = findBinary();
        if (binary != null) {
            try {
                Process pr = new ProcessBuilder(binary, "--headless=new", "--disable-gpu",
                        "--dump-dom", "about:blank").redirectErrorStream(true).start();
                pr.getOutputStream().close();
                StringBuilder said = new StringBuilder();
                Thread reader = new Thread(() -> {
                    try (java.io.InputStream in = pr.getInputStream()) {
                        byte[] buf = new byte[4096];
                        for (int n; (n = in.read(buf)) > 0 && said.length() < 20000; ) {
                            synchronized (said) { said.append(new String(buf, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1)); }
                        }
                    } catch (java.io.IOException ignore) { }
                }, "browser-sandbox-probe");
                reader.setDaemon(true);
                reader.start();
                if (!pr.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) pr.destroyForcibly();
                reader.join(2000);
                String text;
                synchronized (said) { text = said.toString(); }
                works = !refusesSandbox(text);
            } catch (Exception e) {
                works = true;   // could not tell; let the real start speak for itself
            }
        }
        sandboxWorks = works;
        return works;
    }

    /** Whether what a browser wrote as it ended says its sandbox was refused. */
    static boolean refusesSandbox(String said) {
        return said != null && (said.contains("No usable sandbox") || said.contains("setuid sandbox")
                || said.contains("namespace sandbox"));
    }

    public static String findBinary() {
        // Prefer the Chromium bundled with the product, so it works even when the
        // machine has no browser installed.
        File bundled = bundledBrowser();
        if (bundled != null) return bundled.getAbsolutePath();
        for (String c : systemBrowsers()) {
            if (runnable(new File(c))) return c;
        }
        if (osertsuite.core.Os.WINDOWS) return null;   // no "which" there, and the places above are where it would be
        // Last resort: rely on PATH.
        for (String name : new String[]{"chromium", "chromium-browser", "google-chrome"}) {
            try {
                Process p = new ProcessBuilder("which", name).start();
                if (p.waitFor() == 0) {
                    String out = new String(p.getInputStream().readAllBytes()).trim();
                    if (!out.isEmpty() && new File(out).canExecute()) return out;
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    /**
     * Launch (or focus) the browser pointed at the proxy.
     *
     * @return null on success, or a human-readable error.
     */
    public static synchronized String launch(ProxyServer server, String startUrl) {
        return launch(server, startUrl, true);
    }

    /**
     * Launch the browser, optionally with its own security enforcement relaxed
     * so that requests it would otherwise refuse to send still reach the proxy.
     * See {@link BrowserFlags} for exactly what that changes.
     */
    public static synchronized String launch(ProxyServer server, String startUrl,
                                             boolean relaxSecurity) {
        String binary = findBinary();
        if (binary == null) {
            return NO_BROWSER;
        }

        int port = runningPort(server);
        if (port < 0) {
            return "No proxy listener is running. Enable one on the proxy options tab first.";
        }

        String spki;
        try {
            spki = server.ca().spkiFingerprint();
        } catch (Exception e) {
            return "Could not read the CA fingerprint: " + e.getMessage();
        }

        // Settings > Tools > Browser: where the profile lives, or a throwaway one when data is not stored.
        osertsuite.core.Settings settings = server.settings();
        final boolean keep = BrowserFlags.storesData(settings);
        Path profile;
        try {
            profile = keep ? BrowserFlags.dataFolder(settings) : java.nio.file.Files.createTempDirectory("osertsuite-browser");
            profile = java.nio.file.Files.createDirectories(profile).toRealPath();
            if (!openProfiles.contains(profile)) {
                try {
                    BrowserFlags.prepareProfile(profile);
                } catch (java.io.IOException | RuntimeException unreadable) {
                    // A preferences file that cannot be read or written is left as it is: the browser still starts.
                }
                clearCache(profile);
            }
        } catch (java.io.IOException | RuntimeException e) {
            return "Could not prepare the browser profile: " + e.getMessage();
        }
        final Path used = profile;

        List<String> cmd = command(binary, profile, port, spki, settings, relaxSecurity);
        cmd.add("--new-window");
        cmd.add(startUrl == null || startUrl.isBlank() ? "http://osertsuite/" : startUrl);

        try {
            // What the browser says as it starts is kept, so that one which
            // gives up at once can be explained rather than vanish unremarked.
            final java.io.File said = java.io.File.createTempFile("osertsuite-browser", ".log");
            said.deleteOnExit();
            final long began = System.currentTimeMillis();
            // With its private channel where that can be set up, so new tabs show the start page too.
            Process viaChannel = NewTabPage.start(cmd, said, "http://osertsuite/");
            final Process started = viaChannel != null ? viaChannel : new ProcessBuilder(cmd)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(said)
                    .start();
            // A second launch may just hand a URL to the existing window and exit.
            boolean owner = openProfiles.add(used);
            if (owner) track(started, keep ? null : used);
            if (!osertsuite.core.Os.MAC && !osertsuite.core.Os.WINDOWS) BrowserWindowIcon.watch(running);
            started.onExit().thenRun(() -> {
                if (owner) openProfiles.remove(used);
                String why = null;
                if (System.currentTimeMillis() - began < EARLY_EXIT_MS) {
                    String text = "";
                    try { text = new String(java.nio.file.Files.readAllBytes(said.toPath()), java.nio.charset.StandardCharsets.UTF_8); }
                    catch (java.io.IOException ignored) { }
                    why = startFailure(started.exitValue(), text);
                }
                said.delete();
                // A profile that is not stored goes when the browser does.
                if (!keep) deleteTree(used.toFile());
                if (why != null) onStartFailure.accept(why);
            });
            return null;
        } catch (Exception e) {
            return "Failed to launch the browser: " + e.getMessage();
        }
    }

    /** The browser's command line up to its window and address: its profile, the proxy, and the settings' flags. */
    private static List<String> command(String binary, Path profile, int port, String spki,
                                        osertsuite.core.Settings settings, boolean relaxSecurity) {
        List<String> cmd = new ArrayList<>();
        cmd.add(binary);
        cmd.add("--user-data-dir=" + profile);
        cmd.add("--proxy-server=http://127.0.0.1:" + port);
        // Do not send local addresses direct; everything goes through the proxy
        // except the loopback literal the browser needs for internal pages.
        cmd.add("--proxy-bypass-list=<-loopback>");
        cmd.add("--ignore-certificate-errors-spki-list=" + spki);
        // Suppresses Chromium's yellow "unsupported command-line flag" banner
        // that the SPKI flag otherwise triggers.
        cmd.add("--test-type");
        cmd.add("--no-first-run");
        cmd.add("--no-default-browser-check");
        cmd.add("--disable-background-networking");
        cmd.add("--disable-sync");
        cmd.add("--disable-component-update");
        // Force all traffic over TCP through the proxy. Without this, Chromium
        // switches to QUIC/HTTP3 (UDP) for sites advertising Alt-Svc h3 (e.g.
        // google, example.com) and bypasses the proxy entirely, so nothing is
        // captured or intercepted.
        cmd.add("--disable-quic");
        // A pentest browser should show all traffic, so don't let the cache hide
        // requests. Minimise the disk cache and clear any stale entries below.
        cmd.add("--disk-cache-size=1");
        cmd.addAll(BrowserFlags.forTesting(relaxSecurity));
        cmd.addAll(BrowserFlags.fromSettings(settings));
        cmd.addAll(BrowserAddons.flags());
        if (osertsuite.core.Os.MAC) {
            // Its own profile asks for no Keychain access, so no password prompt appears on first start.
            cmd.add("--use-mock-keychain");
        } else if (!osertsuite.core.Os.WINDOWS) {
            // Its own window class, which the desktop maps to OSERT Suite's own icon
            // through the entry installed below, so the testing browser is never
            // mistaken for the user's everyday one in the taskbar.
            cmd.add("--class=" + BrowserDesktopEntry.WM_CLASS);
            // Run as an X11 client even on a Wayland desktop (through XWayland):
            // the browser's native Wayland path pushes its vendor icon straight to
            // the compositor and does not reliably carry the class, so there would
            // be nothing for the desktop entry or the icon property to attach to.
            cmd.add("--ozone-platform=x11");
            BrowserDesktopEntry.install();
        }
        return cmd;
    }

    /** What the browser writes into its profile once its DevTools port is open: the port, then the browser's path. */
    static final String DEBUG_FILE = "DevToolsActivePort";

    /** The DevTools address a browser wrote into {@code profile}, or null when it has not written one that can be read. */
    static String debugAddress(Path profile) {
        try {
            List<String> lines = java.nio.file.Files.readAllLines(profile.resolve(DEBUG_FILE));
            if (lines.size() < 2) return null;
            int port = Integer.parseInt(lines.get(0).trim());
            String path = lines.get(1).trim();
            if (port < 1 || port > 65535 || !path.matches("/devtools/browser/[A-Za-z0-9-]{1,80}")) return null;
            return "ws://127.0.0.1:" + port + path;
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    private static final java.util.Set<Process> sessions = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** How long a browser is given to open its DevTools port. */
    private static final long SESSION_START_MS = 30_000;

    /**
     * Open a browser for an extension on a profile of its own (see {@link osertsuite.core.BrowserSession}). It is
     * started like the testing browser, with a DevTools port on the loopback address that it picks itself.
     */
    public static osertsuite.core.BrowserSession openSession(ProxyServer server, Path folder, String startUrl,
                                                             boolean relaxSecurity, boolean window) throws java.io.IOException {
        String binary = findBinary();
        if (binary == null) throw new java.io.IOException(NO_BROWSER);
        int port = runningPort(server);
        if (port < 0) throw new java.io.IOException("No proxy listener is running. Enable one on the proxy options tab first.");
        String spki;
        try {
            spki = server.ca().spkiFingerprint();
        } catch (Exception e) {
            throw new java.io.IOException("Could not read the CA fingerprint: " + e.getMessage());
        }
        final Path profile = java.nio.file.Files.createDirectories(folder).toRealPath();
        if (!openProfiles.add(profile)) throw new java.io.IOException("A browser is already open on this profile.");
        try {
            try {
                BrowserFlags.prepareProfile(profile);
            } catch (java.io.IOException | RuntimeException unreadable) {
                // As for the testing browser: the browser still starts.
            }
            java.nio.file.Files.deleteIfExists(profile.resolve(DEBUG_FILE));
            List<String> cmd = command(binary, profile, port, spki, server.settings(), relaxSecurity);
            cmd.add("--remote-debugging-port=0");
            if (window) cmd.add("--new-window");
            else { cmd.add("--headless=new"); cmd.add("--window-size=1280,800"); }
            cmd.add(startUrl == null || startUrl.isBlank() ? "about:blank" : startUrl);
            // What the browser says as it starts is kept, so that one which gives up can be explained.
            final java.io.File said = java.io.File.createTempFile("osertsuite-browser", ".log");
            said.deleteOnExit();
            final Process started = new ProcessBuilder(cmd)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(said)
                    .start();
            sessions.add(started);
            started.onExit().thenRun(() -> { sessions.remove(started); openProfiles.remove(profile); });
            String address = null;
            long until = System.currentTimeMillis() + SESSION_START_MS;
            while (address == null && started.isAlive() && System.currentTimeMillis() < until) {
                address = debugAddress(profile);
                if (address == null) {
                    try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                }
            }
            if (address == null) {
                String why = null;
                if (!started.isAlive()) {
                    String text = "";
                    try { text = new String(java.nio.file.Files.readAllBytes(said.toPath()), java.nio.charset.StandardCharsets.UTF_8); }
                    catch (java.io.IOException ignored) { }
                    why = startFailure(started.exitValue(), text);
                }
                end(started);
                said.delete();
                throw new java.io.IOException(why == null ? "The browser did not start." : why);
            }
            said.delete();
            final String at = address;
            return new osertsuite.core.BrowserSession() {
                @Override public String debugAddress() { return at; }
                @Override public Path profile() { return profile; }
                @Override public boolean running() { return started.isAlive(); }
                @Override public void close() { end(started); }
            };
        } catch (java.io.IOException | RuntimeException e) {
            openProfiles.remove(profile);
            throw e;
        }
    }

    private static void end(Process p) {
        if (p == null || !p.isAlive()) return;
        p.descendants().forEach(ProcessHandle::destroy);
        p.destroy();
        try {
            if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly();
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** A browser that ends this soon after starting never came up. */
    private static final long EARLY_EXIT_MS = 8000;

    /** Told why the browser gave up as it started; by default, the user is shown it. */
    static volatile java.util.function.Consumer<String> onStartFailure = why ->
            javax.swing.SwingUtilities.invokeLater(() -> javax.swing.JOptionPane.showMessageDialog(
                    java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow(),
                    why, I18n.t("Open browser"), javax.swing.JOptionPane.WARNING_MESSAGE));

    /**
     * Why a browser that ended straight after starting did so, from its exit
     * code and what it wrote; null when it ended without complaint (as it does
     * on handing the page to a window that is already open).
     */
    static String startFailure(int exitCode, String said) {
        if (exitCode == 0) return null;
        String text = said == null ? "" : said;
        if (refusesSandbox(text)) {
            return "OSERT Suite's browser could not start because the system does not permit its sandbox.\n"
                    + "Some Linux systems restrict the feature that the sandbox requires.\n\n"
                    + "To run the browser, enable \"Allow OSERT Suite's browser to run without a sandbox\"\n"
                    + "under Settings > Tools > Browser, or allow unprivileged user namespaces for it on this system.\n\n"
                    + "Without the sandbox, browsing hostile websites exposes the local host to greater risk.";
        }
        String first = "";
        for (String line : text.split("\n")) {
            String t = line.strip();
            if (!t.isEmpty() && !t.startsWith("#")) { first = t.length() > 300 ? t.substring(0, 300) : t; break; }
        }
        return "OSERT Suite's browser exited during startup (exit code " + exitCode + ")."
                + (first.isEmpty() ? "" : "\n\n" + first);
    }

    /** Remove cached responses so every navigation reaches the proxy. */
    private static void clearCache(Path profile) {
        String[] dirs = {
            "Default/Cache", "Default/Code Cache", "Default/GPUCache",
            "Default/Service Worker/CacheStorage", "Cache", "GPUCache",
        };
        for (String d : dirs) deleteTree(profile.resolve(d).toFile());
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    /** The port of the first running listener, or -1. */
    private static int runningPort(ProxyServer server) {
        for (ProxyListener l : server.listeners()) {
            if (l.running) return l.port;
        }
        return -1;
    }

    public static boolean isRunning() {
        return running != null && running.isAlive();
    }

    /** Note the browser now running, and the throwaway profile to remove when it is closed (null when kept). */
    static void track(Process browser, Path profile) {
        running = browser;
        throwaway = profile;
    }

    /**
     * Close the testing browser as the suite exits. Left running it would point
     * at a proxy that is gone, and a throwaway profile would be left on disk,
     * since the exit callback that removes it never runs once the JVM has ended.
     */
    public static void shutdown() {
        for (Process session : new ArrayList<>(sessions)) end(session);
        Process p = running;
        if (p != null && p.isAlive()) {
            p.descendants().forEach(ProcessHandle::destroy);
            p.destroy();
            try {
                if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        Path t = throwaway;
        if (t != null) { throwaway = null; deleteTree(t.toFile()); }
    }
}
