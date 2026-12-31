package osertsuite.engine;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.fuzz.SeedsAccess;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** What the engine reads out of a page a server sends: a login form, the cookies, and the shape of a url. */
public final class PageFuzzTest {

    private static List<byte[]> urls() {
        List<byte[]> r = new ArrayList<>();
        r.add(SeedsAccess.bytes("http://example.com/x/a/b/a/c/a/d?q=a"));
        r.add(SeedsAccess.bytes("https://example.com/a/a/a/a/a/a/a/a/a/a/a/a/a/a/a/a/a/a/a/a/a"));
        r.add(SeedsAccess.bytes("/a/b/c/d/e/f/g/h/i/j/k/l/m/n/o/p/q/r/s/t/u/v/w/x/y/z#frag"));
        r.add(SeedsAccess.bytes("http://[::1]:8080/p/p/p/p?x=y#z"));
        r.add(SeedsAccess.bytes("http://example.com" + "/a".repeat(300) + "\nx"));   // long, and a line break at the end of it
        r.add(SeedsAccess.bytes(""));
        return r;
    }

    public void run() {
        Harness.suite("fuzz: what the engine reads out of a page");

        Harness.test("a login form is looked for in any page without a throw, a hang or an over-large allocation", () ->
            Fuzz.target("login-form", SeedsAccess.pages(), Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                String html = new String(new HttpMessage(input).body(), StandardCharsets.ISO_8859_1);
                HttpService svc = new HttpService("example.com", 443, true);
                LoginFlow.formIn(svc, "/login", html);
                LoginFlow.asksForPassword(html);
            }));

        Harness.test("a page built to be slow is given up on in time, not worked through", () -> {
            // Each unclosed tag makes the pattern look to the end of the page for its closing, so n tags cost n passes: a page
            // of a quarter of a megabyte kept the engine busy for many seconds.
            HttpService svc = new HttpService("example.com", 443, true);
            String forms = "<form>".repeat(100_000), inputs = "<input ".repeat(60_000), anchors = "<a href=".repeat(60_000);
            String closedForm = "<form>" + "<input ".repeat(60_000) + "</form>";   // the form is found in one pass; the inputs in it are not
            long t = System.nanoTime();
            Expect.isNull(LoginFlow.formIn(svc, "/login", forms), "no login on it");
            long ms = (System.nanoTime() - t) / 1_000_000;
            Expect.isTrue(ms < 5000, "forms: gave up in " + ms + " ms");
            t = System.nanoTime();
            Expect.isNull(LoginFlow.formIn(svc, "/login", closedForm), "no login on a form of unclosed inputs");
            ms = (System.nanoTime() - t) / 1_000_000;
            Expect.isTrue(ms < 5000, "inputs of a form: gave up in " + ms + " ms");
            t = System.nanoTime();
            Expect.isFalse(LoginFlow.asksForPassword(inputs), "no password asked for");
            ms = (System.nanoTime() - t) / 1_000_000;
            Expect.isTrue(ms < 5000, "inputs: gave up in " + ms + " ms");
            t = System.nanoTime();
            Expect.isTrue(LoginFlow.loginLinks(svc, "/", anchors).isEmpty(), "no link to a login page");
            ms = (System.nanoTime() - t) / 1_000_000;
            Expect.isTrue(ms < 5000, "links: gave up in " + ms + " ms");
        });

        Harness.test("a login page still gives its form, and the links to a login page, when the pattern has a deadline", () -> {
            HttpService svc = new HttpService("example.com", 443, true);
            Expect.notNull(LoginFlow.formIn(svc, "/login", "<form action='/in'><input name=u><input type=password name=p></form>"), "the form");
            Expect.isTrue(LoginFlow.asksForPassword("<input type=password>"), "the password field");
            Expect.equal(LoginFlow.loginLinks(svc, "/", "<a href='/account/login'>in</a><a href='/about'>x</a><a href='https://other.example/login'>y</a>"),
                    List.of("/account/login"), "the login link, on this site, and no other");
        });

        Harness.test("the cookies a response sets are learned, and its links resolved, as safely", () ->
            Fuzz.target("login-learn", SeedsAccess.pages(), Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                Map<String, String> jar = new HashMap<>();
                LoginFlow.learn(new HttpMessage(input), jar);
                HttpService svc = new HttpService("example.com", 443, true);
                String text = new String(input, StandardCharsets.ISO_8859_1);
                LoginFlow.resolve(svc, "/a/b", text);
                LoginFlow.resolve(svc, text, "../x");
            }));

        Harness.test("the name that repeats in a url, and the url with the repeats taken out, are found as safely", () ->
            Fuzz.target("loop-url", urls(), Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                String url = new String(input, StandardCharsets.ISO_8859_1);
                String name = LoopCheck.repeatedName(url);
                if (name == null) return;
                LoopCheck.shorter(url, name);
                // the pattern the engine is told to leave out is matched against every url the crawl finds
                Pattern.compile(LoopCheck.patternFor("http://example.com", name)).matcher(url).matches();
            }));
    }
}
