package osertsuite.ui;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;

/** The character set messages are shown in: what each choice gives, what happens to bytes that are not valid in the set chosen, and the editors following it. */
public final class MessageCharsetTest {

    private static final byte[] UTF8 = "café".getBytes(StandardCharsets.UTF_8);
    private static final byte[] LATIN1 = "café".getBytes(StandardCharsets.ISO_8859_1);

    public void run() {
        Harness.suite("character sets of messages");

        Harness.test("automatic is the set the message declares when its bytes are valid in it, and byte for byte otherwise", () -> {
            Expect.equal(MessageCharset.of("auto", null, "UTF-8", UTF8), StandardCharsets.UTF_8, "declared and valid");
            Expect.equal(MessageCharset.of("auto", null, "UTF-8", LATIN1), StandardCharsets.ISO_8859_1, "declared and not valid: not trusted");
            Expect.equal(MessageCharset.of("auto", null, null, UTF8), StandardCharsets.ISO_8859_1, "nothing declared");
            Expect.equal(MessageCharset.of("auto", null, "not-a-charset", UTF8), StandardCharsets.ISO_8859_1, "a declared set that does not exist");
            Expect.equal(MessageCharset.of(null, null, "UTF-8", UTF8), StandardCharsets.UTF_8, "no choice is automatic");
            Expect.equal(MessageCharset.of("something else", null, "UTF-8", UTF8), StandardCharsets.UTF_8, "a choice not known is automatic");
        });

        Harness.test("the platform default is UTF-8 whatever the message declares, and raw bytes are one character each", () -> {
            Expect.equal(MessageCharset.of("platform", null, "ISO-8859-1", UTF8), StandardCharsets.UTF_8, "UTF-8 over a declared set");
            Expect.equal(MessageCharset.of("platform", null, null, UTF8), StandardCharsets.UTF_8, "and with none declared");
            Expect.equal(MessageCharset.of("raw", null, "UTF-8", UTF8), StandardCharsets.ISO_8859_1, "raw");
            Expect.equal(MessageCharset.PLATFORM_CHARSET, StandardCharsets.UTF_8, "the platform default is what the page says");
        });

        Harness.test("a specific set is used when it exists, and when the bytes are valid in it", () -> {
            Expect.equal(MessageCharset.of("specific", "UTF-16LE", null, "ab".getBytes(StandardCharsets.UTF_16LE)), StandardCharsets.UTF_16LE, "a set that is named");
            Expect.equal(MessageCharset.of("specific", " windows-1252 ", null, LATIN1).name(), "windows-1252", "spacing about its name");
            Expect.equal(MessageCharset.of("specific", "no-such-set", "UTF-8", UTF8), StandardCharsets.UTF_8, "a set that is not one: automatic");
            Expect.equal(MessageCharset.of("specific", "", "UTF-8", UTF8), StandardCharsets.UTF_8, "none named: automatic");
            Expect.equal(MessageCharset.of("specific", null, null, UTF8), StandardCharsets.ISO_8859_1, "none named and none declared");
        });

        Harness.test("bytes that are not valid in the set chosen are shown byte for byte, so that no edit writes a substitute back", () -> {
            byte[] bad = {(byte) 0xff, (byte) 0xfe, 'a', (byte) 0xc3, '('};
            Expect.equal(MessageCharset.of("platform", null, null, bad), StandardCharsets.ISO_8859_1, "UTF-8 chosen");
            Expect.equal(MessageCharset.of("specific", "UTF-8", null, bad), StandardCharsets.ISO_8859_1, "UTF-8 named");
            Expect.equal(MessageCharset.of("specific", "US-ASCII", null, UTF8), StandardCharsets.ISO_8859_1, "ASCII named for bytes beyond it");
            Expect.equal(MessageCharset.of("platform", null, null, new byte[0]), StandardCharsets.UTF_8, "no bytes are valid in anything");
            String shown = new String(bad, MessageCharset.of("platform", null, null, bad));
            Expect.isTrue(java.util.Arrays.equals(shown.getBytes(StandardCharsets.ISO_8859_1), bad), "what is shown gives the bytes back");
        });

        Harness.test("the choice is read from the settings, with UTF-8 for a specific choice that names none yet", () -> {
            Settings s = new Settings();
            try {
            Expect.equal(MessageCharset.of(s, "UTF-8", UTF8), StandardCharsets.UTF_8, "nothing set: automatic");
            s.set(MessageCharset.MODE_KEY, "raw");
            Expect.equal(MessageCharset.of(s, "UTF-8", UTF8), StandardCharsets.ISO_8859_1, "raw");
            s.set(MessageCharset.MODE_KEY, "specific");
            Expect.equal(MessageCharset.of(s, null, UTF8), StandardCharsets.UTF_8, "specific and no name picked: the page's UTF-8");
            s.set(MessageCharset.NAME_KEY, "UTF-16LE");
            Expect.equal(MessageCharset.of(s, null, "ab".getBytes(StandardCharsets.UTF_16LE)), StandardCharsets.UTF_16LE, "and the one picked");
            Expect.equal(MessageCharset.of((Settings) null, "UTF-8", UTF8), StandardCharsets.UTF_8, "no settings: automatic");
            } finally {
                // The test settings are one store for the whole run: what this set is not left for the next test.
                s.remove(MessageCharset.MODE_KEY);
                s.remove(MessageCharset.NAME_KEY);
            }
        });

        Harness.test("an editor shows a message in the set the settings choose, and again when the choice changes while it is shown", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                ctx.settings().remove(MessageCharset.MODE_KEY);
                ctx.settings().remove(MessageCharset.NAME_KEY);
                HttpMessage message = new HttpMessage(concat("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1), UTF8));
                MessageEditor editor = new MessageEditor(ctx, MessageEditor.RESPONSE, false);
                editor.setMessage(HttpService.parse("http://app.test"), message);
                Expect.isTrue(editor.prettyPane().getText().contains("cafÃ©"), "automatic, nothing declared: byte for byte: " + editor.prettyPane().getText());
                javax.swing.JFrame frame = new javax.swing.JFrame();
                try {
                    frame.add(editor);
                    javax.swing.SwingUtilities.invokeAndWait(() -> frame.pack());
                    ctx.settings().set(MessageCharset.MODE_KEY, "platform");
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.isTrue(editor.prettyPane().getText().contains("café"), "UTF-8 chosen, shown again: " + editor.prettyPane().getText());
                    ctx.settings().set(MessageCharset.MODE_KEY, "raw");
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.isTrue(editor.prettyPane().getText().contains("cafÃ©"), "raw: shown again");
                    frame.remove(editor);
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    ctx.settings().set(MessageCharset.MODE_KEY, "platform");
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.isTrue(editor.prettyPane().getText().contains("cafÃ©"), "a removed editor is no longer told");
                } finally { frame.dispose(); }
            } catch (Exception x) { throw new RuntimeException(x); }
            finally {
                ctx.settings().remove(MessageCharset.MODE_KEY);
                ctx.settings().remove(MessageCharset.NAME_KEY);
                ctx.scanChecks().close();
            }
        });

        Harness.test("an editor that comes back on screen, or is told of a choice that shows its message the same way, keeps its caret and what was typed", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                ctx.settings().remove(MessageCharset.MODE_KEY);
                ctx.settings().remove(MessageCharset.NAME_KEY);
                MessageEditor editor = new MessageEditor(ctx, MessageEditor.REQUEST, true);
                editor.setMessage(HttpService.parse("http://app.test"), new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: app.test\r\n\r\n")));
                javax.swing.JFrame frame = new javax.swing.JFrame();
                try {
                    frame.add(editor);
                    javax.swing.SwingUtilities.invokeAndWait(() -> frame.pack());
                    javax.swing.SwingUtilities.invokeAndWait(() -> {
                        try { editor.prettyPane().getDocument().insertString(5, "typed", null); }
                        catch (javax.swing.text.BadLocationException e) { throw new RuntimeException(e); }
                        editor.prettyPane().setCaretPosition(7);
                    });
                    javax.swing.SwingUtilities.invokeAndWait(() -> { frame.remove(editor); frame.add(editor); frame.pack(); });
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.isTrue(editor.prettyPane().getText().startsWith("GET /typed HTTP/1.1"), "what was typed is still there: " + editor.prettyPane().getText());
                    Expect.equal(editor.prettyPane().getCaretPosition(), 7, "and the caret is where it was left");
                    ctx.settings().set(MessageCharset.MODE_KEY, "raw");   // nothing is declared, so automatic was byte for byte already
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.equal(editor.prettyPane().getCaretPosition(), 7, "a choice that shows this message the same way moves nothing");
                } finally { frame.dispose(); }
            } catch (Exception x) { throw new RuntimeException(x); }
            finally {
                ctx.settings().remove(MessageCharset.MODE_KEY);
                ctx.settings().remove(MessageCharset.NAME_KEY);
                ctx.scanChecks().close();
            }
        });
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
