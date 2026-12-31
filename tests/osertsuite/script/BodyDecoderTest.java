package osertsuite.script;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * A check reads a response as text, whatever encoding the server used: it is
 * decoded on a copy, never in the stored entry, and never past a size limit.
 */
public final class BodyDecoderTest {

    private static final int LIMIT = 2 * 1024 * 1024;

    private static HttpMessage response(String encoding, byte[] body) {
        byte[] head = Bytes.bytes("HTTP/1.1 200 OK\r\n" + (encoding == null ? "" : "Content-Encoding: " + encoding + "\r\n")
                + "Content-Length: " + body.length + "\r\n\r\n");
        byte[] raw = Arrays.copyOf(head, head.length + body.length);
        System.arraycopy(body, 0, raw, head.length, body.length);
        return new HttpMessage(raw);
    }

    private static byte[] gzip(byte[] b) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream g = new GZIPOutputStream(out)) { g.write(b); }
            return out.toByteArray();
        } catch (IOException e) { throw new AssertionError(e); }
    }

    private static byte[] deflate(byte[] b, boolean raw) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (DeflaterOutputStream d = new DeflaterOutputStream(out, new Deflater(Deflater.DEFAULT_COMPRESSION, raw))) { d.write(b); }
            return out.toByteArray();
        } catch (IOException e) { throw new AssertionError(e); }
    }

    /** "hello" as a brotli stream. */
    private static final byte[] BROTLI_HELLO = {0x0b, 0x02, (byte) 0x80, 'h', 'e', 'l', 'l', 'o', 0x03};

    public void run() {
        Harness.suite("body decoder");

        Harness.test("gzip, brotli, zlib and raw deflate bodies are decoded", () -> {
            byte[] plain = Bytes.bytes("key AKIAABCDEFGHIJKLMNOP here");
            for (Object[] c : new Object[][]{{"gzip", gzip(plain)}, {"deflate", deflate(plain, false)}, {"deflate", deflate(plain, true)}}) {
                BodyDecoder.Decoded d = BodyDecoder.decode(response((String) c[0], (byte[]) c[1]), LIMIT);
                Expect.equal(d.message().bodyText(), "key AKIAABCDEFGHIJKLMNOP here", c[0] + " body");
                Expect.isNull(d.message().header("Content-Encoding"), "the header is gone");
                Expect.equal(d.message().header("Content-Length"), String.valueOf(plain.length), "length follows");
                Expect.isFalse(d.tooLarge(), "not too large");
            }
            Expect.equal(BodyDecoder.decode(response("br", BROTLI_HELLO), LIMIT).message().bodyText(), "hello", "brotli body");
        });

        Harness.test("stacked encodings are undone last to first", () -> {
            byte[] plain = Bytes.bytes("stacked");
            BodyDecoder.Decoded d = BodyDecoder.decode(response("deflate, gzip", gzip(deflate(plain, false))), LIMIT);
            Expect.equal(d.message().bodyText(), "stacked", "both undone");
        });

        Harness.test("the stored response is not altered", () -> {
            HttpMessage stored = response("gzip", gzip(Bytes.bytes("secret")));
            byte[] before = stored.raw().clone();
            BodyDecoder.decode(stored, LIMIT);
            Expect.isTrue(Arrays.equals(stored.raw(), before), "the bytes are the same");
            Expect.equal(stored.header("Content-Encoding"), "gzip", "still encoded");
        });

        Harness.test("a body that decodes to far more than the limit is stopped at it", () -> {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (OutputStream g = new GZIPOutputStream(out)) {
                byte[] zeros = new byte[1 << 20];
                for (int i = 0; i < 300; i++) g.write(zeros);
            } catch (IOException e) { throw new AssertionError(e); }
            long start = System.nanoTime();
            BodyDecoder.Decoded d = BodyDecoder.decode(response("gzip", out.toByteArray()), LIMIT);
            Expect.isTrue(d.tooLarge(), "too large");
            Expect.isTrue((System.nanoTime() - start) / 1_000_000 < 2000, "stopped early");
        });

        Harness.test("a body that will not decode is given as received", () -> {
            byte[] junk = Bytes.bytes("this is not gzip");
            BodyDecoder.Decoded d = BodyDecoder.decode(response("gzip", junk), LIMIT);
            Expect.equal(d.message().bodyText(), "this is not gzip", "as received");
            Expect.equal(d.message().header("Content-Encoding"), "gzip", "header kept");
            Expect.isFalse(d.tooLarge(), "not too large");
            Expect.equal(BodyDecoder.decode(response("zstd", junk), LIMIT).message().bodyText(), "this is not gzip", "an unknown encoding too");
        });

        Harness.test("an unencoded body over the limit is too large, and one under it is not", () -> {
            Expect.isTrue(BodyDecoder.decode(response(null, new byte[3 * 1024 * 1024]), LIMIT).tooLarge(), "3 MB");
            Expect.isFalse(BodyDecoder.decode(response(null, new byte[1000]), LIMIT).tooLarge(), "1 KB");
            Expect.isFalse(BodyDecoder.decode(response("identity", new byte[1000]), LIMIT).tooLarge(), "identity");
        });
        Harness.test("an empty body that is said to be encoded is left alone", () -> {
            BodyDecoder.Decoded d = BodyDecoder.decode(response("gzip", new byte[0]), LIMIT);
            Expect.isFalse(d.tooLarge(), "not too large");
            Expect.equal(d.message().header("Content-Encoding"), "gzip", "nothing was decoded");
        });

        Harness.test("the rest of the suite decodes a body the same way, and still leaves one that will not decode", () -> {
            byte[] plain = Bytes.bytes("stacked");
            HttpMessage both = response("deflate, gzip", gzip(deflate(plain, false)));
            osertsuite.core.HttpClient.unpack(both);
            Expect.equal(both.bodyText(), "stacked", "stacked encodings are undone");
            Expect.isNull(both.header("Content-Encoding"), "the header is gone");
            HttpMessage raw = response("deflate", deflate(plain, true));
            osertsuite.core.HttpClient.unpack(raw);
            Expect.equal(raw.bodyText(), "stacked", "a raw deflate body too");
            HttpMessage junk = response("gzip", Bytes.bytes("not gzip"));
            osertsuite.core.HttpClient.unpack(junk);
            Expect.equal(junk.bodyText(), "not gzip", "left as received");
            Expect.equal(junk.header("Content-Encoding"), "gzip", "with its header");
        });
    }
}
