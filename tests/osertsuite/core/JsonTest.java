package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** The one JSON writer and reader: what goes into a string, and what a document gives back. */
public final class JsonTest {

    public void run() {
        Harness.suite("shared JSON");

        Harness.test("escape writes the characters a JSON string cannot hold as they are", () -> {
            Expect.equal(Json.escape("a\"b\\c"), "a\\\"b\\\\c", "quote and backslash");
            Expect.equal(Json.escape("l1\nl2\r\t"), "l1\\nl2\\r\\t", "line breaks and tab");
            Expect.equal(Json.escape("\b\f"), "\\b\\f", "backspace and form feed");
            Expect.equal(Json.escape("a\u0001b\u001f"), "a\\u0001b\\u001f", "other control characters");
            Expect.equal(Json.escape("caf\u00e9 \u2713"), "caf\u00e9 \u2713", "text beyond ASCII stays as it is");
        });

        Harness.test("escape of nothing is empty, and quote wraps the escaped text", () -> {
            Expect.equal(Json.escape(null), "", "null");
            Expect.equal(Json.quote(null), "\"\"", "null quoted");
            Expect.equal(Json.quote("say \"hi\""), "\"say \\\"hi\\\"\"", "quoted");
        });

        Harness.test("what escape writes, the reader reads back", () -> {
            String raw = "x\"y\\z\n\u0001\u2713";
            JsonValue v = JsonValue.parse("{\"k\":\"" + Json.escape(raw) + "\"}");
            Expect.equal(v.get("k").asString(), raw, "round trip");
        });

        Harness.test("the reader finds nested values and refuses duplicate keys when asked", () -> {
            JsonValue v = JsonValue.parse("{\"a\":{\"b\":[1,true,null,\"s\"]}}");
            Expect.equal(v.get("a").get("b").asArray().size(), 4, "array length");
            boolean refused = false;
            try { JsonValue.parse("{\"a\":1,\"a\":2}", true); } catch (RuntimeException e) { refused = true; }
            Expect.isTrue(refused, "a duplicate key refused when rejecting ambiguity");
        });
    }
}
