package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/**
 * Packed bodies unpacked at the same moment share one limit's worth of memory, so a hostile
 * site sending many small bodies that each unpack to the limit cannot use up the memory.
 */
public final class UnpackBudgetTest {

    private static byte[] gzipOfZeros(int bytes) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (GZIPOutputStream g = new GZIPOutputStream(bo)) { g.write(new byte[bytes]); }
            return bo.toByteArray();
        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    /** Gives {@code first} bytes, then waits until let go before giving the rest. */
    private static final class Held extends InputStream {
        final int first, total;
        final CountDownLatch reached = new CountDownLatch(1), letGo = new CountDownLatch(1);
        int given;
        Held(int first, int total) { this.first = first; this.total = total; }
        @Override public int read() { throw new UnsupportedOperationException(); }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (given >= total) return -1;
            if (given >= first) {
                reached.countDown();
                try { if (!letGo.await(30, TimeUnit.SECONDS)) throw new IOException("never let go"); }
                catch (InterruptedException e) { throw new IOException(e); }
            }
            int n = Math.min(len, (given < first ? first : total) - given);
            given += n;
            return n;
        }
    }

    public void run() {
        Harness.suite("unpack budget");

        Harness.test("bodies unpacked at the same moment share one limit; each one past it stays as received", () -> {
            long was = HttpClient.unpackLimitBytes;
            HttpClient.unpackLimitBytes = 8 << 20;
            Held slow = new Held(6 << 20, 7 << 20);
            try {
                Object[] got = new Object[1];
                Thread t = new Thread(() -> {
                    try { got[0] = HttpClient.readAll(slow, 8 << 20); } catch (Throwable e) { got[0] = e; }
                });
                t.start();
                Expect.isTrue(slow.reached.await(30, TimeUnit.SECONDS), "the first body is part way through");
                Expect.isTrue(HttpClient.unpackingNow() >= 6 << 20, "what it holds is counted");

                // A second body of 4 MB is under the limit alone, but not beside the first.
                try {
                    HttpClient.decodeBody("gzip", gzipOfZeros(4 << 20), 8 << 20);
                    Expect.isTrue(false, "the second body must not be unpacked while the first holds the room");
                } catch (HttpClient.BodyTooLarge expected) { }

                // As received: unpack leaves the body and its header alone.
                HttpMessage m = new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\n\r\n").getBytes());
                byte[] packed = gzipOfZeros(4 << 20);
                m.setBody(packed);
                HttpClient.unpack(m);
                Expect.equal("gzip", m.header("Content-Encoding"), "the body is still marked packed");
                Expect.isTrue(java.util.Arrays.equals(packed, m.body()), "the body is the one received");

                slow.letGo.countDown();
                t.join(30_000);
                Expect.isTrue(got[0] instanceof byte[] b && b.length == 7 << 20, "the first body unpacked whole: " + got[0]);
                Expect.equal(0L, HttpClient.unpackingNow(), "nothing is counted once both are done");

                byte[] now = HttpClient.decodeBody("gzip", gzipOfZeros(4 << 20), 8 << 20);
                Expect.equal(4 << 20, now.length, "with the room free again the second body unpacks");
                Expect.equal(0L, HttpClient.unpackingNow(), "and gives its room back");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                slow.letGo.countDown();
                HttpClient.unpackLimitBytes = was;
            }
        });

        Harness.test("a body past its own limit gives back what it held", () -> {
            try {
                HttpClient.decodeBody("gzip", gzipOfZeros(3 << 20), 1 << 20);
                Expect.isTrue(false, "over its own limit");
            } catch (HttpClient.BodyTooLarge expected) {
            } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
            Expect.equal(0L, HttpClient.unpackingNow(), "nothing is left counted");
        });
    }
}
