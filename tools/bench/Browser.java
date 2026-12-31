import osertsuite.spider.Cdp;
import osertsuite.spider.Cdp.JsonValue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A headless Chrome or Chromium driven over the DevTools protocol; each measurement runs in a browser context of its own. */
final class Browser implements AutoCloseable {
    private final Process process;
    private final Cdp browser;
    private final int debugPort;
    final String version;

    Browser(String binary) throws Exception {
        String exe = binary != null ? binary : firstExisting("/usr/bin/google-chrome-stable", "/usr/bin/chromium", "/usr/bin/chromium-browser",
                "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome", System.getProperty("user.home") + "/.osertsuite/browser/chrome");
        if (exe == null) throw new IllegalStateException("no Chrome or Chromium found: pass --chrome PATH");
        Path profile = Files.createTempDirectory("bench-profile");
        process = new ProcessBuilder(exe, "--headless=new", "--remote-debugging-port=0", "--user-data-dir=" + profile,
                "--ignore-certificate-errors", "--no-first-run", "--no-default-browser-check", "--disable-background-networking",
                "--disable-component-update", "--disable-sync", "--disable-default-apps", "--disable-extensions", "--disable-breakpad",
                "--disable-features=Translate,OptimizationHints,MediaRouter", "--metrics-recording-only", "about:blank")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        File active = profile.resolve("DevToolsActivePort").toFile();
        long end = System.currentTimeMillis() + 20_000;
        while (!active.exists() && System.currentTimeMillis() < end) Thread.sleep(50);
        if (!active.exists()) throw new IllegalStateException("the browser did not start");
        Thread.sleep(100);
        List<String> lines = Files.readAllLines(active.toPath());
        debugPort = Integer.parseInt(lines.get(0).trim());
        browser = Cdp.connect("ws://127.0.0.1:" + debugPort + lines.get(1).trim());
        version = browser.send("Browser.getVersion", "{}").get("product").asString();
    }

    private static String firstExisting(String... paths) {
        for (String p : paths) if (new File(p).canExecute()) return p;
        return null;
    }

    /**
     * Load {@code url} cold, in a new context with its cache off, through {@code proxy} when one is named, then run
     * {@code script} (an async JavaScript expression that returns a JSON object of numbers) and return those numbers.
     */
    Map<String, Double> measure(String url, String proxy, String script) throws Exception {
        String bypass = proxy == null ? "" : ",\"proxyServer\":\"" + proxy + "\",\"proxyBypassList\":\"<-loopback>\"";
        String context = browser.send("Target.createBrowserContext", "{\"disposeOnDetach\":false" + bypass + "}").get("browserContextId").asString();
        String target = browser.send("Target.createTarget", "{\"url\":\"about:blank\",\"browserContextId\":\"" + context + "\"}").get("targetId").asString();
        Cdp page = Cdp.connect("ws://127.0.0.1:" + debugPort + "/devtools/page/" + target);
        try {
            CountDownLatch loaded = new CountDownLatch(1);
            page.onEvent((method, params) -> { if (method.equals("Page.loadEventFired")) loaded.countDown(); });
            page.send("Page.enable", "{}");
            page.send("Network.enable", "{}");
            page.send("Network.setCacheDisabled", "{\"cacheDisabled\":true}");
            page.send("Page.navigate", "{\"url\":\"" + url + "\"}");
            if (!loaded.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("the page did not finish loading in 60 s");
            JsonValue v = page.send("Runtime.evaluate", "{\"expression\":\"" + Cdp.jsonEscape(script) + "\",\"awaitPromise\":true,\"returnByValue\":true}");
            if (v.get("exceptionDetails") != null) throw new IllegalStateException("the measuring script failed: " + v.get("exceptionDetails"));
            JsonValue m = JsonValue.parse(v.get("result").get("value").asString());
            Map<String, Double> out = new LinkedHashMap<>();
            for (String k : m.keys()) out.put(k, m.get(k).asDouble());
            return out;
        } finally {
            page.close();
            try { browser.send("Target.closeTarget", "{\"targetId\":\"" + target + "\"}"); } catch (RuntimeException ignored) { }
            try { browser.send("Target.disposeBrowserContext", "{\"browserContextId\":\"" + context + "\"}"); } catch (RuntimeException ignored) { }
        }
    }

    @Override public void close() {
        try { browser.send("Browser.close", "{}"); } catch (RuntimeException ignored) { }
        browser.close();
        process.destroy();
    }
}
