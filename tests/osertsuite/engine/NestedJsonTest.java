package osertsuite.engine;

import osertsuite.gate.NestedJson;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** The leaves of the JSON a parameter carries, and putting a payload in the place of one. */
public final class NestedJsonTest {

    private static List<String> paths(String text) {
        List<String> out = new ArrayList<>();
        for (NestedJson.Leaf l : NestedJson.leaves(text)) out.add(l.path());
        return out;
    }

    public void run() {
        Harness.suite("JSON inside a parameter");

        Harness.test("the leaves of an object and an array are named by their place, in the order written", () -> {
            Expect.equal(paths("{\"user\":{\"id\":7,\"name\":\"ann\"},\"tags\":[\"a\",\"b\"],\"ok\":true,\"none\":null}"),
                    List.of("user.id", "user.name", "tags[0]", "tags[1]", "ok"), "null has no value to replace");
            Expect.equal(paths("[1,[2,3],{\"k\":4}]"), List.of("[0]", "[1][0]", "[1][1]", "[2].k"), "an array at the top, and one inside it");
        });

        Harness.test("a leaf's value is its text: a string with its escapes resolved, a number or a word as written", () -> {
            List<NestedJson.Leaf> l = NestedJson.leaves("{\"s\":\"a\\\"b\\u0041\\n\",\"n\":-1.5e3,\"f\":false}");
            Expect.equal(l.get(0).value(), "a\"bA\n", "string");
            Expect.isTrue(l.get(0).string() && !l.get(1).string(), "which is a string");
            Expect.equal(l.get(1).value(), "-1.5e3", "number");
            Expect.equal(l.get(2).value(), "false", "word");
        });

        Harness.test("a payload replaces one leaf as a JSON string and leaves the rest as written, spacing and all", () -> {
            String text = "{ \"user\" : { \"id\" : 7 ,\"name\":\"ann\" }, \"tags\":[ \"a\" , \"b\" ] }";
            List<NestedJson.Leaf> l = NestedJson.leaves(text);
            Expect.equal(NestedJson.put(text, l.get(0), "1' OR '1'='1"), "{ \"user\" : { \"id\" : \"1' OR '1'='1\" ,\"name\":\"ann\" }, \"tags\":[ \"a\" , \"b\" ] }", "a number becomes a string");
            Expect.equal(NestedJson.put(text, l.get(3), "x"), "{ \"user\" : { \"id\" : 7 ,\"name\":\"ann\" }, \"tags\":[ \"a\" , \"x\" ] }", "an array element");
            Expect.equal(NestedJson.put("{\"a\":\"p\"}", NestedJson.leaves("{\"a\":\"p\"}").get(0), "q\"\\\n\t\u0001</script>"),
                    "{\"a\":\"q\\\"\\\\\\n\\t\\u0001</script>\"}", "quotes, backslashes and control characters are escaped, and nothing else");
        });

        Harness.test("what is not an object or an array, or not JSON, has no leaves", () -> {
            for (String not : new String[]{"", "plain", "7", "\"text\"", "true", "{", "[1,", "{\"a\":}", "{\"a\" 1}", "{a:1}", "[1,]", "{\"a\":1} x", "[01x]", "{\"a\":\"\\q\"}", "{\"a\":\"line\nbreak\"}", "{\"a\":1.}", "{\"a\":1e}", "[tru]"})
                Expect.equal(NestedJson.leaves(not).size(), 0, "no leaves in: " + not);
            Expect.equal(NestedJson.leaves(null).size(), 0, "nothing");
            Expect.equal(NestedJson.leaves("{}").size(), 0, "an empty object");
            Expect.equal(NestedJson.leaves("  [ ]  ").size(), 0, "an empty array");
            Expect.equal(NestedJson.leaves("  {\"a\":1}  ").size(), 1, "spacing around it is fine");
        });

        Harness.test("a text too long, too deep or with too much in it is left as one value, and one with many leaves gives the first ones", () -> {
            Expect.equal(NestedJson.MAX_LEAVES, ScanConfig.MOST_NESTED_LEAVES, "the app and the add-on say the same number");
            Expect.equal(NestedJson.leaves("[\"" + "x".repeat(NestedJson.MAX_LENGTH) + "\"]").size(), 0, "too long");
            Expect.equal(NestedJson.leaves("[".repeat(NestedJson.MAX_DEPTH + 2) + "]".repeat(NestedJson.MAX_DEPTH + 2)).size(), 0, "empty and too deep");
            Expect.equal(NestedJson.leaves("[".repeat(NestedJson.MAX_DEPTH + 2) + "1" + "]".repeat(NestedJson.MAX_DEPTH + 2)).size(), 0, "too deep");
            Expect.equal(NestedJson.leaves("[".repeat(NestedJson.MAX_DEPTH) + "1" + "]".repeat(NestedJson.MAX_DEPTH)).size(), 1, "as deep as allowed");
            StringBuilder many = new StringBuilder("[");
            for (int i = 0; i < NestedJson.MAX_LEAVES * 4; i++) many.append(i == 0 ? "" : ",").append(i);
            List<NestedJson.Leaf> got = NestedJson.leaves(many.append("]").toString());
            Expect.equal(got.size(), NestedJson.MAX_LEAVES, "the first ones, not none");
            Expect.equal(got.get(got.size() - 1).path(), "[" + (NestedJson.MAX_LEAVES - 1) + "]", "in the order written");
            StringBuilder members = new StringBuilder("[");
            for (int i = 0; i <= NestedJson.MAX_WORK; i++) members.append(i == 0 ? "" : ",").append("null");
            Expect.equal(NestedJson.leaves(members.append("]").toString()).size(), 0, "more to read than allowed, though none of it is a leaf");
        });

        Harness.test("hostile text is read in a bounded time: long names deep down and many members under them", () -> {
            StringBuilder deep = new StringBuilder();
            String key = "k".repeat(20_000);
            for (int i = 0; i < 20; i++) deep.append("{\"").append(key).append("\":");
            deep.append("{");
            for (int i = 0; i < 5_000; i++) deep.append(i == 0 ? "" : ",").append("\"a").append(i).append("\":null");
            deep.append("}").append("}".repeat(20));
            long began = System.nanoTime();
            int n = NestedJson.leaves(deep.toString()).size();
            long ms = (System.nanoTime() - began) / 1_000_000;
            Expect.equal(n, 0, "no leaves");
            Expect.isTrue(ms < 2_000, "read in " + ms + " ms");
        });

        Harness.test("names that would read as another path are written in brackets, and a top-level array has no dot", () -> {
            Expect.equal(paths("{\"a.b\":1,\"a\":{\"b\":2},\"x[1]\":3,\"\":4,\"o\":{\"\":5}}"),
                    List.of("[\"a.b\"]", "a.b", "[\"x[1]\"]", "[\"\"]", "o[\"\"]"), "a dot, a bracket and an empty name");
            Expect.equal(paths("[{\"k\":1}]"), List.of("[0].k"), "an array at the top");
            Expect.equal(paths("{\"k\":1,\"k\":2}"), List.of("k", "k"), "a repeated name gives a point each");
        });

        Harness.test("what is not JSON for a strict reader is not read: leading zeros, other scripts' digits, a bad unicode escape", () -> {
            for (String not : new String[]{"[007]", "[-01]", "[\u0663]", "{\"a\":\"\\u+123\"}", "{\"a\":\"\\u-001\"}", "{\"a\":\"\\u00zz\"}", "{\"a\":\"\\u12\"}"})
                Expect.equal(NestedJson.leaves(not).size(), 0, "no leaves in: " + not);
            Expect.equal(NestedJson.leaves("[0,-0,0.5,10]").size(), 4, "a zero, and numbers that start with one, are numbers");
            Expect.equal(NestedJson.leaves("{\"a\":\"\\u00e9\\uABCD\"}").get(0).value(), "\u00e9\uABCD", "hex digits of either case");
        });
    }
}
