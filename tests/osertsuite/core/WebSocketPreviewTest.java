package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

/**
 * The one-line preview kept for every WebSocket frame, which the history shows
 * and a project file carries. A frame may be megabytes, and the preview is 120
 * characters, so the rest of the payload must not be turned into text: hexing a
 * whole 2 MB binary frame allocates hundreds of times its size in garbage, on
 * the single offload thread that every other frame waits behind.
 */
public final class WebSocketPreviewTest {

    private static final com.sun.management.ThreadMXBean MX =
            (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();

    private static WebSocketMessage frame(WebSocketMessage.Op op, byte[] payload) {
        return new WebSocketMessage(1, "example.com", WebSocketMessage.Direction.S2C, op, payload, false);
    }

    private static byte[] random(int bytes) {
        byte[] p = new byte[bytes];
        new Random(3).nextBytes(p);
        return p;
    }

    /** Heap allocated on this thread by the body, in MB. */
    private static long allocatedMb(Runnable body) {
        long before = MX.getCurrentThreadAllocatedBytes();
        body.run();
        return (MX.getCurrentThreadAllocatedBytes() - before) >> 20;
    }

    public void run() {
        Harness.suite("websocket frame preview");

        Harness.test("a binary frame's preview is the first 120 characters of its hex, then an ellipsis", () -> {
            byte[] p = new byte[1000];
            for (int i = 0; i < p.length; i++) p[i] = (byte) (i & 0xFF);
            String expected = Bytes.toHex(Bytes.slice(p, 0, 60)) + "...";
            Expect.equal(frame(WebSocketMessage.Op.BINARY, p).preview(), expected, "hex preview");
        });

        Harness.test("a binary frame shorter than the preview is shown whole, with no ellipsis", () -> {
            byte[] p = {0x00, 0x01, 0x7F, (byte) 0xFF};
            Expect.equal(frame(WebSocketMessage.Op.BINARY, p).preview(), "00017fff", "short hex preview");
        });

        Harness.test("a text frame's preview collapses whitespace and previews a large payload in a bounded allocation", () -> {
            Expect.equal(frame(WebSocketMessage.Op.TEXT, "a  b\t\nc".getBytes(java.nio.charset.StandardCharsets.UTF_8)).preview(),
                    "a b c", "whitespace collapses to single spaces");
            byte[] big = new byte[2 << 20];
            java.util.Arrays.fill(big, (byte) 'a');
            WebSocketMessage m = frame(WebSocketMessage.Op.TEXT, big);
            String[] preview = new String[1];
            long mb = allocatedMb(() -> preview[0] = m.preview());
            Expect.equal(preview[0].length(), 123, "120 characters and an ellipsis");
            Expect.isTrue(mb < 1, "allocated " + mb + " MB to preview a 2 MB text frame");
        });

        Harness.test("previewing a 2 MB binary frame allocates a bounded amount", () -> {
            WebSocketMessage m = frame(WebSocketMessage.Op.BINARY, random(2 << 20));
            String[] preview = new String[1];
            long mb = allocatedMb(() -> preview[0] = m.preview());
            Expect.equal(preview[0].length(), 123, "120 characters and an ellipsis");
            // 2 MB in; a copy of the bytes the preview can show is fine, one
            // formatted string per payload byte is not.
            Expect.isTrue(mb < 32, "allocated " + mb + " MB to preview a 2 MB frame");
        });

        Harness.test("offloading a 2 MB binary frame allocates a bounded amount", () -> {
            try {
                Path dir = Files.createTempDirectory("ws-preview-");
                dir.toFile().deleteOnExit();
                ProjectStore store = new ProjectStore(dir.resolve("frames.store"), 8L * 1024 * 1024);
                try {
                    WebSocketMessage m = frame(WebSocketMessage.Op.BINARY, random(2 << 20));
                    long mb = allocatedMb(() -> {
                        try { m.offload(store); } catch (Exception e) { throw new RuntimeException(e); }
                    });
                    Expect.isTrue(m.offloaded(), "the payload moved to disk");
                    Expect.equal(m.preview().length(), 123, "120 characters and an ellipsis from the snapshot");
                    Expect.isTrue(mb < 48, "allocated " + mb + " MB to offload a 2 MB frame");
                } finally {
                    store.close();
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }
}
