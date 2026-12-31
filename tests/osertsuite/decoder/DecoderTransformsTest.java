package osertsuite.decoder;

import osertsuite.core.Bytes;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.Arrays;

/**
 * Tests the decoder transforms added for wider coverage: gzip/deflate round
 * trips, gzip recognition by smart-decode, and the expanded set of named HTML
 * entities. Assertions use byte values so the source stays ASCII-only.
 */
public final class DecoderTransformsTest {

    private static byte[] dec(String name, String in) {
        try { return Transforms.decode(name, Bytes.bytes(in)); } catch (Exception e) { throw new RuntimeException(e); }
    }
    private static byte[] dec(String name, byte[] in) {
        try { return Transforms.decode(name, in); } catch (Exception e) { throw new RuntimeException(e); }
    }
    private static byte[] enc(String name, byte[] in) {
        try { return Transforms.encode(name, in); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("decoder transforms");

        Harness.test("gzip and deflate round-trip", () -> {
            byte[] data = Bytes.bytes("hello hello hello world world");
            Expect.isTrue(Arrays.equals(data, dec("gzip", enc("gzip", data))), "gzip");
            Expect.isTrue(Arrays.equals(data, dec("deflate", enc("deflate", data))), "deflate");
        });

        Harness.test("a transform tints its pane with a solid colour", () -> {
            java.awt.Color white = new java.awt.Color(0xFF, 0xFF, 0xFF), dark = new java.awt.Color(0x2B, 0x2B, 0x2B);
            for (java.awt.Color ground : new java.awt.Color[] { white, dark }) {
                for (String op : new String[] { "URL", "HTML", "Base64", "ASCII hex", "Hex", "Octal", "Binary", "Gzip" }) {
                    java.awt.Color c = DecoderTool.paneColour(op, ground);
                    // A see-through background smears when the pane scrolls.
                    Expect.equal(c.getAlpha(), 255, op + " alpha");
                    Expect.isTrue(!c.equals(ground), op + " is tinted");
                }
            }
            // The same shade the old see-through colour gave: base64 yellow at 60/255 over white.
            Expect.equal(DecoderTool.paneColour("Base64", white), new java.awt.Color(0xF5, 0xF1, 0xC3), "base64 over white");
        });

        Harness.test("a transform with no colour leaves the pane on its own ground", () -> {
            java.awt.Color ground = new java.awt.Color(0x2B, 0x2B, 0x2B);
            Expect.equal(DecoderTool.paneColour("SHA-256", ground), ground, "hash");
            Expect.equal(DecoderTool.paneColour(null, ground), ground, "none");
        });

        Harness.test("smart-decode recognises gzip by its magic number", () -> {
            byte[] gz = enc("gzip", Bytes.bytes("some compressible text text text"));
            Expect.equal(Transforms.guess(gz), " gzip", "guess gzip");
        });

        Harness.test("smart-decode finds every layer, one operation per layer, innermost last", () -> {
            byte[] once = enc("base64", Bytes.bytes("hello world, hello"));
            byte[] twice = enc("base64", once);
            Expect.equal(Transforms.layers(once), java.util.List.of(" base64"), "one layer");
            Expect.equal(Transforms.layers(twice), java.util.List.of(" base64", " base64"), "two layers");
            Expect.equal(Transforms.layers(enc("base64", enc("gzip", Bytes.bytes("some compressible text text text")))),
                    java.util.List.of(" base64", " gzip"), "base64 around gzip");
            Expect.equal(Transforms.layers(Bytes.bytes("plain text")), java.util.List.of(), "nothing to decode");
            Expect.equal(Transforms.layers(new byte[0]), java.util.List.of(), "empty");
            Expect.equal(Transforms.layers(null), java.util.List.of(), "null");
        });

        Harness.test("smart-decode does not decode ordinary words that merely look like base64", () -> {
            // "somecompressibletexttexttext" is a whole number of base64 groups; decoded it is gibberish.
            byte[] words = Bytes.bytes("some compressible text text text");
            Expect.equal(Transforms.layers(enc("base64", words)), java.util.List.of(" base64"), "stops at the words");
        });

        Harness.test("a hex layer whose length also suits base64 is still decoded, and short words are left alone", () -> {
            byte[] hex = Bytes.bytes("75736572");   // "user"
            Expect.equal(Transforms.layers(hex), java.util.List.of(" ascii hex"), "hex, not base64 gibberish");
            Expect.equal(Transforms.layers(enc("base64", Bytes.bytes("Kyle"))), java.util.List.of(" base64"), "Kyle stays");
            Expect.equal(Transforms.layers(enc("base64", Bytes.bytes("ICBM"))), java.util.List.of(" base64"), "ICBM stays");
            Expect.equal(Transforms.layers(enc("base64", hex)), java.util.List.of(" base64", " ascii hex"), "hex inside base64");
        });

        Harness.test("smart-decode stops at eight layers", () -> {
            byte[] data = Bytes.bytes("hello");
            for (int i = 0; i < Transforms.MOST_LAYERS + 3; i++) data = enc("base64", data);
            Expect.equal(Transforms.layers(data).size(), Transforms.MOST_LAYERS, "capped");
            Expect.equal(Transforms.MOST_LAYERS, 8, "at eight layers in one go");
        });

        Harness.test("the Smart decode button opens one pane per layer found", () -> {
            byte[] data = Bytes.bytes("hello world, hello");
            for (int i = 0; i < 3; i++) data = enc("base64", data);
            String text = Bytes.str(data);
            int[] count = new int[1];
            String[] last = new String[1];
            try {
                DecoderTool[] tool = new DecoderTool[1];
                javax.swing.SwingUtilities.invokeAndWait(() -> { tool[0] = new DecoderTool(); tool[0].restoreState(text); });
                javax.swing.SwingUtilities.invokeAndWait(() -> { });   // the pane's rerun, queued by the new text, has now run
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    tool[0].smartDecodeFirst();
                    count[0] = tool[0].stageCount();
                    last[0] = tool[0].stageText(count[0] - 1);
                });
            } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(count[0], 4, "the first pane and one per layer");
            Expect.equal(last[0], "hello world, hello", "the innermost text");
        });

