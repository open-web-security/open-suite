package opensuite.engine;

import opensuite.spider.Cdp.JsonValue;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/** The YAML an API definition is written in, read as JSON: what it accepts, what it keeps exactly, and what it refuses by line. */
public final class YamlToJsonTest {

    private static String json(String yaml) { return YamlToJson.toJson(yaml); }

    private static void refused(String yaml, String mentions) {
        try {
            json(yaml);
            throw new AssertionError("accepted: " + yaml);
        } catch (YamlToJson.YamlException e) {
            Expect.isTrue(e.getMessage().startsWith("line "), "names a line: " + e.getMessage());
            Expect.isTrue(e.getMessage().contains(mentions), "says '" + mentions + "': " + e.getMessage());
        }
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
        Harness.suite("yaml to json");

        test("mappings, sequences and scalars of every kind", () -> {
            Expect.equal(json("a: 1\nb: x y\nc: true\nd: null\ne: ~\nf: 1.5e3\ng: '007'\nh: \"q\\n\"\n"),
                    "{\"a\":1,\"b\":\"x y\",\"c\":true,\"d\":null,\"e\":null,\"f\":1.5e3,\"g\":\"007\",\"h\":\"q\\n\"}", "scalars");
            Expect.equal(json("a:\n  - 1\n  - two\n  - key: v\n    k2: w\nb:\n- x\n- y\n"),
                    "{\"a\":[1,\"two\",{\"key\":\"v\",\"k2\":\"w\"}],\"b\":[\"x\",\"y\"]}", "a sequence inside, a sequence at the key's own indent");
            Expect.equal(json("a:\n  b:\n    c: d\n  e: f\ng: h\n"), "{\"a\":{\"b\":{\"c\":\"d\"},\"e\":\"f\"},\"g\":\"h\"}", "nesting and dedent");
            Expect.equal(json("- - 1\n  - 2\n- - 3\n"), "[[1,2],[3]]", "sequences of sequences");
            Expect.equal(json("a:\nb: 2\n"), "{\"a\":null,\"b\":2}", "a key with nothing under it is null");
        });

        test("an OpenAPI path and its operations read as the JSON reader needs them", () -> {
            String doc = "openapi: 3.0.1\ninfo:\n  title: Pets\n  version: '1'\nservers:\n  - url: https://api.example.test/v1\n"
                    + "paths:\n  /pets/{id}:\n    get:\n      summary: One pet\n      responses:\n        200:\n          description: ok\n"
                    + "    delete:\n      summary: 'Remove: it'\n  '/with space':\n    post: {}\n";
            JsonValue root = JsonValue.parse(json(doc));
            Expect.equal(root.get("openapi").asString(), "3.0.1", "a version is text, as it is written");
            Expect.equal(root.get("servers").at(0).get("url").asString(), "https://api.example.test/v1", "the server");
            JsonValue paths = root.get("paths");
            Expect.equal(String.join(",", paths.keys()), "/pets/{id},/with space", "paths with braces and a quoted one");
            Expect.equal(paths.get("/pets/{id}").get("get").get("summary").asString(), "One pet", "summary");
            Expect.equal(paths.get("/pets/{id}").get("delete").get("summary").asString(), "Remove: it", "a colon inside a quoted value");
            Expect.isTrue(paths.get("/pets/{id}").get("get").get("responses").keys().contains("200"), "a number as a key is a string key");
            Expect.isTrue(paths.get("/with space").get("post").isObject(), "an empty flow mapping");
        });

        test("flow collections, one line or several", () -> {
            Expect.equal(json("a: [1, 'x', \"y\", [2, 3], {k: v}]\nb: {x: 1, y: [a, b]}\n"),
                    "{\"a\":[1,\"x\",\"y\",[2,3],{\"k\":\"v\"}],\"b\":{\"x\":1,\"y\":[\"a\",\"b\"]}}", "one line");
            Expect.equal(json("a: [1,\n  2,\n  3]\nb: {x: 1,\n  y: 2}\nc: end\n"), "{\"a\":[1,2,3],\"b\":{\"x\":1,\"y\":2},\"c\":\"end\"}", "over lines");
            Expect.equal(json("a: []\nb: {}\n"), "{\"a\":[],\"b\":{}}", "empty ones");
        });

        test("text that runs over lines: plain, quoted and block scalars", () -> {
            Expect.equal(json("a: one\n  two\n   three\nb: x\n"), "{\"a\":\"one two three\",\"b\":\"x\"}", "a plain scalar is folded");
            Expect.equal(json("a: \"one\n  two\"\nb: 'it''s\n  here'\n"), "{\"a\":\"one two\",\"b\":\"it's here\"}", "quoted scalars are folded");
            Expect.equal(json("a: |\n  line 1\n  line 2\nb: x\n"), "{\"a\":\"line 1\\nline 2\\n\",\"b\":\"x\"}", "literal, clipped");
            Expect.equal(json("a: |-\n  keep\nb: |+\n  more\n\nc: x\n"), "{\"a\":\"keep\",\"b\":\"more\\n\\n\",\"c\":\"x\"}", "strip and keep");
            Expect.equal(json("a: >\n  folded\n  text\n\n  next\nb: x\n"), "{\"a\":\"folded text\\nnext\\n\",\"b\":\"x\"}", "folded");
            Expect.equal(json("a: |\n  x:\n    # not a comment\n  - not a sequence\nb: 1\n"), "{\"a\":\"x:\\n  # not a comment\\n- not a sequence\\n\",\"b\":1}", "a block scalar keeps its text as written");
        });

        test("comments, blank lines and document markers", () -> {
            Expect.equal(json("# top\n---\na: 1   # trailing\n\n# between\nb: 'x # not a comment'\nc: x#y\n...\n"),
                    "{\"a\":1,\"b\":\"x # not a comment\",\"c\":\"x#y\"}", "comments only where YAML has them");
            Expect.equal(json("a: 1\n---\nb: 2\n"), "{\"a\":1}", "the first document is read");
            Expect.equal(json(""), "{}", "nothing");
            Expect.equal(json("# only a comment\n"), "{}", "only a comment");
            Expect.equal(json("\uFEFFa: 1\r\nb: 2\r\n"), "{\"a\":1,\"b\":2}", "a byte order mark and Windows line ends");
        });

        test("non-ASCII text, escapes and what JSON needs escaped come through exactly", () -> {
            JsonValue v = JsonValue.parse(json("a: caf\u00e9 \u65e5\u672c\nb: \"\\u00e9\\x41\\\"\\\\\"\nc: 'say \"hi\"'\nd: \"tab\\there\"\n"));
            Expect.equal(v.get("a").asString(), "caf\u00e9 \u65e5\u672c", "non-ASCII");
            Expect.equal(v.get("b").asString(), "\u00e9A\"\\", "escapes");
            Expect.equal(v.get("c").asString(), "say \"hi\"", "quotes inside quotes");
            Expect.equal(v.get("d").asString(), "tab\there", "a tab escape");
            Expect.equal(json("a: \"\u0001\"\n").contains("\\u0001"), true, "a control character is escaped in the JSON");
        });

        test("what it cannot read faithfully is refused, naming the line", () -> {
            refused("a: &x 1\nb: *x\n", "anchors");
            refused("a: *x\n", "anchors");
            refused("a: !!str 1\n", "tags");
            refused("<<: {a: 1}\n", "merge");
            refused("? complex\n: value\n", "key");
            refused("a: 1\na: 2\n", "twice");
            refused("a:\n\tb: 1\n", "tab");
            refused("a: 1\n  b: 2\n", "indentation");
            refused("a: [1, 2\n", "bracket");
            refused("a: \"never closed\n", "quote");
            refused("a: {x: 1,, y: 2}\n", "empty entry");
            refused("a: 'x' y\n", "after a quoted");
            refused("a: |q\n  x\n", "block scalar");
            refused("a: 1\nplain line\n", "expected a key");
            refused("a: \"\\q\"\n", "escape");
        });

        test("nesting beyond the limit is refused rather than overflowing the stack", () -> {
            StringBuilder deep = new StringBuilder();
            for (int i = 0; i < 200; i++) deep.append("  ".repeat(i)).append("k").append(i).append(":\n");
            refused(deep.toString(), "nesting");
            refused("a: " + "[".repeat(500) + "]".repeat(500) + "\n", "nesting");
            StringBuilder ok = new StringBuilder();
            for (int i = 0; i < 40; i++) ok.append("  ".repeat(i)).append("k").append(i).append(":\n");
            ok.append("  ".repeat(40)).append("v: 1\n");
            Expect.isTrue(json(ok.toString()).endsWith("{\"v\":1}" + "}".repeat(40)), "forty levels are fine");
        });

        test("a quoted scalar over lines folds as YAML folds it, and the same escapes work in flow collections", () -> {
            Expect.equal(json("a: \"x\n\n  y\"\n"), "{\"a\":\"x\\ny\"}", "a blank line is a line feed");
            Expect.equal(json("a: \"x\\\n  y\"\n"), "{\"a\":\"xy\"}", "an escaped line break joins with nothing");
            Expect.equal(json("a: \"say # hi\n  there # still\" # a comment\n"), "{\"a\":\"say # hi there # still\"}", "a # inside quotes is text, over lines too");
            Expect.equal(json("a: [\"caf\\u00e9\", 'x # y', \"a\\0b\"]\n"), "{\"a\":[\"caf\u00e9\",\"x # y\",\"a\\u0000b\"]}", "unicode and NUL escapes in a flow sequence");
            Expect.equal(json("a: [\"foo\n  bar # baz\"]\n"), "{\"a\":[\"foo bar # baz\"]}", "a comment mark inside a quote that spans lines of a flow sequence");
            Expect.equal(json("a: say 'hi # note\nb: 1\n"), "{\"a\":\"say 'hi\",\"b\":1}", "a stray quote in a plain scalar does not hide its comment");
            Expect.equal(json("\"<<\": 1\n"), "{\"<<\":1}", "a quoted << is an ordinary key");
        });

        test("an unclosed bracket or quote costs the length of the document, not its square", () -> {
            StringBuilder flow = new StringBuilder("a: [\n");
            for (int i = 0; i < 200_000; i++) flow.append("  1,\n");
            StringBuilder quote = new StringBuilder("a: \"\n");
            for (int i = 0; i < 200_000; i++) quote.append("  text\n");
            long t0 = System.nanoTime();
            refused(flow.toString(), "never closed");
            refused(quote.toString(), "never closed");
            Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 5_000, "both refused within five seconds");
            StringBuilder closed = new StringBuilder("a: [\n");
            for (int i = 0; i < 100_000; i++) closed.append("  1,\n");
            closed.append("  2]\nb: x\n");
            Expect.isTrue(json(closed.toString()).endsWith(",2],\"b\":\"x\"}"), "and a long one that does close is read");
        });

