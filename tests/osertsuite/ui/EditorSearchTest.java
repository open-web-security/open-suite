package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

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

        Harness.test("a term that backtracks without end keeps what it found, then costs nothing on the event thread", () -> {
            String hostile = "aaa " + "a".repeat(40) + "!";
            String term = "aaa|(.*a){20}b|nope" + System.nanoTime();
            long t0 = System.nanoTime();
            List<int[]> found = MessageEditor.findAll(hostile, term, false, true);
            Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 15_000, "it gave up within seconds");
            Expect.equal(found.size(), 1, "what was found before it gave out is kept: " + spans(found));
            Expect.equal(spans(found), "0-3", "and where");
            for (int i = 0; i < 5; i++) MessageEditor.findAll(hostile, term, false, true);
            long again = System.nanoTime();
            for (int i = 0; i < 200; i++) MessageEditor.findAll(hostile, term, false, true);
            Expect.isTrue((System.nanoTime() - again) / 1_000_000 < 3_000, "typing on with the same term no longer waits");
            Expect.equal(spans(MessageEditor.findAll("abcabc", "b+", false, true)), "1-2 4-5", "a term that behaves is unaffected");
            Expect.isTrue(MessageEditor.findAll("abc", "(", false, true).isEmpty(), "a term that does not compile finds nothing");
        });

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

        Harness.test("a regex too deep for the matcher finds nothing rather than throwing", () -> {
            // java.util.regex recurses once per repetition of a group with alternatives,
            // so "(.|\n)*" over a response body of some size runs out of stack. The search
            // runs on the event thread as the term is typed.
            String body = "x".repeat(50_000);
            Expect.isTrue(MessageEditor.findAll(body, "(.|\\n)*", false, true).isEmpty(), "no matches, no error");
            Expect.equal(spans(MessageEditor.findAll("ab\ncd", "(.|\\n)*", false, true)), "0-5", "a short text still matches");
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
            Expect.equal(MessageEditor.detectSelectionCodec("a%20b"), "URL encoding", "URL detected");
            Expect.equal(MessageEditor.decodeSelection("a%20b", "URL encoding"), "a b", "URL decoded");
            Expect.equal(MessageEditor.encodeSelection("a b", "URL encoding"), "a%20b", "URL re-encoded");
            Expect.equal(MessageEditor.detectSelectionCodec("plain words"), "URL encoding", "plain text starts on URL encoding");
            Expect.equal(MessageEditor.decodeSelection("xhtml+xml", "URL encoding"), "xhtml xml", "a plus reads as a space");
            Expect.equal(MessageEditor.selectionBadge(31), "31 (0x1f)", "the count, then in hexadecimal");
            Expect.equal(MessageEditor.decodeSelection("text/html,application/xhtml+xml", "Base64"),
                    "text/html,application/xhtml+xml", "text that is not Base64 is left as it is");
            Expect.equal(MessageEditor.encodeSelection("text/html,application/xhtml+xml1", "Base64"),
                    "dGV4dC9odG1sLGFwcGxpY2F0aW9uL3hodG1sK3htbDE=", "an edit is put back as Base64");
            Expect.equal(String.join(",", MessageEditor.selectionChain("dGV4dC9odG1sLGFwcGxpY2F0aW9uL3hodG1sK3htbDE=")),
                    "Base64,URL encoding", "Base64 of text holding a plus decodes in two steps");
            Expect.equal(String.join(",", MessageEditor.selectionChain("plain words")), "URL encoding", "plain text has the one step");
            Expect.equal(String.join(",", MessageEditor.SELECTION_CODECS), "URL encoding,HTML encoding,Base64,Base64 URL", "the choices");
        });

        Harness.test("a chain of decoding steps round-trips in reverse", () -> {
            String base64 = MessageEditor.encodeSelection("keep-alive", "Base64");
            String url = MessageEditor.encodeSelection(base64, "URL encoding");
            String decoded = MessageEditor.decodeSelection(MessageEditor.decodeSelection(url, "URL encoding"), "Base64");
            Expect.equal(decoded, "keep-alive", "URL then Base64 decoded, re-encoded Base64 then URL");
        });

        Harness.test("a selection at the end of the text is replaced, not lost", () -> {
            String[] got = new String[1];
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    javax.swing.JTextPane pane = new javax.swing.JTextPane();
                    pane.setText("Host: a.test\nabc");
                    pane.select(13, 16);
                    // A listener that reads the selection while the old text is being removed,
                    // as the Inspector does, must not stop the new text going in.
                    pane.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                        public void insertUpdate(javax.swing.event.DocumentEvent e) { MessageEditor.selectedTextOf(pane); }
                        public void removeUpdate(javax.swing.event.DocumentEvent e) { MessageEditor.selectedTextOf(pane); }
                        public void changedUpdate(javax.swing.event.DocumentEvent e) { }
                    });
                    pane.replaceSelection("wxyz");
                    got[0] = pane.getText();
                });
            } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(got[0], "Host: a.test\nwxyz", "the replacement is in the text");
        });
    }
}
