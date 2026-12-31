package osertsuite.engine;

import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A scan configuration in YAML, which a user pastes or a file brings, changed the way a damaged one is changed. */
public final class YamlFuzzTest {

    private static List<byte[]> seeds() {
        List<byte[]> r = new ArrayList<>();
        for (String s : new String[]{
                "a: 1\nb: x y\nc: true\nd: null\ne: ~\nf: 1.5e3\ng: '007'\nh: \"q\\n\"\n",
                "a:\n  - 1\n  - two\n  - key: v\n    k2: w\nb:\n- x\n- y\n",
                "# comment\nrules:\n  - name: one   # trailing\n    ids: [1, 2, {x: y}]\n  - name: two\n    text: |\n      block\n      text\n    folded: >\n      folded\n      text\n",
                "anchors: &a\n  k: v\nuse: *a\nmerge:\n  <<: *a\n",
                "\"quoted key\": 'it''s'\n? complex\n: value\n",
                "- - - - - - - - - - deep\n",
                ""}) r.add(s.getBytes(StandardCharsets.UTF_8));
        return r;
    }

    public void run() {
        Harness.suite("fuzz: a scan configuration in YAML");

        Harness.test("YAML text is turned to JSON, or refused with a line, without a throw, a hang or an over-large allocation", () ->
            Fuzz.target("yaml", seeds(), Fuzz.expecting(YamlToJson.YamlException.class), Fuzz.Allowance.DEFAULT, input ->
                YamlToJson.toJson(new String(input, StandardCharsets.UTF_8))));
    }
}
