package osertsuite.core;

import osertsuite.fuzz.SeedsAccess;
import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/** What a server sends back, changed in the ways a hostile or broken server changes it. */
public final class ResponseFuzzTest {

    /**
     * A brotli stream names the window it needs in its first bytes, up to 16 MiB, and the decoder makes room for it
     * before a byte is unpacked: a few bytes of input can cost that much, whatever the limit on the body.
     */
    private static final long BROTLI_WINDOW = 32L << 20;

    private static byte[] gzip(byte[] b) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(o)) { g.write(b); }
        return o.toByteArray();
    }

    private static byte[] deflate(byte[] b) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (DeflaterOutputStream g = new DeflaterOutputStream(o)) { g.write(b); }
        return o.toByteArray();
    }

    public void run() {
        Harness.suite("fuzz: what a server sends back");

        Harness.test("a response read the way the client reads it, and looked into, does not throw, hang or over-allocate", () ->
            Fuzz.target("http-response", SeedsAccess.responses(), Fuzz.expecting(IOException.class), Fuzz.Allowance.DEFAULT, input -> {
                byte[] raw = HttpClient.readResponse(new ByteArrayInputStream(input), "GET");
                SeedsAccess.lookInto(new HttpMessage(raw));
            }));

        Harness.test("a response to a HEAD, and one read as a stream, are read as safely", Fuzz.body(() -> {
            Fuzz.target("http-response-head", SeedsAccess.responses(), Fuzz.expecting(IOException.class), Fuzz.Allowance.DEFAULT, input ->
                HttpClient.readResponse(new ByteArrayInputStream(input), "HEAD"));
            Fuzz.target("http-response-stream", SeedsAccess.responses(), Fuzz.expecting(IOException.class), Fuzz.Allowance.DEFAULT, input ->
                HttpClient.readResponse(new ByteArrayInputStream(input), "GET", null, 0, new boolean[2], true));
        }));

        Harness.test("a packed body that unpacks to more than it may is refused, and no packed bytes get past the limit", Fuzz.body(() -> {
            List<byte[]> seeds = new ArrayList<>();
            byte[] text = SeedsAccess.bytes("<html>".repeat(400));
            seeds.add(gzip(text));
            seeds.add(deflate(text));
            seeds.add(gzip(new byte[200_000]));      // a body that is all one byte packs very small: the bomb
            seeds.add(deflate(new byte[200_000]));
            final int max = 1 << 20;
            for (String enc : new String[]{"gzip", "deflate", "br", "x-gzip", "identity", "compress", "gzip, br"}) {
                Fuzz.target("decode-" + enc, seeds, Fuzz.expecting(IOException.class), new Fuzz.Allowance(4L * max + (enc.contains("br") ? BROTLI_WINDOW : 0), 64), input -> {
                    byte[] out = HttpClient.decodeBody(enc, input, max);
                    if (out != null && out.length > max) throw new AssertionError("unpacked to " + out.length + " past the limit " + max);
                });
            }
        }));
    }
}