        Harness.test("expanded named HTML entities decode to their code points", () -> {
            byte[] copy = dec("html", "&copy;");
            Expect.equal(copy.length, 1, "copyright is one Latin-1 byte");
            Expect.equal(copy[0] & 0xff, 169, "copyright code point");
            byte[] guil = dec("html", "&laquo;x&raquo;");
            Expect.equal(guil.length, 3, "two guillemets around x");
            Expect.equal(guil[0] & 0xff, 171, "laquo");
            Expect.equal(guil[2] & 0xff, 187, "raquo");
            Expect.isTrue(dec("html", "&euro;").length > 0, "euro decodes to something");
        });

        Harness.test("an HTML entity past the last code point, or a surrogate, stays as it was", () -> {
            Expect.equal(Bytes.str(dec("html", "X&#x110000;Y")), "X&#x110000;Y", "past U+10FFFF is not deleted");
            Expect.equal(Bytes.str(dec("html", "&#xD800;")), "&#xD800;", "a surrogate is not replaced by a question mark");
            Expect.equal(Bytes.str(dec("html", "&#9999999999;")), "&#9999999999;", "an overflowing number stays literal");
        });

        Harness.test("named HTML entities keep their case", () -> {
            Expect.equal(dec("html", "&Eacute;")[0] & 0xff, 0xc9, "capital E acute");
            Expect.equal(dec("html", "&eacute;")[0] & 0xff, 0xe9, "small e acute");
            Expect.equal(dec("html", "&Uuml;")[0] & 0xff, 0xdc, "capital U umlaut");
            Expect.isTrue(Arrays.equals(dec("html", "&Dagger;"), new byte[] { (byte) 0xe2, (byte) 0x80, (byte) 0xa1 }),
                    "double dagger, not dagger");
            Expect.equal(Bytes.str(dec("html", "&AMP;&LT;")), "&<", "all-caps names HTML defines");
            Expect.equal(Bytes.str(dec("html", "&Amp;")), "&Amp;", "a spelling HTML does not define stays as it was");
        });

        Harness.test("brotli round-trips every small size and alphabet", () -> {
            for (int size = 0; size <= 300; size++) {
                for (int symbols : new int[] { 1, 2, 3, 4, 5, 17, 256 }) {
                    byte[] data = new byte[size];
                    for (int i = 0; i < size; i++) data[i] = (byte) (i * 7 % symbols);
                    Expect.isTrue(Arrays.equals(data, dec("brotli", enc("brotli", data))), size + " bytes of " + symbols);
                }
            }
        });

        Harness.test("brotli round-trips random, skewed and repetitive data across blocks", () -> {
            java.util.Random random = new java.util.Random(7);
            for (int size : new int[] { 1000, 65535, 65536, 65537, 262143, 262144, 262145, 700000 }) {
                byte[] noise = new byte[size], skewed = new byte[size], repeated = new byte[size];
                random.nextBytes(noise);
                for (int i = 0; i < size; i++) {
                    skewed[i] = (byte) Math.min(255, (int) (-Math.log(random.nextDouble()) * 9));
                    repeated[i] = (byte) "a repeated line of text, ".charAt(i % 25);
                }
                for (byte[] data : new byte[][] { noise, skewed, repeated }) {
                    Expect.isTrue(Arrays.equals(data, dec("brotli", enc("brotli", data))), "size " + size);
                }
                Expect.isTrue(enc("brotli", noise).length < size + size / 50 + 400, "noise grows very little at " + size);
                Expect.isTrue(enc("brotli", repeated).length < 400, "repeats shrink at " + size);
            }
        });

        Harness.test("brotli finds repeats far back in the data", () -> {
            byte[] far = new byte[900000];
            java.util.Random random = new java.util.Random(11);
            random.nextBytes(far);
            System.arraycopy(far, 0, far, 600000, 250000);
            byte[] packed = enc("brotli", far);
            Expect.isTrue(Arrays.equals(far, dec("brotli", packed)), "round trip");
            Expect.isTrue(packed.length < 680000, "the repeat is not stored twice: " + packed.length);
        });

        Harness.test("a compressed stage that expands past the unpack limit is refused, not read into memory", () -> {
            // A few kilobytes of gzip can stand for gigabytes; read whole on the
            // event thread that is an OutOfMemoryError the decoder never catches.
            long saved = osertsuite.core.HttpClient.unpackLimitBytes;
            osertsuite.core.HttpClient.unpackLimitBytes = 1 << 20;
            try {
                byte[] big = new byte[4 << 20];
                for (String name : new String[] { "gzip", "deflate", "brotli" }) {
                    byte[] packed = enc(name, big);
                    String outcome;
                    try {
                        outcome = "decoded to " + Transforms.decode(name, packed).length + " bytes";
                    } catch (Transforms.Failure e) {
                        outcome = "refused";
                    } catch (Exception e) {
                        outcome = "failed with " + e;
                    }
                    Expect.equal(outcome, "refused", name);
                }
                Expect.equal(Transforms.guess(enc("gzip", big)), null, "smart-decode does not offer it");
            } finally {
                osertsuite.core.HttpClient.unpackLimitBytes = saved;
            }
        });
    }
}
