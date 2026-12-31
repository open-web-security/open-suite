package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** Tests the editor delete-line transform used by the Ctrl+D shortcut. */
public final class EditorKeysTest {

    public void run() {
        Harness.suite("editor keys");

        Harness.test("delete-line removes the caret's line and its newline", () -> {
            EditorKeys.Result r = EditorKeys.deleteLine("one\ntwo\nthree", 5); // caret at column 1 of "two"
            Expect.equal(r.text(), "one\nthree", "middle line removed");
            Expect.equal(r.caret(), 5, "caret keeps column 1 on the line that moved up ('three')");
        });

        Harness.test("delete-line on the first and last lines", () -> {
            Expect.equal(EditorKeys.deleteLine("a\nb\nc", 0).text(), "b\nc", "first line");
            EditorKeys.Result last = EditorKeys.deleteLine("a\nb\nc", 4); // caret in "c"
            Expect.equal(last.text(), "a\nb\n", "last line removed, trailing newline kept");
        });

        Harness.test("delete-line keeps the column, clamped to the new line length", () -> {
            EditorKeys.Result r = EditorKeys.deleteLine("longline\nhi\nx", 6); // column 6 on line 1
            Expect.equal(r.text(), "hi\nx", "first line gone");
            Expect.equal(r.caret(), 2, "column 6 clamped to the 2-char line 'hi'");
        });

        Harness.test("delete-line copes with a single line and empty text", () -> {
            Expect.equal(EditorKeys.deleteLine("only", 2).text(), "", "the one line is removed");
            Expect.equal(EditorKeys.deleteLine("", 0).text(), "", "empty text stays empty");
            Expect.equal(EditorKeys.deleteLine(null, 5).text(), "", "null is handled");
        });

        Harness.test("one undo takes back the text edit, not the colouring applied after it", () -> {
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    javax.swing.JTextPane pane = new javax.swing.JTextPane();
                    EditorKeys.install(pane);
                    try { pane.getDocument().insertString(0, "abc", null); }
                    catch (javax.swing.text.BadLocationException e) { throw new RuntimeException(e); }
                    // Syntax colouring changes attributes; it must not become an undo step.
                    javax.swing.text.SimpleAttributeSet red = new javax.swing.text.SimpleAttributeSet();
                    javax.swing.text.StyleConstants.setForeground(red, java.awt.Color.RED);
                    pane.getStyledDocument().setCharacterAttributes(0, 3, red, false);
                    javax.swing.Action undo = pane.getActionMap().get("osertsuite-undo");
                    undo.actionPerformed(new java.awt.event.ActionEvent(pane, 0, "osertsuite-undo"));
                    Expect.equal(pane.getText(), "", "the typed text is gone after one undo");
                });
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a view filled from code leaves nothing to undo", () -> {
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    javax.swing.JTextPane pane = new javax.swing.JTextPane();
                    EditorKeys.install(pane);
                    pane.setText("loaded");
                    EditorKeys.forgetHistory(pane);
                    pane.getActionMap().get("osertsuite-undo")
                        .actionPerformed(new java.awt.event.ActionEvent(pane, 0, "osertsuite-undo"));
                    Expect.equal(pane.getText(), "loaded", "the loaded text stays");
                });
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
