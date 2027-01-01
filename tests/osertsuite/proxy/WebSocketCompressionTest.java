package osertsuite.proxy;

import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Messages of a WebSocket whose two ends agreed on compression, which they can
 * when the proxy is set to leave Sec-WebSocket-Extensions in the handshake. The
 * first byte of a message's first frame says that it is compressed, in a bit RFC
 * 6455 reserves for extensions; without it the receiver takes the compressed
 * bytes for the message.
 */
public final class WebSocketCompressionTest {

    private static final int COMPRESSED = 0x40;
    private static final String MESSAGE = "hello hello hello from a compressed message";

    public void run() {
        Harness.suite("websocket compression");

        Harness.test("a frame keeps the bits an extension set, masked or not", () -> {
            for (int bits : new int[]{0, 0x40, 0x20, 0x10, 0x70}) {
                for (boolean mask : new boolean[]{false, true}) {
                    byte[] wire = WebSocketFrame.encode(true, bits, 1, new byte[]{1, 2, 3}, mask);
                    Expect.equal(wire[0] & 0xFF, 0x80 | bits | 1, "the first byte on the wire");
                    Expect.equal(read(wire).get(0).rsv, bits, "the bits read back");
                }
            }
        });

        Harness.test("bits that are not an extension's do not reach the opcode or the end-of-message mark", () -> {
            byte[] wire = WebSocketFrame.encode(false, 0xFF, 1, new byte[0], false);
            Expect.equal(wire[0] & 0xFF, 0x71, "only the three reserved bits are taken");
        });

        for (boolean toServer : new boolean[]{true, false}) {
            String way = toServer ? "to the server" : "to the browser";

            Harness.test("a compressed message sent " + way + " can still be read there", () -> {
                WebSocketFrame f = relay(toServer, List.of(), null, frame(true, COMPRESSED, 1, deflate(MESSAGE), toServer)).get(0);
                Expect.equal(f.rsv, COMPRESSED, "it is still marked as compressed");
                Expect.equal(inflate(f.payload), MESSAGE, "the message");
            });

            Harness.test("a compressed message in several frames " + way + " is marked on its first frame only", () -> {
                byte[] z = deflate(MESSAGE);
                List<WebSocketFrame> out = relay(toServer, List.of(), null,
                        frame(false, COMPRESSED, 1, Arrays.copyOfRange(z, 0, 5), toServer),
                        frame(true, 0, 0, Arrays.copyOfRange(z, 5, z.length), toServer));
                Expect.equal(out.size(), 2, "frames");
                Expect.equal(out.get(0).rsv, COMPRESSED, "the first frame");
                Expect.equal(out.get(1).rsv, 0, "the second frame");
            });

            Harness.test("match and replace leaves a compressed message " + way + " alone, and still changes a plain one", () -> {
                byte[] raw = "abc".getBytes(StandardCharsets.UTF_8); // stands for compressed bytes that happen to match
                List<WebSocketFrame> out = relay(toServer, List.of(new MatchReplaceRule(true, MatchReplaceRule.WS_BOTH, "b", "XX", "")), null,
                        frame(true, COMPRESSED, 1, raw, toServer), frame(true, 0, 1, raw, toServer));
                Expect.equal(text(out.get(0)), "abc", "the compressed message");
                Expect.equal(text(out.get(1)), "aXXc", "the plain message");
            });

            Harness.test("a compressed message " + way + " that is replaced while held goes out as the plain message it now is", () -> {
                WebSocketFrame f = relay(toServer, List.of(), m -> WsInterceptor.Decision.edit("new".getBytes(StandardCharsets.UTF_8)),
                        frame(true, COMPRESSED, 1, deflate(MESSAGE), toServer)).get(0);
                Expect.equal(text(f), "new", "the message");
                Expect.equal(f.rsv, 0, "it is not marked as compressed");
            });

            Harness.test("a compressed message " + way + " that is held and forwarded unchanged stays marked", () -> {
                WebSocketFrame f = relay(toServer, List.of(), m -> WsInterceptor.Decision.forward(),
                        frame(true, COMPRESSED, 1, deflate(MESSAGE), toServer)).get(0);
                Expect.equal(f.rsv, COMPRESSED, "it is still marked as compressed");
                Expect.equal(inflate(f.payload), MESSAGE, "the message");
            });
        }

        Harness.test("an edited first frame of a longer compressed message stays marked: the rest of it is still compressed", () -> {
            List<WebSocketFrame> out = relay(true, List.of(), m -> WsInterceptor.Decision.edit(new byte[]{9}),
                    frame(false, COMPRESSED, 1, new byte[]{1, 2}, true), frame(true, 0, 0, new byte[]{3}, true));
            Expect.equal(out.get(0).rsv, COMPRESSED, "the first frame");
        });
    }

