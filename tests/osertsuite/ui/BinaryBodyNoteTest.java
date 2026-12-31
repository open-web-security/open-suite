package osertsuite.ui;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;

/** The editor says so when a body is not text, and does not when it is, whatever the language. */
public final class BinaryBodyNoteTest {

    private static HttpMessage withBody(byte[] body) {
        byte[] head = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
        byte[] all = new byte[head.length + body.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(body, 0, all, head.length, body.length);
        return new HttpMessage(all);
    }

    private static String noteShown(MessageEditor ed) {
        String[] out = { null };
        try { SwingUtilities.invokeAndWait(() -> out[0] = visibleLabelText(ed)); }
        catch (Exception e) { throw new AssertionError(e); }
        return out[0];
    }

    private static String visibleLabelText(Container c) {
        for (Component k : c.getComponents()) {
            if (k instanceof JLabel l && l.isVisible() && l.getText() != null && l.getText().contains("Binary body")) return l.getText();
            if (k instanceof Container in) { String t = visibleLabelText(in); if (t != null) return t; }
        }
        return null;
    }

    public void run() {
        Harness.suite("binary body note");

        Harness.test("a NUL or another control byte is not text; any text is", () -> {
            Expect.isTrue(Bytes.looksBinary(new byte[] { 'a', 0, 'b' }, 100), "a NUL");
            Expect.isTrue(Bytes.looksBinary(new byte[] { (byte) 0x1f, (byte) 0x8b, 8, 0 }, 100), "the start of a gzip body");
            Expect.isFalse(Bytes.looksBinary("tab\tline\nform\fcr\r\u001b[0m".getBytes(StandardCharsets.UTF_8), 100), "whitespace and escape");
            Expect.isFalse(Bytes.looksBinary("sönmez שלום 日本語".getBytes(StandardCharsets.UTF_8), 100), "text in other languages");
            Expect.isFalse(Bytes.looksBinary(new byte[0], 100), "nothing");
            Expect.isFalse(Bytes.looksBinary(new byte[] { 'a', 0 }, 1), "only the start is looked at");
        });

        Harness.test("the note gives the size, and only a body that is not text has one", () -> {
            Expect.equal(MessageEditor.binaryNoteOf(withBody(new byte[] { 1, 2, 3, 0 })), "Binary body, 4 bytes. Hex shows it exactly.", "binary");
            Expect.equal(MessageEditor.binaryNoteOf(withBody("<p>hi</p>".getBytes(StandardCharsets.UTF_8))), "", "markup");
            Expect.equal(MessageEditor.binaryNoteOf(withBody(new byte[0])), "", "no body");
            Expect.equal(MessageEditor.binaryNoteOf(null), "", "no message");
        });

        Harness.test("the editor shows the note above its views, beside the caller's, and takes it away for the next message", () -> {
            MessageEditor[] ed = new MessageEditor[1];
            try { SwingUtilities.invokeAndWait(() -> ed[0] = new MessageEditor(null, MessageEditor.RESPONSE, false)); }
            catch (Exception e) { throw new AssertionError(e); }
            run(() -> ed[0].setMessage(null, withBody(new byte[] { 1, 0, 2 }), null));
            Expect.equal(noteShown(ed[0]), "Binary body, 3 bytes. Hex shows it exactly.", "binary body");
            run(() -> { ed[0].setMessage(null, withBody(new byte[] { 1, 0, 2 }), null); ed[0].setNote("Only the first 1 MB is kept."); });
            Expect.equal(noteShown(ed[0]), "Only the first 1 MB is kept.  ·  Binary body, 3 bytes. Hex shows it exactly.", "both");
            run(() -> { ed[0].setNote(null); ed[0].setMessage(null, withBody("plain".getBytes(StandardCharsets.UTF_8)), null); });
            Expect.equal(noteShown(ed[0]), null, "text body");
        });
    }

    private static void run(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new AssertionError(e); }
    }
}
