package opensuite.ui;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.List;

/** Settings > Message editor: how the editor's search reads its term, and what a selection decodes to on hover. */
public final class EditorSearchTest {

    private static String spans(List<int[]> found) {
        StringBuilder sb = new StringBuilder();
        for (int[] m : found) sb.append(m[0]).append('-').append(m[1]).append(' ');
        return sb.toString().trim();
    }

    public void run() {
        Harness.suite("editor search and hover decode");

        Harness.test("a plain term is found with or without regard to case", () -> {
            Expect.equal(spans(MessageEditor.findAll("Host: host HOST", "host", false, false)), "0-4 6-10 11-15", "any case");
            Expect.equal(spans(MessageEditor.findAll("Host: host HOST", "host", true, false)), "6-10", "exact case");
            Expect.equal(spans(MessageEditor.findAll("aaa", "aa", true, false)), "0-2 1-3", "overlapping");
            Expect.isTrue(MessageEditor.findAll("abc", "", false, false).isEmpty(), "no term");
        });

        Harness.test("a regex finds its matches and a broken one finds nothing", () -> {
            Expect.equal(spans(MessageEditor.findAll("id=12&uid=345", "\\d+", false, true)), "3-5 10-13", "digits");
            Expect.equal(spans(MessageEditor.findAll("a.b", "a.b", false, false)), "0-3", "a plain dot is a dot");
            Expect.isTrue(MessageEditor.findAll("abc", "(", false, true).isEmpty(), "will not compile");
            Expect.isTrue(MessageEditor.findAll("abc", "x*", false, true).isEmpty(), "matches nothing at all, and ends");
        });

        Harness.test("a selection decodes from URL, entity and Base64 forms", () -> {
            Expect.equal(MessageEditor.hoverDecode("a%20b%3Dc"), "a b=c", "URL");
            Expect.equal(MessageEditor.hoverDecode("&lt;b&gt;"), "<b>", "entities");
            Expect.equal(MessageEditor.hoverDecode("aGVsbG8gd29ybGQ="), "hello world", "Base64");
            Expect.isNull(MessageEditor.hoverDecode("plain words"), "already plain");
            Expect.isNull(MessageEditor.hoverDecode("ab"), "too short to mean anything");
            Expect.isNull(MessageEditor.hoverDecode(null), "nothing selected");
        });

        Harness.test("the Inspector's Selection widget names each decoding", () -> {
            List<String[]> rows = MessageEditor.selectionRows("a%20b%3Dc");
            Expect.equal(rows.get(0)[0], "Selection", "the selection comes first");
            Expect.equal(rows.get(0)[1], "a%20b%3Dc", "shown as selected");
            Expect.equal(rows.get(1)[0], "URL-decoded", "the decoding step is named");
            Expect.equal(rows.get(1)[1], "a b=c", "and its result shown");

            List<String[]> one = MessageEditor.selectionRows("\n");
            Expect.equal(one.get(0)[1], "\\n", "non-printing characters are spelled out");
            Expect.equal(one.get(1)[0], "Code point", "a single character is a code point");

            Expect.isTrue(MessageEditor.selectionRows("").isEmpty(), "no selection, no widget");
        });

        Harness.test("the Inspector re-encodes what it decoded", () -> {
            Expect.equal(MessageEditor.detectSelectionCodec("a2VlcC1hbGl2ZQ=="), "Base64", "Base64 detected");
            Expect.equal(MessageEditor.decodeSelection("a2VlcC1hbGl2ZQ==", "Base64"), "keep-alive", "decoded");
            Expect.equal(MessageEditor.encodeSelection("keep-alive", "Base64"), "a2VlcC1hbGl2ZQ==", "round trip");
            Expect.equal(MessageEditor.detectSelectionCodec("a%20b"), "URL", "URL detected");
            Expect.equal(MessageEditor.decodeSelection("a%20b", "URL"), "a b", "URL decoded");
            Expect.equal(MessageEditor.encodeSelection("a b", "URL"), "a%20b", "URL re-encoded");
            Expect.equal(MessageEditor.detectSelectionCodec("plain words"), "None", "plain text");
        });

        Harness.test("a chain of decoding steps round-trips in reverse", () -> {
            String base64 = MessageEditor.encodeSelection("keep-alive", "Base64");
            String url = MessageEditor.encodeSelection(base64, "URL");
            String decoded = MessageEditor.decodeSelection(MessageEditor.decodeSelection(url, "URL"), "Base64");
            Expect.equal(decoded, "keep-alive", "URL then Base64 decoded, re-encoded Base64 then URL");
        });
    }
}
