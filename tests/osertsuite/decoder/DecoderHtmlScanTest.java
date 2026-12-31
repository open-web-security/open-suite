package osertsuite.decoder;

import osertsuite.core.Bytes;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * HTML decode runs on the event thread (and again on every keystroke in the
 * first pane). A form body or query string full of '&' and no ';' must not
 * make it scan to the end of the data once per '&'.
 */
public final class DecoderHtmlScanTest {

    public void run() {
        Harness.suite("decoder html scan");

        Harness.test("html decode of many '&' without ';' stays linear", () -> {
            // A quadratic scan would take minutes at this size, so the limit is loose enough for a slow runner. 400 KB, like "a=1&b=2&..." with 200k ampersands and no semicolon
            byte[] in = Bytes.bytes("a&".repeat(200_000));
            long t0 = System.nanoTime();
            byte[] out;
            try { out = Transforms.decode("html", in); } catch (Exception e) { throw new RuntimeException(e); }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Expect.equal(out.length, in.length, "unchanged");
            Expect.isTrue(ms < 3000, "html decode of 400 KB took " + ms + " ms");
        });
    }
}
