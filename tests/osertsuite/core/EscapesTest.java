package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** The one HTML escape every report, advisory and proof-of-concept page uses, and the one byte-to-hex. */
public final class EscapesTest {

    public void run() {
        Harness.suite("shared escapes");

        Harness.test("html escapes the four characters that can open a tag or an attribute", () ->
                Expect.equal(Escapes.html("<a href=\"x\">&</a>"), "&lt;a href=&quot;x&quot;&gt;&amp;&lt;/a&gt;", "escaped"));

        Harness.test("html escapes the ampersand first, so an entity is not escaped twice", () ->
                Expect.equal(Escapes.html("&lt;"), "&amp;lt;", "an already written entity is shown as typed"));

        Harness.test("html of nothing is empty, and of plain text is the same text", () -> {
            Expect.equal(Escapes.html(null), "", "null");
            Expect.equal(Escapes.html(""), "", "empty");
            Expect.equal(Escapes.html("it's fine"), "it's fine", "an apostrophe is left alone");
        });

        Harness.test("hex writes every byte as two lower-case digits", () -> {
            Expect.equal(Bytes.toHex(new byte[]{0, 15, 16, (byte) 0xAB, (byte) 0xFF, (byte) 0x80}), "000f10abff80", "bytes");
            Expect.equal(Bytes.toHex(new byte[0]), "", "no bytes");
        });
    }
}
