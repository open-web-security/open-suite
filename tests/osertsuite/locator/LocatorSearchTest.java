package osertsuite.locator;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.locator.LocatorSearch.Hit;
import osertsuite.locator.LocatorSearch.Options;
import osertsuite.locator.LocatorSearch.Type;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** The Locator's searches: text, comments, scripts, references and parameters. */
public final class LocatorSearchTest {

    private static final HttpService SVC = new HttpService("example.test", 80, false);

    private static LogEntry entry(String requestLine, String body, String mime) {
        LogEntry e = new LogEntry("proxy", SVC, new HttpMessage(Bytes.bytes(requestLine + " HTTP/1.1\r\nHost: example.test\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: " + mime + "\r\n\r\n" + body)));
        return e;
    }

    private static List<Hit> find(Type t, String text, boolean regex, boolean matchCase, boolean invert, LogEntry... items) {
        return LocatorSearch.search(List.of(items), new Options(t, text, regex, matchCase, invert, LocatorSearch.Parts.ALL), e -> true, () -> false);
    }

    public void run() {
        Harness.suite("locator search");

        Harness.test("a text search counts matches in the chosen parts, with case and regex options, and invert keeps the others", () -> {
            LogEntry a = entry("GET /a", "Secret secret SECRET", "text/plain"), b = entry("GET /b", "nothing", "text/plain");
            Expect.equal(find(Type.TEXT, "secret", false, false, false, a, b).get(0).count(), 3, "any case");
            Expect.equal(find(Type.TEXT, "secret", false, true, false, a, b).get(0).count(), 1, "match case");
            Expect.equal(find(Type.TEXT, "s.cret", true, false, false, a, b).size(), 1, "regex");
            List<Hit> not = find(Type.TEXT, "secret", false, false, true, a, b);
            Expect.equal(not.size(), 1, "invert");
            Expect.equal(not.get(0).entry(), b, "the one without it");
            Expect.isTrue(LocatorSearch.problem(new Options(Type.TEXT, "(", true, false, false, LocatorSearch.Parts.ALL)) != null, "a bad regex is said");
        });

        Harness.test("comments are found in HTML, in scripts and in style sheets, and a text narrows them", () -> {
            LogEntry page = entry("GET /p", "<html><!-- todo: remove admin --><script>var a=1; // hidden note\n/* block */</script>"
                    + "<style>/* css note */ a{}</style><a href=\"http://x.test/\">x</a></html>", "text/html");
            LogEntry js = entry("GET /a.js", "var x = 'http://y.test/'; // js line\n", "application/javascript");
            Expect.equal(find(Type.COMMENTS, "", false, false, false, page).get(0).count(), 4, "html, line, block, css");
            Expect.equal(find(Type.COMMENTS, "admin", false, false, false, page, js).size(), 1, "narrowed");
            Hit h = find(Type.COMMENTS, "", false, false, false, js).get(0);
            Expect.equal(h.preview(), "js line", "a js file's line comment, and not the // in the URL");
        });

        Harness.test("scripts are found: inline, files, event handlers and javascript: urls", () -> {
            LogEntry page = entry("GET /p", "<script src=\"/app.js\"></script><script>alert(1)</script>"
                    + "<button onclick=\"go()\">b</button><a href=\"javascript:void(0)\">l</a>", "text/html");
            Hit h = find(Type.SCRIPTS, "", false, false, false, page).get(0);
            Expect.equal(h.count(), 4, "file, inline, handler, url: " + h.preview());
            Expect.equal(find(Type.SCRIPTS, "alert", false, false, false, page).get(0).count(), 1, "narrowed");
        });

        Harness.test("references are the links to a url or anything beneath it, relative ones resolved against the page", () -> {
            LogEntry page = entry("GET /dir/page", "<a href=\"/api/users\">a</a><img src=\"pic.png\"><a href=\"https://cdn.other.test/x.js\">c</a>", "text/html");
            Hit api = find(Type.REFERENCES, "http://example.test/api", false, false, false, page).get(0);
            Expect.equal(api.count(), 1, "beneath the url");
            Expect.equal(api.preview(), "http://example.test/api/users", "resolved");
            Expect.equal(find(Type.REFERENCES, "http://example.test/dir/pic.png", false, false, false, page).size(), 1, "a relative link");
            Expect.equal(find(Type.REFERENCES, "https://cdn.other.test", false, false, false, page).size(), 1, "another host");
            Expect.equal(find(Type.REFERENCES, "http://example.test/ap", false, false, false, page).size(), 1, "any beneath a prefix");
            Expect.equal(find(Type.REFERENCES, "http://nowhere.test", false, false, false, page).size(), 0, "no such link");
        });

        Harness.test("a page built to be slow to search ends each search in a moment", () -> {
            LogEntry slow = entry("GET /slow", "<!--".repeat(100_000) + "<script>".repeat(50_000) + "<style>/*".repeat(50_000), "text/html");
            for (Type t : new Type[]{Type.COMMENTS, Type.SCRIPTS, Type.REFERENCES}) {
                long t0 = System.nanoTime();
                find(t, "", false, false, false, slow);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                Expect.isTrue(ms < 5000, t + " took " + ms + " ms");
            }
        });

        Harness.test("parameters are the request's, by kind, and a text narrows them", () -> {
            LogEntry a = entry("GET /a?id=7&name=bob", "x", "text/plain");
            Expect.equal(find(Type.PARAMETERS, "", false, false, false, a).get(0).count(), 2, "both");
            List<Hit> narrowed = find(Type.PARAMETERS, "bob", false, false, false, a);
            Expect.equal(narrowed.get(0).count(), 1, "narrowed");
            Expect.isTrue(narrowed.get(0).preview().contains("name=bob"), narrowed.get(0).preview());
        });

        Harness.test("the tab builds on a suite, and says what it is for", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    LocatorTool tool = new LocatorTool();
                    tool.init(new osertsuite.core.SuiteContext());
                    Expect.equal(tool.name(), "locator", "name");
                    Expect.equal(tool.tabs().length, 1, "one tab");
                });
            } catch (Exception e) { throw new AssertionError(e); }
        });

        Harness.test("items outside the scope are not looked at, and the search stops when told to", () -> {
            LogEntry a = entry("GET /a", "needle", "text/plain"), b = entry("GET /b", "needle", "text/plain");
            Options o = new Options(Type.TEXT, "needle", false, false, false, LocatorSearch.Parts.ALL);
            Expect.equal(LocatorSearch.search(List.of(a, b), o, e -> e == b, () -> false).size(), 1, "in scope only");
            Expect.equal(LocatorSearch.search(List.of(a, b), o, e -> true, () -> true).size(), 0, "stopped");
        });
    }
}
