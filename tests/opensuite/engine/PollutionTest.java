package opensuite.engine;

import opensuite.gate.Pollution;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/**
 * Server-side parameter pollution: what the shape of a response is, and when a probe that ends a value early or adds a
 * parameter to it is told apart from one that only changes a word.
 */
public final class PollutionTest {

    private static final String PROFILE = "{\"name\":\"ann\",\"email\":\"a@x.test\",\"role\":\"user\"}";
    private static final String PUBLIC = "{\"name\":\"ann\"}";

    private static Pollution.Shape json(int status, String body, String... erase) {
        return Pollution.shape(status, "application/json; charset=utf-8", body, erase);
    }

    public void run() {
        Harness.suite("server-side parameter pollution");

        Harness.test("a JSON response is its keys, wherever they sit and whatever their values", () -> {
            Pollution.Shape a = json(200, "{\"user\":{\"id\":1,\"tags\":[{\"k\":\"a\"}]},\"ok\":true}");
            Pollution.Shape b = json(200, "{\"user\":{\"id\":99,\"tags\":[{\"k\":\"zzz\"},{\"k\":\"y\"}]},\"ok\":false}");
            Pollution.Shape c = json(200, "{\"user\":{\"id\":1},\"ok\":true}");
            Expect.isTrue(a.sameAs(b), "the same keys with other values and another number of items");
            Expect.isFalse(a.sameAs(c), "a key fewer");
        });

        Harness.test("a brace or a key inside a string is not read as structure", () -> {
            Pollution.Shape a = json(200, "{\"msg\":\"} {\\\"fake\\\": 1}\",\"ok\":1}");
            Pollution.Shape b = json(200, "{\"msg\":\"hello\",\"ok\":1}");
            Expect.isTrue(a.sameAs(b), "only msg and ok");
        });

        Harness.test("a page is its tags and its size to the nearest doubling", () -> {
            Pollution.Shape a = Pollution.shape(200, "text/html", "<html><body><h1>Hi</h1><p>one</p></body></html>");
            Pollution.Shape b = Pollution.shape(200, "text/html", "<html><body><h1>Yo</h1><p>two</p></body></html>");
            Pollution.Shape c = Pollution.shape(200, "text/html", "<html><body><h1>Error</h1><pre>stack</pre></body></html>");
            Expect.isTrue(a.sameAs(b), "other words");
            Expect.isFalse(a.sameAs(c), "other tags");
            Expect.isFalse(a.sameAs(Pollution.shape(404, "text/html", "<html><body><h1>Hi</h1><p>one</p></body></html>")), "another status");
        });

        Harness.test("what the probe put in the page is taken out first, so a reflection is not a change", () -> {
            Pollution.Shape plain = Pollution.shape(200, "text/html", "<p>You searched for ann</p>");
            Pollution.Shape echoed = Pollution.shape(200, "text/html", "<p>You searched for annzqxwvbnm</p>", "zqxwvbnm");
            Expect.isTrue(plain.sameAs(echoed), "the echo of the probe is gone");
            Pollution.Shape json = Pollution.shape(200, "application/json", "{\"q\":\"ann%23zqxwvbnm\"}", "zqxwvbnm");
            Expect.isTrue(json.sameAs(Pollution.shape(200, "application/json", "{\"q\":\"ann\"}")), "also in a value that is not a key");
        });

        Harness.test("a value that ends at the probe, whatever follows it, is a truncation", () -> {
            Pollution.Shape base = json(200, PROFILE), control = json(200, PROFILE);
            Pollution.Shape cut = json(200, PUBLIC);
            Pollution.Finding f = Pollution.judge("truncation", base, base, control, base, cut, cut);
            Expect.notNull(f, "found");
            Expect.equal(f.kind(), "truncation", "kind");
            Expect.isTrue(f.detail().contains("email") && f.detail().contains("keys"), "the difference is said, with the keys it lost: " + f.detail());
        });

        Harness.test("nothing is found when plain text does the same, or the page is not steady, or the probes disagree", () -> {
            Pollution.Shape base = json(200, PROFILE), cut = json(200, PUBLIC);
            Expect.isNull(Pollution.judge("truncation", base, base, cut, base, cut, cut), "plain text already changes it: the change is not the probe's");
            Expect.isNull(Pollution.judge("truncation", base, json(200, PUBLIC), base, base, cut, cut), "two plain requests already differ");
            Expect.isNull(Pollution.judge("truncation", base, base, base, base, cut, json(500, "{\"error\":1}")), "the two probes do not agree");
            Expect.isNull(Pollution.judge("truncation", base, base, base, base, base, base), "no change at all");
        });

        Harness.test("a firewall's refusal is not the server building another request", () -> {
            Pollution.Shape base = json(200, PROFILE), refused = Pollution.shape(403, "text/html", "<html><body>Blocked</body></html>");
            Expect.isNull(Pollution.judge("injection", base, base, base, base, refused, refused), "403");
            Expect.isNull(Pollution.judge("injection", base, base, base, base, Pollution.shape(429, "text/plain", "slow down"), Pollution.shape(429, "text/plain", "slow down")), "429");
            Pollution.Shape failed = json(500, "{\"error\":\"upstream\"}");
            Expect.notNull(Pollution.judge("injection", base, base, base, base, failed, failed), "a failure of the server behind is");
        });

        Harness.test("a page that refuses any odd character the same way is not building another request", () -> {
            Pollution.Shape base = json(200, PROFILE), invalid = json(400, "{\"error\":\"letters only\"}");
            Expect.isNull(Pollution.judge("truncation", base, base, base, invalid, invalid, invalid), "the odd character got the same answer");
            Expect.notNull(Pollution.judge("truncation", base, base, base, base, invalid, invalid), "while an odd character that is let through is not that");
        });

        Harness.test("what a probe added is taken out of the page in every form the page may give it back, so the size is the page's", () -> {
            String[] forms = Pollution.forms("&zqaaa=zqbbb");
            for (int i = 1; i < forms.length; i++) Expect.isTrue(forms[i - 1].length() >= forms[i].length(), "longest first");
            java.util.List<String> all = java.util.List.of(forms);
            Expect.isTrue(all.contains("&zqaaa=zqbbb") && all.contains("%26zqaaa%3Dzqbbb") && all.contains("&amp;zqaaa=zqbbb"), "as sent, encoded and escaped: " + all);
            String page = "<p>" + "x".repeat(29) + "</p>";                 // 36 characters
            Pollution.Shape plain = Pollution.shape(200, "text/html", page);
            Pollution.Shape echoed = Pollution.shape(200, "text/html", page.replace("</p>", "&amp;zqaaa=zqbbb</p>"), forms);
            Expect.isTrue(plain.sameAs(echoed), "the page, with what was added to it taken out, is the page");
            Pollution.Shape hash = Pollution.shape(200, "text/html", page.replace("</p>", "#zqccc</p>"), Pollution.forms("#zqccc"));
            Expect.isTrue(plain.sameAs(hash), "also the # and its text");
        });

        Harness.test("a body that is not an object is told apart by its size, and a difference is described", () -> {
            Pollution.Shape small = json(200, "[1,2]"), large = json(200, "[" + "1,".repeat(40) + "1]");
            Expect.isFalse(small.sameAs(large), "a list of two and a list of forty");
            Expect.isTrue(Pollution.describe(json(200, PROFILE), json(500, PROFILE)).contains("500"), "a status");
            Expect.isTrue(Pollution.describe(json(200, PROFILE), Pollution.shape(200, "text/html", "<p>")).contains("text/html"), "a kind of content");
            Expect.isTrue(Pollution.describe(json(200, PROFILE), json(200, PUBLIC)).contains("email"), "the keys");
        });

        Harness.test("a huge or malformed body is shaped without trouble, and to the same shape each time", () -> {
            StringBuilder deep = new StringBuilder();
            for (int i = 0; i < 20000; i++) deep.append("{\"a\":");
            String[] bodies = { deep.toString(), "{\"a\":\"unterminated", "[1,2,{\"x\":[}", "<".repeat(100000), "{\"k\":1,".repeat(50000) + "}" };
            for (String body : bodies) {
                Pollution.Shape a = Pollution.shape(200, "application/json", body);
                Expect.notNull(a, "a shape");
                Expect.isTrue(a.sameAs(Pollution.shape(200, "application/json", body)), "the same each time");
                Expect.isTrue(a.structure().length() < 20000, "a bounded shape: " + a.structure().length());
            }
            Expect.equal(Pollution.shape(200, null, null).status(), 200, "nothing at all");
        });
    }
}
