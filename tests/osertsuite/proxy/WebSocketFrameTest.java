package osertsuite.proxy;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Tests the WebSocket frame codec: encode then read must round-trip the payload
 * in both masked (client-to-server) and unmasked (server-to-client) directions,
 * across the three length encodings, and masked bytes must differ on the wire.
 */
public final class WebSocketFrameTest {

    private static byte[] roundTrip(byte[] payload, boolean mask) {
        try {
            byte[] wire = WebSocketFrame.encode(true, 1, payload, mask);
            WebSocketFrame f = WebSocketFrame.read(new ByteArrayInputStream(wire));
            Expect.notNull(f, "frame read back");
            return f.payload;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void run() {
        Harness.suite("websocket frames");

        Harness.test("a masked text frame round-trips to the same payload", () -> {
            byte[] p = "hello websocket".getBytes(StandardCharsets.UTF_8);
            Expect.isTrue(Arrays.equals(p, roundTrip(p, true)), "masked round-trip");
        });

        Harness.test("an unmasked frame round-trips to the same payload", () -> {
            byte[] p = "server says hi".getBytes(StandardCharsets.UTF_8);
            Expect.isTrue(Arrays.equals(p, roundTrip(p, false)), "unmasked round-trip");
        });

        Harness.test("the 16-bit and 64-bit length encodings round-trip", () -> {
            byte[] medium = new byte[1000];   // uses the 126 / 16-bit length
            byte[] large = new byte[70000];   // uses the 127 / 64-bit length
            for (int i = 0; i < medium.length; i++) medium[i] = (byte) (i & 0xFF);
            for (int i = 0; i < large.length; i++) large[i] = (byte) (i * 7 & 0xFF);
            Expect.isTrue(Arrays.equals(medium, roundTrip(medium, true)), "1000-byte masked");
            Expect.isTrue(Arrays.equals(large, roundTrip(large, false)), "70000-byte unmasked");
        });

        Harness.test("reading a frame costs what the frame holds: a stream of empty ones does not make a buffer for each", () -> {
            // A ping with nothing in it is two bytes. The reader made room for eight thousand more to read a payload with.
            byte[] one = WebSocketFrame.encode(true, 9, new byte[0], false);
            byte[] wire = new byte[one.length * 2000];
            for (int i = 0; i < 2000; i++) System.arraycopy(one, 0, wire, i * one.length, one.length);
            java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(wire);
            long before = osertsuite.testkit.Fuzz.allocatedBytes();
            int frames = 0;
            try { while (WebSocketFrame.read(in) != null) frames++; } catch (java.io.IOException e) { throw new RuntimeException(e); }
            long used = osertsuite.testkit.Fuzz.allocatedBytes() - before;
            Expect.equal(frames, 2000, "every frame is read");
            Expect.isTrue(used < 2000L * 512, "2000 empty frames took " + used + " bytes, which is more than 512 for each");
        });

        Harness.test("a frame declaring 64 MiB is read in small pieces, not allocated whole up front", () -> {
            // Header only: fin text frame, 64-bit length declaring 64 MiB, then nothing.
            byte[] header = new byte[]{(byte) 0x82, 0x7F, 0, 0, 0, 0, 4, 0, 0, 0};
            int[] biggestRead = new int[1];
            java.io.InputStream in = new java.io.InputStream() {
                private int at;
                @Override public int read() {
                    return at < header.length ? header[at++] & 0xFF : -1;
                }
                @Override public int read(byte[] b, int off, int len) {
                    biggestRead[0] = Math.max(biggestRead[0], len);
                    if (at >= header.length) return -1;
                    int n = Math.min(len, header.length - at);
                    System.arraycopy(header, at, b, off, n);
                    at += n;
                    return n;
                }
            };
            boolean refused = false;
            try {
                WebSocketFrame.read(in);
            } catch (java.io.IOException expected) {
                refused = true;
            }
            Expect.isTrue(refused, "a truncated 64 MiB frame is refused at end of stream");
            Expect.isTrue(biggestRead[0] > 0 && biggestRead[0] <= 8192,
                    "payload bytes are requested a piece at a time, largest request was " + biggestRead[0]);
        });

        Harness.test("masking actually obscures the payload on the wire", () -> {
            byte[] p = "secret".getBytes(StandardCharsets.UTF_8);
            byte[] wire = WebSocketFrame.encode(true, 1, p, true);
            // The literal payload must not appear verbatim in a masked frame.
            boolean verbatim = indexOf(wire, p) >= 0;
            Expect.isFalse(verbatim, "masked payload present verbatim");
        });
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }
}
