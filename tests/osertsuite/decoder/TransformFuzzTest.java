package osertsuite.decoder;

import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/** What is pasted into the Decoder, which is often from a server, taken through every decode and the guess at one. */
public final class TransformFuzzTest {

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    private static List<byte[]> seeds() throws Exception {
        List<byte[]> r = new ArrayList<>();
        r.add(b("SGVsbG8sIHdvcmxkIQ=="));
        r.add(b("48 65 6c 6c 6f 2c 20 77 6f 72 6c 64"));
        r.add(b("48656c6c6f2c20776f726c64"));
        r.add(b("110 145 154 154 157"));
        r.add(b("01001000 01100101 01101100"));
        r.add(b("a%20b%3Dc%2f%e9%zz+%"));
        r.add(b("&lt;a href=&quot;x&quot;&gt;&amp;&#65;&#x41;&#xZZ;&#99999999999;&nbsp;&unknown;"));
        r.add(b("eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.c2ln"));
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(o)) { g.write(b("<html>".repeat(100))); }
        r.add(o.toByteArray());
        o = new ByteArrayOutputStream();
        try (DeflaterOutputStream g = new DeflaterOutputStream(o)) { g.write(b("<html>".repeat(100))); }
        r.add(o.toByteArray());
        r.add(BrotliEncoder.encode(b("<html>".repeat(100))));
        r.add(b("plain text, nothing to decode"));
        return r;
    }

    public void run() {
        Harness.suite("fuzz: what is pasted into the Decoder");

        Harness.test("every decode, every encode and the guess at a decode take any bytes without a throw, a hang or an over-large allocation", Fuzz.body(() ->
            Fuzz.target("decoder", seeds(), Fuzz.expecting(Transforms.Failure.class, IOException.class), allowance(), input -> {
                for (String name : new String[]{"url", "html", "base64", "ascii hex", "hex", "octal", "binary", "gzip", "deflate", "brotli"}) {
                    try { Transforms.decode(name, input); } catch (Transforms.Failure | IOException refused) { /* said no, which is allowed */ }
                    Transforms.encode(name, input);
                }
                Transforms.guess(input);
                Transforms.spacedHex(input);
                Transforms.looseHex(new String(input, StandardCharsets.ISO_8859_1));
            })));
    }

    /**
     * A brotli stream names the window it needs in its first bytes, up to 16 MiB, and the decoder makes room for it before a
     * byte is unpacked: a few bytes of input can cost that much, whatever the limit on the output.
     */
    private static Fuzz.Allowance allowance() {
        return new Fuzz.Allowance(40L << 20, 64);
    }
}
