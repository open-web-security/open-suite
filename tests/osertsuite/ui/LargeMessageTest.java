package osertsuite.ui;

import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.SwingUtilities;
import java.nio.charset.StandardCharsets;

/**
 * A large read-only message is laid out away from the event thread: building the text of a 100 MB response held the
 * window still for nine seconds and more. The view says it is being laid out, then holds the whole message.
 */
public final class LargeMessageTest {

    private static HttpMessage response(int bodyBytes, String end) {
        StringBuilder b = new StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n");
        String line = "<p>" + "stress ".repeat(140) + "</p>\n";
        while (b.length() < bodyBytes) b.append(line);
        b.append(end);
        return new HttpMessage(b.toString().getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String text(javax.swing.text.JTextComponent c) {
        String[] out = {null};
        try { SwingUtilities.invokeAndWait(() -> out[0] = c.getText()); } catch (Exception e) { throw new AssertionError(e); }
        return out[0];
    }

    /** Wait, at most 30 s, for the pane to hold more than {@code length} characters. */
    private static String waitFor(javax.swing.text.JTextComponent c, int length) throws Exception {
        long end = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < end) {
            int[] n = {0};
            SwingUtilities.invokeAndWait(() -> n[0] = c.getDocument().getLength());
            if (n[0] > length) return text(c);
            Thread.sleep(50);
        }
        return text(c);
    }

    public void run() {
        Harness.suite("Large messages in the editor");

        Harness.test("a large read-only response is laid out away from the event thread, then shown whole", () -> {
            try {
                MessageEditor[] ed = {null};
                HttpMessage big = response(3 << 20, "<p>the very end</p>");
                String[] first = {null};
                SwingUtilities.invokeAndWait(() -> {
                    ed[0] = new MessageEditor(null, MessageEditor.RESPONSE, false);
                    ed[0].setMessage(null, big);
                    first[0] = ed[0].prettyPane().getText();
                });
                Expect.isTrue(first[0].startsWith("Laying out 3.0 MB"), "the view says it is being laid out: " + first[0]);
                String whole = waitFor(ed[0].prettyPane(), 3 << 20);
                Expect.isTrue(whole.startsWith("HTTP/1.1 200 OK"), "then it holds the message from its first line");
                Expect.isTrue(whole.strip().endsWith("<p>the very end</p>"), "to its last");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a message set while a large one is being laid out is the one shown", () -> {
            try {
                MessageEditor[] ed = {null};
                SwingUtilities.invokeAndWait(() -> {
                    ed[0] = new MessageEditor(null, MessageEditor.RESPONSE, false);
                    ed[0].setMessage(null, response(8 << 20, "<p>big</p>"));
                    ed[0].setMessage(null, new HttpMessage("HTTP/1.1 200 OK\r\n\r\nsmall".getBytes(StandardCharsets.ISO_8859_1)));
                });
                Thread.sleep(4000);
                SwingUtilities.invokeAndWait(() -> { });
                String shown = text(ed[0].prettyPane());
                Expect.isTrue(shown.contains("small") && shown.length() < 100, "the later message stays: " + shown.length() + " characters");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("Raw of a large message is laid out the same way and holds all of it", () -> {
            try {
                MessageEditor[] ed = {null};
                HttpMessage big = response(2 << 20, "<p>raw end</p>");
                SwingUtilities.invokeAndWait(() -> {
                    ed[0] = new MessageEditor(null, MessageEditor.RESPONSE, false);
                    ed[0].setMessage(null, big);
                    ed[0].selectView("Raw");
                });
                String raw = waitFor(ed[0].rawArea(), 2 << 20);
                Expect.equal(raw.length(), big.raw().length, "every byte of the message is in Raw");
                Expect.isTrue(raw.endsWith("<p>raw end</p>"), "to its end");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("an editable message is never laid out in the background: it is the text that is sent", () -> {
            try {
                String[] shown = {null};
                SwingUtilities.invokeAndWait(() -> {
                    MessageEditor ed = new MessageEditor(null, MessageEditor.REQUEST, true);
                    StringBuilder b = new StringBuilder("POST / HTTP/1.1\r\nHost: a.test\r\n\r\n");
                    b.append("a=b&".repeat(400_000));
                    ed.setMessage(null, new HttpMessage(b.toString().getBytes(StandardCharsets.ISO_8859_1)));
                    shown[0] = ed.prettyPane().getText();
                });
                Expect.isTrue(shown[0].startsWith("POST / HTTP/1.1"), "it is there at once");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
