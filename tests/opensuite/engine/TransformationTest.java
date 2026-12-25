package opensuite.engine;

import opensuite.gate.Transformation;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.List;

/**
 * Suspicious input transformation: input that comes back changed in a way that nothing the application was told to do
 * explains, because it was decoded again, or its escapes were read, before it was used.
 */
public final class TransformationTest {

    private static List<Transformation.Kind> kinds(List<Transformation.Probe> probes) {
        return probes.stream().map(Transformation.Probe::kind).toList();
    }

    public void run() {
        Harness.suite("suspicious input transformation");

        Harness.test("each probe is a word, a character written as an escape, and a word, and says what it would become", () -> {
            List<Transformation.Probe> probes = Transformation.probes("zqaaa", "zqbbb", Transformation.Where.FORM);
            Expect.equal(probes.size(), 4, "four ways to write a character");
            for (Transformation.Probe p : probes) {
                Expect.isTrue(p.sent().startsWith("zqaaa") && p.sent().endsWith("zqbbb"), "the words round it: " + p.sent());
                Expect.isTrue(p.expected().startsWith("zqaaa") && p.expected().endsWith("zqbbb") && p.expected().length() == "zqaaa".length() + 1 + "zqbbb".length(),
                        "one character between the words: " + p.expected());
                Expect.isFalse(p.sent().equals(p.expected()), "an escape is not the character");
            }
            Expect.equal(probes.get(0).sent(), "zqaaa\\x41zqbbb", "hex");
            Expect.equal(probes.get(0).expected(), "zqaaaAzqbbb", "hex, read");
        });

        Harness.test("where the value goes decides which escapes are fair to try: the ones its own format reads are not", () -> {
            Expect.equal(kinds(Transformation.probes("a", "b", Transformation.Where.JSON)),
                    List.of(Transformation.Kind.HEX_ESCAPE, Transformation.Kind.URL_TWICE, Transformation.Kind.HTML_ENTITY), "JSON reads \\u itself");
            Expect.equal(kinds(Transformation.probes("a", "b", Transformation.Where.HEADER)),
                    List.of(Transformation.Kind.HEX_ESCAPE, Transformation.Kind.UNICODE_ESCAPE, Transformation.Kind.HTML_ENTITY), "a cookie is decoded once by many frameworks");
            Expect.equal(kinds(Transformation.probes("a", "b", Transformation.Where.OTHER)),
                    List.of(Transformation.Kind.HEX_ESCAPE, Transformation.Kind.URL_TWICE), "a body of another format");
            Expect.equal(kinds(Transformation.probes("a", "b", Transformation.Where.FORM)).size(), 4, "a form takes all four");
        });

        Harness.test("the transformed word in the response is a finding, and the word as sent is not", () -> {
            Transformation.Probe hex = Transformation.probes("zqaaa", "zqbbb", Transformation.Where.FORM).get(0);
            Transformation.Finding f = Transformation.judge(hex, "<p>You said zqaaaAzqbbb</p>");
            Expect.notNull(f, "found");
            Expect.equal(f.kind(), Transformation.Kind.HEX_ESCAPE, "kind");
            Expect.isNull(Transformation.judge(hex, "<p>You said zqaaa\\x41zqbbb</p>"), "reflected as it was");
            Expect.isNull(Transformation.judge(hex, "<p>nothing here</p>"), "not reflected");
            Expect.isNull(Transformation.judge(hex, null), "no body");
            Expect.notNull(Transformation.judge(hex, "raw: zqaaa\\x41zqbbb decoded: zqaaaAzqbbb"), "both shown, and it was decoded");
        });

        Harness.test("a value is reflected only when the page gives the word back", () -> {
            Expect.isTrue(Transformation.reflects("<p>zqaaa</p>", "zqaaa"), "there");
            Expect.isFalse(Transformation.reflects("<p>zq</p>", "zqaaa"), "not there");
            Expect.isFalse(Transformation.reflects(null, "zqaaa"), "no body");
        });

        Harness.test("the characters written as escapes are different ones, so one probe's answer is not another's", () -> {
            List<Transformation.Probe> probes = Transformation.probes("zqaaa", "zqbbb", Transformation.Where.FORM);
            java.util.Set<String> expected = new java.util.HashSet<>();
            for (Transformation.Probe p : probes) expected.add(p.expected());
            Expect.equal(expected.size(), probes.size(), "four different words to look for");
            Transformation.Probe unicode = probes.get(1);
            Expect.isNull(Transformation.judge(unicode, "zqaaaAzqbbb"), "the hex probe's answer is not the unicode one's");
        });

        Harness.test("a body of any size is searched without trouble", () -> {
            String big = "x".repeat(5_000_000) + "zqaaaAzqbbb";
            Expect.notNull(Transformation.judge(Transformation.probes("zqaaa", "zqbbb", Transformation.Where.FORM).get(0), big), "found at the end of five million characters");
        });
    }
}
