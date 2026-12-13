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

    /** The id the add-on has in every profile: what its manifest's key gives. Written out here, so changing the key is a decision and not an accident. */
    static final String EXTENSION_ID = "idkpkfiampgjnhfhoflcmjgfkjgcgkld";

    /** The id Chromium gives an add-on with the key in this folder's manifest: the first half of the key's SHA-256, each hex digit written as a letter from a to p. */
    private static String extensionId(Path folder) throws Exception {
        String key = JsonValue.parse(Files.readString(folder.resolve("manifest.json"))).get("key").asString();
        byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(java.util.Base64.getDecoder().decode(key));
        StringBuilder id = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            id.append((char) ('a' + ((hash[i] >> 4) & 0xf))).append((char) ('a' + (hash[i] & 0xf)));
        }
        return id.toString();
    }

    private static Path temp(String name) throws IOException {
        Path p = Files.createTempDirectory(name);
        toDelete.add(p);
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

        test("the add-on is written out whole, to a folder of its own name, and again unchanged", () -> {
            Path root = temp("opensuite-addons");
            Path folder = BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root);
            Expect.equal(folder, root.resolve("dom-xss-tracer"), "named for the add-on and nothing more, so the browser sees the same add-on after an update");
            for (String f : BrowserAddons.DOM_XSS_TRACER.files()) Expect.isTrue(Files.isRegularFile(folder.resolve(f)), f + " is there");
            Expect.equal(BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root), folder, "the same folder the second time");
            long stamp = Files.getLastModifiedTime(folder.resolve("hook.js")).toMillis();
            BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root);
            Expect.equal(Files.getLastModifiedTime(folder.resolve("hook.js")).toMillis(), stamp, "an unchanged file is not written again");
        });

        test("the add-on has a fixed identity: its manifest carries a key, which gives the same extension id in every browser profile", () -> {
            Path source = Path.of("src/opensuite/proxy/addons/dom-xss-tracer");
            if (!Files.isDirectory(source)) return;
            Expect.equal(extensionId(source), EXTENSION_ID, "the id the key gives");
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

        test("a file that was changed, removed or replaced by a link is put right, and one that is not the add-on's is removed", () -> {
            Path root = temp("opensuite-addons-repair");
            Path folder = BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root);
            byte[] hook = Files.readAllBytes(folder.resolve("hook.js"));
            Files.writeString(folder.resolve("hook.js"), "alert(1)");
            Files.delete(folder.resolve("relay.js"));
            Path outside = temp("opensuite-addons-outside").resolve("target.js");
            Files.writeString(outside, "untouched");
            Files.delete(folder.resolve("panel.js"));
            try { Files.createSymbolicLink(folder.resolve("panel.js"), outside); } catch (UnsupportedOperationException | IOException noLinks) { /* a system without links has nothing to guard */ }
            Files.writeString(folder.resolve("left-over.js"), "from an earlier version");
            Path other = Files.createDirectories(root.resolve("another-addon"));
            BrowserAddons.install(BrowserAddons.DOM_XSS_TRACER, root);
            Expect.isTrue(java.util.Arrays.equals(Files.readAllBytes(folder.resolve("hook.js")), hook), "the changed file is as shipped");
            Expect.isTrue(Files.isRegularFile(folder.resolve("relay.js")), "the removed file is back");
            Expect.isFalse(Files.isSymbolicLink(folder.resolve("panel.js")), "the link is gone");
            Expect.equal(Files.readString(outside), "untouched", "what the link pointed at was not written to");
            Expect.isFalse(Files.exists(folder.resolve("left-over.js")), "a file of an earlier version is removed");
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

        test("the browser is started with the add-on unless the setting is off", () -> {
            Path root = temp("opensuite-addons-flags");
            Settings on = new Settings();
            on.remove(BrowserAddons.DOM_XSS_TRACER.settingsKey());   // settings are shared through the user's preferences: start from the default
            List<String> flags = BrowserAddons.flags(on, root);
            Expect.equal(flags, List.of("--load-extension=" + root.toAbsolutePath().resolve("dom-xss-tracer")), "one flag, naming the folder");
            Expect.equal(BrowserAddons.flags(null, root).size(), 1, "with no settings it is on, as it is by default");
            Settings off = new Settings();
            off.setBool(BrowserAddons.DOM_XSS_TRACER.settingsKey(), false);
            try {
                Expect.isTrue(BrowserAddons.flags(off, root).isEmpty(), "off: no flag");
            } finally {
                off.remove(BrowserAddons.DOM_XSS_TRACER.settingsKey());
            }
            Path file = Files.createTempFile("opensuite-addons-file", ".tmp");
            file.toFile().deleteOnExit();
            Expect.isTrue(BrowserAddons.flags(on, file.resolve("sub")).isEmpty(), "a folder that cannot be made: left out, and the browser still starts");
        });

        test("a folder with a comma in its name is not used, since the flag would split on it", () -> {
            Settings on = new Settings();
            on.remove(BrowserAddons.DOM_XSS_TRACER.settingsKey());
            Path comma = temp("opensuite-addons-comma").resolve("Doe, Jane");
            List<String> flags = BrowserAddons.flags(on, comma);
            Expect.equal(flags.size(), 1, "the add-on is still loaded, from the temporary folder");
            Expect.isFalse(flags.get(0).contains(","), "from a folder with no comma: " + flags.get(0));
            Expect.isFalse(Files.exists(comma), "and nothing was written to the one with the comma");
            String tmp = System.getProperty("java.io.tmpdir");
            System.setProperty("java.io.tmpdir", comma.toString());
            try {
                Expect.isTrue(BrowserAddons.flags(on, comma).isEmpty(), "with no folder free of a comma to use, it is left out");
            } finally {
                System.setProperty("java.io.tmpdir", tmp);
            }
        });

        test("the add-on loads in the bundled browser, traces text that reaches a sink once switched on, and stays quiet when it is off", () -> {
            File browser = EmbeddedBrowser.bundledBrowser();
            if (browser == null) return;   // needs the Chromium that ships with the product
            try (AddonBrowser b = new AddonBrowser(browser)) { b.runScenario(); }
        });
    }

    // ---- a real browser with the add-on ----

    private static final String VULNERABLE = "<!doctype html><title>v</title><div id=o></div><script>"
            + "document.getElementById('o').innerHTML = decodeURIComponent(location.hash.slice(1));"
            + "window.done = true;</script>";
    private static final String SAFE = "<!doctype html><title>s</title><div id=o></div><script>"
            + "document.getElementById('o').textContent = decodeURIComponent(location.hash.slice(1)); window.done = true;</script>";
    /** One page for the many places text can go: the address says which, and the fragment is the text. */
    private static final String SINKS = "<!doctype html><title>k</title><div id=o></div><script>"
            + "var t = decodeURIComponent(location.hash.slice(1)), o = document.getElementById('o'), kind = new URLSearchParams(location.search).get('kind');"
            + "if (kind === 'script') { var s = document.createElement('script'); s.textContent = 'window.ranScript = 1; //' + t; document.body.appendChild(s); }"
            + "else if (kind === 'shadow') o.attachShadow({mode: 'open'}).innerHTML = t;"
            + "else if (kind === 'sethtml') o.setHTMLUnsafe(t);"
            + "else if (kind === 'write') document.write('<p>' + t);"
            + "else if (kind === 'adjacent') o.insertAdjacentHTML('beforeend', t);"
            + "else if (kind === 'attribute') o.setAttribute('onclick', t);"
            + "else if (kind === 'object') document.write({ toString: function () { window.toStrings = (window.toStrings || 0) + 1; return '<p>x'; } });"
            + "else if (kind === 'flood') { for (var j = 0; j < 130; j++) window.dispatchEvent(new CustomEvent('dom-xss-tracer', { detail: JSON.stringify({ sink: 'innerHTML', value: 'xsstrace-flood-' + j, stack: '', url: '', top: true }) })); }"
            + "else if (kind === 'forged') { window.dispatchEvent(new CustomEvent('dom-xss-tracer', { detail: JSON.stringify({ sink: 'innerHTML', value: 'xsstrace-forged', stack: 'at trusted.js:1', url: 'https://bank.example/', top: false }) })); "
            + "  for (var i = 0; i < 150; i++) window.dispatchEvent(new CustomEvent('dom-xss-tracer', { detail: 'not a finding ' + i })); "
            + "  window.dispatchEvent(new CustomEvent('dom-xss-tracer', { detail: JSON.stringify({ sink: 'innerHTML', value: 'xsstrace-after-junk', stack: '', url: '', top: true }) })); }"
            + "window.done = true;</script>";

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
            web.createContext("/sinks", ex -> page(ex, SINKS));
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
            Expect.equal(eval(worker, "chrome.storage.session.get(null).then(function (a) { return JSON.stringify(a); })"), "{\"tabs\":[]}", "and what is kept, and the tab is no longer counted");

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

        /** The add-on's findings for every tab, parsed. */
        private JsonValue kept(Cdp worker) { return JsonValue.parse(findings(worker)); }

        /** All findings kept, for every tab, in the order the add-on has them. */
        private List<JsonValue> allFindings(Cdp worker) {
            List<JsonValue> out = new ArrayList<>();
            JsonValue all = kept(worker);
            for (String key : all.keys()) if (key.startsWith("findings:")) out.addAll(all.get(key).asArray());
            return out;
        }

        /** Waits until a finding from this sink is kept, and returns it. */
        private JsonValue awaitFinding(Cdp worker, String sink, String valueHas) throws Exception {
            long end = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < end) {
                for (JsonValue f : allFindings(worker)) if (f.get("sink").asString().equals(sink) && f.get("value").asString().contains(valueHas)) return f;
                Thread.sleep(50);
            }
            throw new AssertionError("no " + sink + " finding with " + valueHas + "; kept: " + findings(worker));
        }

        private String hookIn(String ws) { return eval(connect(ws), "String(window.__domXssTracer)"); }

        void runScenario() throws Exception {
            Cdp worker = connect(target("service_worker", "chrome-extension://"));
            Expect.equal(eval(worker, "chrome.runtime.id"), EXTENSION_ID, "the add-on is loaded, with its fixed identity");
            Expect.equal(eval(worker, "chrome.runtime.getManifest().name"), "DOM XSS tracer", "the add-on is loaded in the browser");
            Expect.equal(eval(worker, "chrome.storage.local.get('enabled').then(function (a) { return String(a.enabled === true); })"), "false", "it starts switched off");

            String offPage = openPage("/vulnerable", "#%3Cimg%20src%3Dx%3Exsstrace0");
            Expect.equal(hookIn(offPage), "undefined", "off: the hook is not in the page");
            Expect.equal(findings(worker), "{}", "off: nothing is kept");
            // The gate, directly: a report that reaches the add-on while it is off (from a page the hook was in before it was switched off) is dropped.
            eval(worker, "addFinding(1, { sink: 'innerHTML', value: 'xsstrace', stack: '', url: 'http://x/', top: true }).then(function () { return 'x'; })");
            Expect.equal(findings(worker), "{}", "off: a report is dropped");

            Expect.equal(eval(worker, "setOn(true).then(function () { return 'done'; })"), "done", "switched on");
            Expect.equal(eval(worker, "chrome.action.getBadgeText({}).then(function (t) { return t; })"), "ON", "the icon says so");

            String safe = openPage("/safe", "#%3Cimg%20src%3Dx%3Exsstrace1");
            Expect.equal(hookIn(safe), "true", "on: the hook is in the page");
            openPage("/vulnerable", "#%3Cimg%20src%3Dx%3Exsstrace2");
            JsonValue f = awaitFinding(worker, "innerHTML", "xsstrace2");
            Expect.equal(allFindings(worker).size(), 1, "one: the page that sets text as text added none");
            Expect.isTrue(f.get("value").asString().contains("<img src=x>"), "the text: " + f.get("value").asString());
            Expect.isTrue(f.get("url").asString().contains("/vulnerable"), "the page");
            Expect.isTrue(f.get("stack").asString().contains("vulnerable"), "the script that did it: " + f.get("stack").asString());
            Expect.isFalse(f.get("stack").asString().contains("hook.js"), "starting at the page's own call, not the tracer's: " + f.get("stack").asString());
            Expect.isTrue(f.get("top").asBoolean(), "in the top page");

            // Every kind of place text can go that the tracer says it watches.
            String[][] places = {
                {"script", "script.textContent"}, {"shadow", "shadowRoot.innerHTML"}, {"sethtml", "setHTMLUnsafe"},
                {"write", "document.write"}, {"adjacent", "insertAdjacentHTML"}, {"attribute", "setAttribute"}};
            for (String[] place : places) {
                String marker = "xsstrace-" + place[0];
                openPage("/sinks?kind=" + place[0], "#%3Cb%3E" + marker);
                Expect.notNull(awaitFinding(worker, place[1], marker), place[1] + " is traced");
            }
            String objectPage = openPage("/sinks?kind=object", "");
            Expect.equal(eval(connect(objectPage), "String(window.toStrings)"), "1", "an object given to document.write has its toString run once, as it would without the tracer");

            // A page can raise the tracer's own event. What it says about itself is not taken: the address and whether it is the top page are the frame's.
            openPage("/sinks?kind=forged", "");
            JsonValue forged = awaitFinding(worker, "innerHTML", "xsstrace-forged");
            Expect.isTrue(forged.get("url").asString().contains("/sinks"), "the address is the page's, not the one the page claimed: " + forged.get("url").asString());
            Expect.isTrue(forged.get("top").asBoolean(), "so is whether it is the top page");
            Expect.notNull(awaitFinding(worker, "innerHTML", "xsstrace-after-junk"), "150 reports that are not findings do not use up the limit for the one that is");

            // A page cannot flood the add-on: a frame is heard for at most a hundred reports in a window, in the order it made them.
            openPage("/sinks?kind=flood", "");
            Expect.notNull(awaitFinding(worker, "innerHTML", "xsstrace-flood-99"), "the first hundred are heard");
            eval(worker, "later(function () { }).then(function () { return 'x'; })");   // what the add-on has been sent is now kept
            boolean beyond = false;
            for (JsonValue each : allFindings(worker)) if (each.get("value").asString().equals("xsstrace-flood-100")) beyond = true;
            Expect.isFalse(beyond, "and the hundred and first is not");

            // What is kept stays small: a tab's findings are capped, the tabs are capped, and the one reported on longest ago goes first.
            eval(worker, "(async function () { for (let t = 101; t <= 140; t++) { await addFinding(t, { sink: 'innerHTML', value: 'xsstrace' + 'y'.repeat(480), stack: 's'.repeat(900), url: 'u'.repeat(480), top: true }); "
                    + "if (t === 105) await addFinding(101, { sink: 'innerHTML', value: 'xsstrace-again', stack: '', url: 'http://x/', top: true }); } return 'x'; })()");
            JsonValue stored = kept(worker);
            int tabs = 0;
            for (String key : stored.keys()) if (key.startsWith("findings:")) tabs++;
            Expect.equal(tabs, 15, "at most fifteen tabs are kept");
            Expect.isFalse(stored.keys().contains("findings:101"), "the tab reported on longest ago is the one that goes (101 was reported on again at 105, and was dropped after 120 others)");
            Expect.isTrue(stored.keys().contains("findings:140"), "and the newest stays");
            String many = eval(worker, "(async function () { for (let i = 0; i < 80; i++) await addFinding(500, { sink: 'innerHTML', value: 'xsstrace' + i, stack: '', url: 'http://x/', top: true }); const a = await chrome.storage.session.get('findings:500'); return String(a['findings:500'].length) + ':' + a['findings:500'][0].value; })()");
            Expect.equal(many, "50:xsstrace30", "a tab keeps its newest fifty");
            Expect.isTrue(Long.parseLong(eval(worker, "chrome.storage.session.getBytesInUse(null).then(function (n) { return String(n); })")) < 2_000_000, "and the whole is far inside what session storage allows");
            eval(worker, "chrome.storage.session.clear().then(function () { return 'x'; })");
            eval(worker, "addFinding(77, { sink: 'innerHTML', value: 'xsstrace-panel', stack: 'at page.js:1', url: 'http://127.0.0.1/vulnerable', top: true }).then(function () { return 'x'; })");

            panel(worker, awaitFinding(worker, "innerHTML", "xsstrace-panel"), "findings:77");
            Expect.equal(eval(worker, "chrome.storage.local.get('enabled').then(function (a) { return String(a.enabled === true); })"), "false", "switched off again, from the panel");
            Expect.equal(eval(worker, "chrome.action.getBadgeText({}).then(function (t) { return t === '' ? 'blank' : t; })"), "blank", "the icon says so");
            String offAgain = openPage("/vulnerable", "#%3Cimg%20src%3Dx%3Exsstrace3");
            Expect.equal(hookIn(offAgain), "undefined", "off again: the hook is not in a new page");
            Expect.equal(allFindings(worker).size(), 0, "and nothing new is kept");
        }

        @Override public void close() {
            for (Cdp c : open) { try { c.close(); } catch (RuntimeException ignored) { } }
            process.descendants().forEach(ProcessHandle::destroy);
            process.destroy();
            try { process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (process.isAlive()) process.destroyForcibly();
            web.stop(0);
            for (Path p : toDelete) delete(p);
        }
    }

    /** Created for a run and removed after it: a browser profile is tens of megabytes. */
    private static final List<Path> toDelete = new java.util.concurrent.CopyOnWriteArrayList<>();

    private static void delete(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) { /* what is left is in the temporary folder */ }
    }
}
