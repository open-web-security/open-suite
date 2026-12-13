package opensuite.proxy;

import com.sun.net.httpserver.HttpServer;
import opensuite.core.Settings;
import opensuite.spider.Cdp;
import opensuite.spider.Cdp.JsonValue;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * The add-ons that ship with the browser: written out to a folder the browser can load from, named in the browser's start flags,
 * switched by a setting, and (with the Chromium that is bundled with the product) really loaded and working.
 */
public final class BrowserAddonsTest {

    private static Path temp(String name) throws IOException {
        Path p = Files.createTempDirectory(name);
        p.toFile().deleteOnExit();
        return p;
    }

    private interface Body { void run() throws Exception; }

    private static void test(String name, Body body) {
        Harness.test(name, () -> {
            try { body.run(); }
            catch (RuntimeException | Error e) { throw e; }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    public void run() {
        Harness.suite("browser add-ons");

        test("the add-on is written out whole, in a folder named for its content, and again unchanged", () -> {
            Path root = temp("opensuite-addons");
            Path folder = BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root);
            Expect.isTrue(folder.getFileName().toString().startsWith("dom-xss-tracer-"), "named for the add-on: " + folder);
            for (String f : BrowserAddons.DOM_XSS_TRACER.files()) Expect.isTrue(Files.isRegularFile(folder.resolve(f)), f + " is there");
            Expect.equal(BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root), folder, "the same folder the second time");
            long stamp = Files.getLastModifiedTime(folder.resolve("hook.js")).toMillis();
            BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root);
            Expect.equal(Files.getLastModifiedTime(folder.resolve("hook.js")).toMillis(), stamp, "an unchanged file is not written again");
        });

        test("every file of the add-on in the source tree is in its list, and the manifest names what it loads", () -> {
            Path source = Path.of("src/opensuite/proxy/addons/dom-xss-tracer");
            if (!Files.isDirectory(source)) return;   // run from somewhere other than the source tree
            List<String> onDisk = new ArrayList<>();
            try (Stream<Path> files = Files.list(source)) { files.forEach(p -> onDisk.add(p.getFileName().toString())); }
            java.util.Collections.sort(onDisk);
            List<String> listed = new ArrayList<>(BrowserAddons.DOM_XSS_TRACER.files());
            java.util.Collections.sort(listed);
            Expect.equal(listed, onDisk, "no file left out of the list, none listed that is not there");
            JsonValue m = JsonValue.parse(Files.readString(source.resolve("manifest.json")));
            Expect.equal(m.get("name").asString(), BrowserAddons.DOM_XSS_TRACER.name(), "the name the settings use");
            Expect.equal(m.get("manifest_version").asInt(), 3, "manifest version 3");
            Expect.equal(m.get("background").get("service_worker").asString(), "background.js", "its background");
            Expect.equal(m.get("devtools_page").asString(), "devtools.html", "its developer tools page");
            for (String f : new String[]{"relay.js", "devtools.html"}) Expect.isTrue(onDisk.contains(f), f + " is shipped");
        });

        test("a file that was changed, removed or replaced by a link is put right, and an older version is removed", () -> {
            Path root = temp("opensuite-addons-repair");
            Path folder = BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root);
            byte[] hook = Files.readAllBytes(folder.resolve("hook.js"));
            Files.writeString(folder.resolve("hook.js"), "alert(1)");
            Files.delete(folder.resolve("relay.js"));
            Path outside = temp("opensuite-addons-outside").resolve("target.js");
            Files.writeString(outside, "untouched");
            Files.delete(folder.resolve("panel.js"));
            try { Files.createSymbolicLink(folder.resolve("panel.js"), outside); } catch (UnsupportedOperationException | IOException noLinks) { /* a system without links has nothing to guard */ }
            Path old = Files.createDirectories(root.resolve("dom-xss-tracer-0123456789ab"));
            Files.writeString(old.resolve("hook.js"), "old");
            Path other = Files.createDirectories(root.resolve("another-addon-0123456789ab"));
            BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root);
            Expect.isTrue(java.util.Arrays.equals(Files.readAllBytes(folder.resolve("hook.js")), hook), "the changed file is as shipped");
            Expect.isTrue(Files.isRegularFile(folder.resolve("relay.js")), "the removed file is back");
            Expect.isFalse(Files.isSymbolicLink(folder.resolve("panel.js")), "the link is gone");
            Expect.equal(Files.readString(outside), "untouched", "what the link pointed at was not written to");
            Expect.isFalse(Files.exists(old), "an older version is removed");
            Expect.isTrue(Files.exists(other), "a folder that is not this add-on's is left alone");
        });

        test("a file the application does not have is an error that names it, not a half-written add-on", () -> {
            BrowserAddons.Addon broken = new BrowserAddons.Addon("dom-xss-tracer", "broken", "browser.addon.broken", List.of("manifest.json", "missing.js"));
            try {
                BrowserAddons.install(broken, temp("opensuite-addons-missing"));
                throw new AssertionError("installed");
            } catch (IOException e) {
                Expect.isTrue(e.getMessage().contains("missing.js"), e.getMessage());
            }
        });

        test("the browser is started with the add-on unless the setting is off, and a folder with a comma in it is not used", () -> {
            Path root = temp("opensuite-addons-flags");
            List<String> on = BrowserAddons.flags(new Settings(), root);
            Expect.equal(on.size(), 1, "one flag");
            Expect.isTrue(on.get(0).startsWith("--load-extension=" + root.toAbsolutePath()), on.get(0));
            Expect.equal(BrowserAddons.flags(null, root).size(), 1, "with no settings it is on, as it is by default");
            Settings off = new Settings();
            off.setBool(BrowserAddons.DOM_XSS_TRACER.settingsKey(), false);
            try {
                Expect.isTrue(BrowserAddons.flags(off, root).isEmpty(), "off: no flag");
            } finally {
                off.remove(BrowserAddons.DOM_XSS_TRACER.settingsKey());   // settings are shared through the user's preferences
            }
            Path comma = temp("opensuite-addons-comma").resolve("a,b");
            Expect.isTrue(BrowserAddons.flags(new Settings(), comma).isEmpty(), "a comma would split the list: left out");
            Path file = Files.createTempFile("opensuite-addons-file", ".tmp");
            file.toFile().deleteOnExit();
            Expect.isTrue(BrowserAddons.flags(new Settings(), file.resolve("sub")).isEmpty(), "a folder that cannot be made: left out, and the browser still starts");
        });

        test("the add-on loads in the bundled browser, traces text that reaches a sink once switched on, and stays quiet when it is off", () -> {
            File browser = EmbeddedBrowser.bundledBrowser();
            if (browser == null) return;   // needs the Chromium that ships with the product
            try (AddonBrowser b = new AddonBrowser(browser)) { b.runScenario(); }
        });
    }

    // ---- a real browser with the add-on ----

    private static final String VULNERABLE = "<!doctype html><title>v</title><div id=o></div><script>"
            + "window.addEventListener('message', function(){});"
            + "window.postMessage({channel:'dom-xss-tracer', finding:{sink:'innerHTML', value:'nothing special', stack:'', url:location.href, top:true}}, '*');"
            + "document.getElementById('o').innerHTML = decodeURIComponent(location.hash.slice(1));"
            + "window.done = true;</script>";
    private static final String SAFE = "<!doctype html><title>s</title><div id=o></div><script>"
            + "document.getElementById('o').textContent = decodeURIComponent(location.hash.slice(1)); window.done = true;</script>";

    private static final class AddonBrowser implements AutoCloseable {
        private final HttpServer web;
        private final Process process;
        private final int debugPort;
        private final HttpClient http = HttpClient.newHttpClient();
        private final List<Cdp> open = new ArrayList<>();
        private Cdp browserCdp;

        AddonBrowser(File binary) throws Exception {
            web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            web.createContext("/vulnerable", ex -> page(ex, VULNERABLE));
            web.createContext("/safe", ex -> page(ex, SAFE));
            web.start();
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { debugPort = probe.getLocalPort(); }
            Path profile = temp("opensuite-addon-profile");
            List<String> cmd = new ArrayList<>(List.of(binary.getAbsolutePath(), "--user-data-dir=" + profile, "--headless=new", "--no-sandbox",
                    "--no-first-run", "--test-type", "--disable-gpu", "--remote-debugging-port=" + debugPort, "--remote-allow-origins=*"));
            cmd.addAll(BrowserAddons.flags(new Settings(), temp("opensuite-addon-folder")));
            Expect.equal(cmd.stream().filter(a -> a.startsWith("--load-extension=")).count(), 1L, "the add-on is named in the flags");
            process = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        }

        private static void page(com.sun.net.httpserver.HttpExchange ex, String html) throws IOException {
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        }

        private String get(String path, String method) throws Exception {
            HttpRequest.Builder r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + debugPort + path));
            HttpResponse<String> a = http.send("PUT".equals(method) ? r.PUT(HttpRequest.BodyPublishers.noBody()).build() : r.GET().build(), HttpResponse.BodyHandlers.ofString());
            return a.body();
        }

        /** The debugging address of the target of this type whose address starts with {@code urlStart} (or whose id this is), waiting for it to be there. */
        private String target(String type, String urlStart) throws Exception {
            long end = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < end) {
                try {
                    JsonValue list = JsonValue.parse(get("/json/list", "GET"));
                    for (JsonValue t : list.asArray()) {
                        if (type.equals(t.get("type").asString()) && (t.get("id").asString().equals(urlStart) || t.get("url").asString().startsWith(urlStart))) return t.get("webSocketDebuggerUrl").asString();
                    }
                } catch (IOException | RuntimeException notYet) { /* the browser is still starting */ }
                Thread.sleep(100);
            }
            throw new AssertionError("no " + type + " target " + urlStart);
        }

        private Cdp connect(String ws) {
            Cdp c = Cdp.connect(ws);
            open.add(c);
            return c;
        }

        private static String value(JsonValue result) {
            JsonValue v = result.get("result");
            return v == null || v.get("value") == null ? "" : v.get("value").asString();
        }

        private static String eval(Cdp c, String expression) {
            return value(c.send("Runtime.evaluate", "{\"expression\":" + "\"" + Cdp.jsonEscape(expression) + "\"" + ",\"awaitPromise\":true,\"returnByValue\":true}"));
        }

        /** What the add-on has kept, as JSON text, for every tab. */
        private String findings(Cdp worker) {
            return eval(worker, "chrome.storage.session.get(null).then(function (a) { return JSON.stringify(a); })");
        }

        private String openPage(String path, String hash) throws Exception {
            String url = "http://127.0.0.1:" + web.getAddress().getPort() + path;
            // Asked of the browser itself: the address, fragment and all, is a value, not part of the debugging endpoint's own address.
            if (browserCdp == null) browserCdp = connect(JsonValue.parse(get("/json/version", "GET")).get("webSocketDebuggerUrl").asString());
            String id = browserCdp.send("Target.createTarget", "{\"url\":\"" + Cdp.jsonEscape(url + hash) + "\"}").get("targetId").asString();
            String ws = target("page", id);      // this tab, not an earlier one of the same address
            Cdp page = connect(ws);
            long end = System.currentTimeMillis() + 30_000;
            while (!"true".equals(eval(page, "String(window.done === true)")) && System.currentTimeMillis() < end) Thread.sleep(50);
            Expect.equal(eval(page, "String(window.done === true)"), "true", "the page ran");
            return ws;
        }

        /** The key the add-on keeps the tab's findings under. */
        private String tabKey(Cdp worker) {
            for (String key : JsonValue.parse(findings(worker)).keys()) if (key.startsWith("findings:")) return key;
            throw new AssertionError("no findings are kept");
        }

        private static String until(Cdp page, String expression, String want) throws Exception {
            long end = System.currentTimeMillis() + 20_000;
            String got = "";
            while (System.currentTimeMillis() < end) {
                got = eval(page, expression);
                if (want.equals(got)) return got;
                Thread.sleep(50);
            }
            return got;
        }

        /** The developer tools panel, opened as a page of the add-on with the one thing only the developer tools give it (the tab it is open on) stood in for. */
        private void panel(Cdp worker, JsonValue finding, String key) throws Exception {
            String tab = key.substring("findings:".length());
            String id = browserCdp.send("Target.createTarget", "{\"url\":\"about:blank\"}").get("targetId").asString();
            Cdp page = connect(target("page", id));
            page.send("Page.enable", "{}");
            page.send("Page.addScriptToEvaluateOnNewDocument", "{\"source\":\"chrome.devtools = { inspectedWindow: { tabId: " + tab + ", reload: function () { window.reloaded = true; } } };\"}");
            page.send("Page.navigate", "{\"url\":\"chrome-extension://" + eval(worker, "chrome.runtime.id") + "/panel.html\"}");
            Expect.equal(until(page, "String(document.querySelectorAll('tr.finding').length)", "1"), "1", "the panel lists the finding");
            Expect.equal(eval(page, "document.querySelector('tr.finding').children[1].textContent"), finding.get("sink").asString(), "where it went");
            Expect.equal(eval(page, "document.querySelector('tr.finding').children[2].textContent"), finding.get("value").asString(), "the text, as text");
            Expect.equal(eval(page, "document.getElementById('count').textContent"), "1 finding", "counted");
            Expect.equal(eval(page, "document.getElementById('state').textContent"), "Tracer on", "shows the tracer is on");
            Expect.equal(eval(page, "String(document.querySelector('tr.stack').hidden)"), "true", "the stack is folded away");
            eval(page, "document.querySelector('tr.finding').click(); 'x'");
            Expect.equal(eval(page, "String(document.querySelector('tr.stack').hidden)"), "false", "and shown when the row is clicked");
            Expect.equal(eval(page, "document.querySelector('tr.finding').getAttribute('aria-expanded')"), "true", "saying so to assistive technology");

            // A finding whose text is markup is shown as that text: nothing in it is made into elements.
            eval(worker, "chrome.storage.session.set({ '" + key + "': [{ time: 1, sink: 'innerHTML', value: '<img src=x onerror=alert(1)>', stack: '<b>s</b>', url: 'http://x/', top: false }] }).then(function () { return 'x'; })");
            Expect.equal(until(page, "document.querySelector('tr.finding') ? document.querySelector('tr.finding').children[2].textContent : ''", "<img src=x onerror=alert(1)>"),
                    "<img src=x onerror=alert(1)>", "markup in a finding is text");
            Expect.equal(eval(page, "String(document.querySelectorAll('#rows img, #rows b').length)"), "0", "and makes no element");
            Expect.isTrue(eval(page, "document.querySelector('tr.finding').children[3].textContent").startsWith("(frame) "), "a finding from a frame says so");

            eval(page, "document.getElementById('clear').click(); 'x'");
            Expect.equal(until(page, "String(document.getElementById('table').hidden)", "true"), "true", "Clear empties the list");
            Expect.equal(eval(worker, "chrome.storage.session.get(null).then(function (a) { return String(Object.keys(a).length); })"), "0", "and what is kept");

            eval(page, "document.getElementById('on').click(); 'x'");
            Expect.equal(until(page, "document.getElementById('state').textContent", "Tracer off"), "Tracer off", "the switch turns the tracer off");
            Expect.equal(eval(page, "String(document.getElementById('reload').hidden)"), "true", "no reload is offered for switching off");
            eval(page, "document.getElementById('on').click(); 'x'");
            Expect.equal(until(page, "String(document.getElementById('reload').hidden)", "false"), "false", "switching on offers a reload, which the page needs");
            eval(page, "document.getElementById('reload').click(); 'x'");
            Expect.equal(eval(page, "String(window.reloaded === true)"), "true", "and the button reloads the inspected page");
            eval(page, "document.getElementById('on').click(); 'x'");
            Expect.equal(until(page, "document.getElementById('state').textContent", "Tracer off"), "Tracer off", "off again");
        }

        void runScenario() throws Exception {
            Cdp worker = connect(target("service_worker", "chrome-extension://"));
            Expect.equal(eval(worker, "chrome.runtime.getManifest().name"), "DOM XSS tracer", "the add-on is loaded in the browser");
            Expect.equal(eval(worker, "chrome.storage.local.get('enabled').then(function (a) { return String(a.enabled === true); })"), "false", "it starts switched off");

            openPage("/vulnerable", "#%3Cimg%20src%3Dx%3Exsstrace0");
            Expect.equal(findings(worker), "{}", "off: a page that puts the marker into innerHTML is not reported");

            Expect.equal(eval(worker, "setOn(true).then(function () { return 'done'; })"), "done", "switched on");
            Expect.equal(eval(worker, "chrome.action.getBadgeText({}).then(function (t) { return t; })"), "ON", "the icon says so");

            openPage("/safe", "#%3Cimg%20src%3Dx%3Exsstrace1");
            openPage("/vulnerable", "#%3Cimg%20src%3Dx%3Exsstrace2");
            JsonValue found = null;
            long end = System.currentTimeMillis() + 30_000;
            while (found == null && System.currentTimeMillis() < end) {
                JsonValue all = JsonValue.parse(findings(worker));
                for (String key : all.keys()) if (key.startsWith("findings:") && !all.get(key).asArray().isEmpty()) found = all.get(key);
                if (found == null) Thread.sleep(100);
            }
            Expect.notNull(found, "a finding arrives once the tracer is on");
            Expect.equal(found.asArray().size(), 1, "one: the safe page and the page's own made-up report added none");
            JsonValue f = found.at(0);
            Expect.equal(f.get("sink").asString(), "innerHTML", "where it went");
            Expect.isTrue(f.get("value").asString().contains("xsstrace2"), "the text: " + f.get("value").asString());
            Expect.isTrue(f.get("url").asString().contains("/vulnerable"), "the page");
            Expect.isTrue(f.get("stack").asString().contains("vulnerable"), "the script that did it: " + f.get("stack").asString());
            Expect.isFalse(f.get("stack").asString().contains("hook.js"), "starting at the page's own call, not the tracer's: " + f.get("stack").asString());
            Expect.isTrue(f.get("top").asBoolean(), "in the top page");

            panel(worker, found.at(0), tabKey(worker));
            Expect.equal(eval(worker, "chrome.storage.local.get('enabled').then(function (a) { return String(a.enabled === true); })"), "false", "switched off again, from the panel");
            Expect.equal(eval(worker, "chrome.action.getBadgeText({}).then(function (t) { return t === '' ? 'blank' : t; })"), "blank", "the icon says so");
            int before = JsonValue.parse(findings(worker)).keys().size();
            openPage("/vulnerable", "#%3Cimg%20src%3Dx%3Exsstrace3");
            Expect.equal(JsonValue.parse(findings(worker)).keys().size(), before, "off again: nothing new is kept");
        }

        @Override public void close() {
            for (Cdp c : open) { try { c.close(); } catch (RuntimeException ignored) { } }
            process.destroy();
            try { process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (process.isAlive()) process.destroyForcibly();
            web.stop(0);
        }
    }
}
