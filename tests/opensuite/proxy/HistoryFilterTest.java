package opensuite.proxy;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.LogEntry;
import opensuite.core.Scope;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/** The history and site map filter: its defaults, its toggles and the bar's wording. */
public final class HistoryFilterTest {

    private static final HttpService SVC = new HttpService("example.com", 443, true);

    private static LogEntry entry(String path, int status, String type) {
        LogEntry e = new LogEntry("proxy", SVC, new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: example.com\r\n\r\n")));
        if (status > 0) e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 " + status + " X\r\nContent-Type: " + type + "\r\n\r\n<p>")));
        return e;
    }

    public void run() {
        Harness.suite("history filter");

        Harness.test("Script mode: the script decides, and the quick search still applies", () -> {
            HistoryFilter f = new HistoryFilter();
            f.scriptMode = true;
            f.script = "return requestResponse.hasResponse() && requestResponse.response().statusCode() == 200;";
            Expect.isTrue(f.applyScript(), "the script compiles");
            Expect.isTrue(f.test(entry("/ok", 200, "text/html")), "200 shown");
            Expect.isFalse(f.test(entry("/gone", 404, "text/html")), "404 hidden");
            Expect.isFalse(f.test(entry("/none", 0, "")), "no response hidden");
            Expect.equal(f.summary(), "Script mode", "bar text");
            f.urlSearch = "zzz";
            Expect.isFalse(f.test(entry("/ok", 200, "text/html")), "the quick search still narrows");
            HistoryFilter thrower = new HistoryFilter();
            thrower.scriptMode = true;
            thrower.script = "throw new IllegalStateException();";
            thrower.applyScript();
            Expect.isFalse(thrower.test(entry("/ok", 200, "text/html")), "a script that throws hides the item");
        });

        Harness.test("Convert to script keeps the same items as the settings", () -> {
            HistoryFilter[] settings = { HistoryFilter.proxyDefaults(), HistoryFilter.siteMapDefaults(), new HistoryFilter() };
            settings[2].searchTerm = "Secret";
            settings[2].searchNegative = true;
            settings[2].hideWithoutResponses = true;
            settings[2].extShowOnlyOn = true;
            LogEntry[] items = {
                    entry("/app.js", 200, "application/javascript"), entry("/api/items", 200, "application/json"),
                    entry("/missing", 404, "text/html"), entry("/style.css", 200, "text/css"), entry("/x.png", 200, "image/png"),
                    entry("/index.php", 200, "text/html"), entry("/err", 500, "text/plain"), entry("/none", 0, ""),
                    entry("/a.aspx?secret=1", 302, "text/html") };
            for (HistoryFilter f : settings) {
                HistoryFilter script = f.copy();
                script.scriptMode = true;
                script.script = f.toScript();
                Expect.isTrue(script.applyScript(), "the converted script compiles:\n" + script.script);
                for (LogEntry e : items)
                    Expect.equal(script.test(e), f.test(e), e.url() + " under:\n" + script.script);
            }
        });

        Harness.test("the site map starts with its default filter", () -> {
            HistoryFilter f = HistoryFilter.siteMapDefaults();
            Expect.equal(f.summary(),
                    "Hiding not found items; hiding CSS, image and general binary content; hiding 4xx responses; hiding empty folders",
                    "bar text");
            Expect.isFalse(f.test(entry("/missing", 404, "text/html")), "404 hidden");
            Expect.isFalse(f.test(entry("/style.css", 200, "text/css")), "CSS hidden");
            Expect.isFalse(f.test(entry("/forbidden", 403, "text/html")), "4xx hidden");
            Expect.isTrue(f.test(entry("/", 200, "text/html")), "a page shows");
        });

        Harness.test("the proxy history starts with its default filter", () -> {
            HistoryFilter f = HistoryFilter.proxyDefaults();
            Expect.equal(f.summary(), "Hiding CSS and image content; hiding specific extensions", "bar text");
            Expect.isFalse(f.test(entry("/app.js", 200, "text/html")), "js extension hidden");
            Expect.isTrue(f.test(entry("/api/items", 200, "application/json")), "JSON shows");
            Expect.isTrue(f.test(entry("/missing", 404, "text/html")), "404 shows in the history");
        });

        Harness.test("scope, annotations and the clear text", () -> {
            HistoryFilter f = new HistoryFilter();
            Expect.equal(f.summary(), "Showing all items", "nothing active");
            Expect.isTrue(f.isEverything(), "everything");
            f.inScopeOnly = true;
            f.hideNotFound = true;
            f.scope = new Scope();
            Expect.equal(f.summary(), "Hiding out of scope and not found items", "joined wording");
            Expect.isFalse(f.test(entry("/", 200, "text/html")), "out of scope hidden");
            f.scope.includeUrl(SVC, "/", true);
            Expect.isTrue(f.test(entry("/", 200, "text/html")), "in scope shows");
            f.showAll();
            f.notesOnly = true;
            LogEntry noted = entry("/n", 200, "text/html");
            noted.setNotes("look here");
            Expect.isTrue(f.test(noted), "noted item shows");
            Expect.isFalse(f.test(entry("/", 200, "text/html")), "unnoted hidden");
            f.showAll();
            f.highlightedOnly = true;
            noted.setHighlight("red");
            Expect.isTrue(f.test(noted), "highlighted shows");
            Expect.isFalse(f.test(entry("/", 200, "text/html")), "plain hidden");
        });

        Harness.test("extension lists only apply when switched on", () -> {
            HistoryFilter f = new HistoryFilter();
            f.extShowOnly = "php";
            Expect.isTrue(f.test(entry("/a.html", 200, "text/html")), "list off");
            f.extShowOnlyOn = true;
            Expect.isFalse(f.test(entry("/a.html", 200, "text/html")), "list on");
            Expect.isTrue(f.test(entry("/a.php", 200, "text/html")), "listed extension shows");
        });

        Harness.test("a copy carries every setting", () -> {
            HistoryFilter f = HistoryFilter.siteMapDefaults();
            f.searchTerm = "token";
            f.searchRegex = true;
            HistoryFilter c = f.copy();
            Expect.equal(c.summary(), f.summary(), "same summary");
            Expect.equal(c.searchTerm, "token", "search term");
            Expect.isTrue(c.searchRegex, "regex flag");
        });

        Harness.test("a regex search that recurses too deep hides the item instead of throwing", () -> {
            // (.|\n)* recurses once per character in java.util.regex, so a big
            // response overflows the stack. The filter runs on the event thread.
            LogEntry big = new LogEntry("proxy", SVC, new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: example.com\r\n\r\n")));
            big.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n" + "a".repeat(200_000))));
            HistoryFilter f = new HistoryFilter();
            f.searchTerm = "(.|\\n)*z";
            f.searchRegex = true;
            Expect.isFalse(f.test(big), "no match, no throw");
        });
    }
}
