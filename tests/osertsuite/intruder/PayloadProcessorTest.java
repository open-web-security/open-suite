package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * Tests the pure payload-processing helpers added for Intruder depth: the
 * skip-if-matches rule and the decode transforms. The case transform is covered
 * too since the generator relies on it.
 */
public final class PayloadProcessorTest {

    public void run() {
        Harness.suite("payload processing");

        Harness.test("skip-if-matches flags only payloads that match the regex", () -> {
            Expect.isTrue(PayloadProcessor.skips("<script>", "[<>]"), "angle brackets matched");
            Expect.isFalse(PayloadProcessor.skips("plain", "[<>]"), "plain payload not skipped");
            Expect.isFalse(PayloadProcessor.skips("anything", ""), "empty rule never skips");
            Expect.isFalse(PayloadProcessor.skips("anything", "("), "a bad regex never skips");
        });

        Harness.test("a payload's hash is taken over its Latin-1 bytes, and an unknown algorithm leaves it as it is", () -> {
            Expect.equal(PayloadRules.hash("abc", "SHA-256"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "SHA-256 of abc");
            Expect.equal(PayloadRules.hash("\u00e9", "MD5"), osertsuite.core.Bytes.toHex(osertsuite.core.Digests.of("MD5", new byte[]{(byte) 0xE9})),
                    "one byte, as Latin-1, not two as UTF-8");
            Expect.equal(PayloadRules.hash("abc", "NOPE-9"), "abc", "unknown algorithm");
        });

        Harness.test("with nothing changed, a payload's spaces and slashes are URL-encoded with the rest", () -> {
            try { javax.swing.SwingUtilities.invokeAndWait(() -> {
                PayloadProcessor p = new PayloadProcessor();
                Expect.equal(p.process("' or 1=1-- x"), "'%20or%201%3D1--%20x", "a payload with spaces fits a request line");
                Expect.equal(p.process("../etc/passwd"), "%2E%2E%2Fetc%2Fpasswd", "the slash and the dot");
                Expect.equal(p.process("a\\b<c>#"), "a%5Cb%3Cc%3E%23", "the rest of the list");
                Expect.equal(p.process("plain-word_1"), "plain-word_1", "what is not on the list goes as it is");
            }); } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("URL-decode and base64-decode reverse their encodings", () -> {
            Expect.equal(PayloadProcessor.urlDecode("a%20b%2Fc"), "a b/c", "url decode");
            Expect.equal(PayloadProcessor.b64Decode("aGVsbG8="), "hello", "base64 decode");
            Expect.equal(PayloadProcessor.b64Decode("-_-/"), "\u00FB\u00FF\u00BF", "the URL-safe alphabet a JWT uses decodes too");
            Expect.equal(PayloadProcessor.b64Decode("-_"), "\u00FB", "unpadded URL-safe input decodes");
            Expect.equal(PayloadProcessor.b64Decode("not base64!!"), "not base64!!", "bad base64 passes through");
            Expect.equal(PayloadRules.decode("-_-/", "Base64-decode"), "\u00FB\u00FF\u00BF", "the Base64-decode rule takes the URL-safe alphabet");
        });

        Harness.test("every rule type does what it is named for", () -> {
            Expect.equal(rule(PayloadProcessor.Kind.PREFIX, "pre-", "", 0, 0, "abc"), "pre-abc", "add prefix");
            Expect.equal(rule(PayloadProcessor.Kind.SUFFIX, "-end", "", 0, 0, "abc"), "abc-end", "add suffix");
            Expect.equal(rule(PayloadProcessor.Kind.MATCH_REPLACE, "[0-9]+", "N", 0, 0, "a1b22"), "aNbN", "match and replace");
            Expect.equal(rule(PayloadProcessor.Kind.SUBSTRING, "", "", 1, 3, "abcdef"), "bcd", "substring");
            Expect.equal(rule(PayloadProcessor.Kind.SUBSTRING, "", "", 4, 9, "abcdef"), "ef", "substring past the end");
            Expect.equal(rule(PayloadProcessor.Kind.SUBSTRING, "", "", 9, 2, "abcdef"), "", "substring from beyond the end");
            Expect.equal(rule(PayloadProcessor.Kind.REVERSE_SUBSTRING, "", "", 1, 3, "abcdef"), "cde", "reverse substring");
            Expect.equal(rule(PayloadProcessor.Kind.REVERSE_SUBSTRING, "", "", 0, 99, "abcdef"), "abcdef", "reverse substring longer than the payload");
            Expect.equal(rule(PayloadProcessor.Kind.CASE, "To upper case", "", 0, 0, "aBc"), "ABC", "modify case");
            Expect.equal(rule(PayloadProcessor.Kind.CASE, "To Propername", "", 0, 0, "aBc dE"), "Abc de", "Propername");
            Expect.equal(rule(PayloadProcessor.Kind.HASH, "MD5", "", 0, 0, "abc"), "900150983cd24fb0d6963f7d28e17f72", "hash");
            Expect.equal(rule(PayloadProcessor.Kind.SKIP, "^a", "", 0, 0, "abc"), null, "skip if matches");
            Expect.equal(rule(PayloadProcessor.Kind.SKIP, "^z", "", 0, 0, "abc"), "abc", "kept when it does not match");
            Expect.equal(rule(PayloadProcessor.Kind.EXTENSION, "", "", 0, 0, "abc"), "abc", "no processor leaves it alone");
        });

        Harness.test("each encoding, and each decoding back", () -> {
            Expect.equal(PayloadRules.encode("a b&<", "URL-encode key characters"), "a%20b%26%3c", "URL key");
            Expect.equal(PayloadRules.encode("ab", "URL-encode all characters"), "%61%62", "URL all");
            Expect.equal(PayloadRules.encode("ab", "URL-encode all characters (Unicode)"), "%u0061%u0062", "URL Unicode");
            Expect.equal(PayloadRules.encode("a<b>&\"", "HTML-encode key characters"), "a&lt;b&gt;&amp;&quot;", "HTML key");
            Expect.equal(PayloadRules.encode("a<", "HTML-encode all characters"), "&#x61;&lt;", "HTML all");
            Expect.equal(PayloadRules.encode("a<", "HTML-encode all characters (numeric entities)"), "&#97;&#60;", "HTML numeric");
            Expect.equal(PayloadRules.encode("a<", "HTML-encode all characters (hex entities)"), "&#x61;&#x3c;", "HTML hex");
            Expect.equal(PayloadRules.encode("hello", "Base64-encode"), "aGVsbG8=", "Base64");
            Expect.equal(PayloadRules.encode("ab", "Encode as ASCII hex"), "6162", "ASCII hex");
            Expect.equal(PayloadRules.encode("ab", "Convert to JavaScript constructed string"), "String.fromCharCode(97,98)", "JavaScript");
            Expect.equal(PayloadRules.encode("ab", "Convert to Microsoft SQL Server constructed string"), "CHAR(97)+CHAR(98)", "SQL Server");
            Expect.equal(PayloadRules.encode("ab", "Convert to Oracle constructed string"), "CHR(97)||CHR(98)", "Oracle");
            Expect.equal(PayloadRules.encode("ab", "Convert to MySQL constructed string"), "CHAR(97,98)", "MySQL");
            Expect.equal(PayloadRules.decode("a%20b%26", "URL-decode"), "a b&", "URL-decode");
            Expect.equal(PayloadRules.decode("&lt;a&#x62;&#99;&amp;", "HTML-decode"), "<abc&", "HTML-decode");
            Expect.equal(PayloadRules.decode("&lt;&#9999999999;&gt;", "HTML-decode"), "<&#9999999999;>",
                    "one out-of-range entity stays literal and its neighbours still decode");
            Expect.equal(PayloadRules.decode("X&#x110000;Y", "HTML-decode"), "X&#x110000;Y",
                    "an entity past the last code point is not deleted or truncated to a NUL");
            Expect.equal(PayloadRules.decode("&#xD800;", "HTML-decode"), "&#xD800;", "a surrogate entity stays literal");
            Expect.equal(PayloadRules.decode("&#128512;", "HTML-decode"), "\uD83D\uDE00", "an astral entity decodes whole");
            Expect.equal(PayloadRules.decode("aGVsbG8=", "Base64-decode"), "hello", "Base64-decode");
            Expect.equal(PayloadRules.decode("6162", "Decode as ASCII hex"), "ab", "hex decode");
            Expect.equal(PayloadRules.decode("xyz", "Decode as ASCII hex"), "xyz", "not hex is left alone");
            for (String e : PayloadRules.ENCODINGS) Expect.isTrue(!PayloadRules.encode("a<", e).equals("a<") || e.contains("key characters") && !e.startsWith("HTML"), e + " changes the payload");
        });

        Harness.test("the raw payload, the base value and a collaborator payload are put in", () -> {
            PayloadProcessor.Rule up = new PayloadProcessor.Rule(PayloadProcessor.Kind.CASE); up.a = "To upper case";
            PayloadProcessor.Rule append = new PayloadProcessor.Rule(PayloadProcessor.Kind.RAW); append.a = "Append preprocessed payload";
            PayloadProcessor.Rule prepend = new PayloadProcessor.Rule(PayloadProcessor.Kind.RAW); prepend.a = "Prepend preprocessed payload";
            String s = PayloadProcessor.apply(up, "abc", "abc", "");
            Expect.equal(PayloadProcessor.apply(append, s, "abc", ""), "ABCabc", "appended as it was before the rules");
            Expect.equal(PayloadProcessor.apply(prepend, s, "abc", ""), "abcABC", "prepended");

            PayloadProcessor.Rule base = new PayloadProcessor.Rule(PayloadProcessor.Kind.BASE); base.a = "{base}";
            Expect.equal(PayloadProcessor.apply(base, "x{base}y{base}", "", "42"), "x42y42", "base value");

            String[] next = {"one.oast.test", "two.oast.test"};
            int[] i = {0};
            Expect.equal(PayloadRules.replaceEach("a.{domain} b.{domain}", "\\{domain\\}", () -> next[i[0]++]), "a.one.oast.test b.two.oast.test", "a payload of its own for each placeholder");
            Expect.equal(PayloadRules.replaceEach("a.{domain}", "\\{domain\\}", () -> null), "a.{domain}", "left alone with no collaborator");
        });

        Harness.test("the rule window has a box for every type that needs one", () -> {
            for (PayloadProcessor.Kind k : PayloadProcessor.Kind.values()) Expect.isTrue(!k.label.isBlank(), "labelled");
            Expect.equal(PayloadProcessor.Kind.values().length, 14, "fourteen types");
            Expect.equal(PayloadProcessor.Kind.values()[0].label, "Add prefix", "first in its order");
        });

        Harness.test("case transforms behave as named", () -> {
            Expect.equal(PayloadProcessor.applyCase("AbC", 1), "abc", "to lower");
            Expect.equal(PayloadProcessor.applyCase("AbC", 2), "ABC", "to upper");
            Expect.equal(PayloadProcessor.applyCase("hello world", 4), "Hello World", "proper case");
        });
    }

    private static String rule(PayloadProcessor.Kind kind, String a, String b, int from, int length, String payload) {
        PayloadProcessor.Rule r = new PayloadProcessor.Rule(kind);
        r.a = a; r.b = b; r.from = from; r.length = length;
        return PayloadProcessor.apply(r, payload, payload, "");
    }
}