    /** What the other end receives when one end sends these frames through a relay. */
    private static List<WebSocketFrame> relay(boolean toServer, List<MatchReplaceRule> rules, WsInterceptor interceptor, byte[]... frames) {
        ByteArrayOutputStream sent = new ByteArrayOutputStream(), toClient = new ByteArrayOutputStream(), toUpstream = new ByteArrayOutputStream();
        for (byte[] f : frames) sent.writeBytes(f);
        // The quiet end stays connected until the speaking end's frames have all been passed on.
        CountDownLatch done = new CountDownLatch(1);
        InputStream speaking = new ByteArrayInputStream(sent.toByteArray()) {
            @Override public synchronized int read() {
                int b = super.read();
                if (b < 0) done.countDown();
                return b;
            }
        };
        InputStream quiet = new InputStream() {
            @Override public int read() throws IOException {
                try { done.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { throw new IOException(e); }
                return -1;
            }
        };
        // Interception is a global switch an earlier test may have left on.
        boolean wasIntercepting = WebSocketConnection.intercepting;
        WebSocketConnection.intercepting = interceptor != null;
        if (interceptor != null) WebSocketConnection.setInterceptor(interceptor);
        try {
            new WebSocketConnection(new SuiteContext(), new HttpService("h", 80, false), toClient, toUpstream, rules)
                    .run(toServer ? speaking : quiet, toServer ? quiet : speaking);
        } finally {
            WebSocketConnection.intercepting = wasIntercepting;
            if (interceptor != null) WebSocketConnection.setInterceptor(null);
        }
        return read((toServer ? toUpstream : toClient).toByteArray());
    }

    private static byte[] frame(boolean fin, int rsv, int opcode, byte[] payload, boolean fromBrowser) {
        return WebSocketFrame.encode(fin, rsv, opcode, payload, fromBrowser);
    }

    private static List<WebSocketFrame> read(byte[] wire) {
        List<WebSocketFrame> out = new ArrayList<>();
        InputStream in = new ByteArrayInputStream(wire);
        try { for (WebSocketFrame f; (f = WebSocketFrame.read(in)) != null; ) out.add(f); }
        catch (IOException e) { throw new RuntimeException(e); }
        return out;
    }

    private static String text(WebSocketFrame f) { return new String(f.payload, StandardCharsets.UTF_8); }

    /** As RFC 7692 has it: raw deflate, flushed, without the four bytes every flush ends in. */
    private static byte[] deflate(String s) {
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        d.setInput(s.getBytes(StandardCharsets.UTF_8));
        byte[] buf = new byte[1000];
        int n = d.deflate(buf, 0, buf.length, Deflater.SYNC_FLUSH);
        d.end();
        return Arrays.copyOf(buf, n - 4);
    }

    private static String inflate(byte[] z) {
        Inflater i = new Inflater(true);
        byte[] in = Arrays.copyOf(z, z.length + 4);
        in[z.length + 2] = in[z.length + 3] = (byte) 0xFF;
        i.setInput(in);
        byte[] buf = new byte[1000];
        try { return new String(buf, 0, i.inflate(buf), StandardCharsets.UTF_8); }
        catch (java.util.zip.DataFormatException e) { throw new RuntimeException(e); }
        finally { i.end(); }
    }
}