        test("damaged documents are read or refused by line, never failing any other way, and what is read is valid JSON", () -> {
            String[] pieces = {"a: 1\n", "  b: [1, {c: 'x'}]\n", "- x\n", "  - y: z\n", "k: |\n  text\n", "\"q\": \"s\\\"\n", "&", "*", "!", "{", "}", "[", "]", ": ", "- ", "#", "'", "\"", "\t", "---\n", "\n", "  ", "? ", "<<", "\\", "|", ">"};
            java.util.Random random = new java.util.Random(20261213L);
            int read = 0, refusedCount = 0;
            for (int n = 0; n < 4000; n++) {
                StringBuilder doc = new StringBuilder();
                for (int i = random.nextInt(12); i >= 0; i--) doc.append(pieces[random.nextInt(pieces.length)]);
                try {
                    JsonValue.parse(json(doc.toString()));
                    read++;
                } catch (YamlToJson.YamlException e) {
                    refusedCount++;
                }
            }
            Expect.isTrue(read > 100 && refusedCount > 100, "both outcomes happen: read " + read + ", refused " + refusedCount);
        });

        test("a large document is read in time and its text is not copied quadratically", () -> {
            StringBuilder big = new StringBuilder("paths:\n");
            for (int i = 0; i < 20_000; i++) big.append("  /p").append(i).append(":\n    get:\n      summary: s").append(i).append('\n');
            long t0 = System.nanoTime();
            JsonValue v = JsonValue.parse(json(big.toString()));
            Expect.equal(v.get("paths").keys().size(), 20_000, "every path");
            Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 10_000, "within ten seconds");
        });
    }
}
