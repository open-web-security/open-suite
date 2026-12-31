package osertsuite.proxy.h2;

import osertsuite.fuzz.SeedsAccess;
import osertsuite.proxy.WebSocketFrame;
import osertsuite.race.h2.Hpack;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** The binary framings: HTTP/2 frames and header blocks, and WebSocket frames. */
public final class H2FuzzTest {

    private static byte[] cat(byte[]... parts) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (byte[] p : parts) o.writeBytes(p);
        return o.toByteArray();
    }

    private static List<String[]> fields(String... kv) {
        List<String[]> l = new ArrayList<>();
        for (int i = 0; i < kv.length; i += 2) l.add(new String[]{kv[i], kv[i + 1]});
        return l;
    }

    public void run() {
        Harness.suite("fuzz: HTTP/2 frames, header blocks, and WebSocket frames");

        Harness.test("an HTTP/2 frame is read, or refused with the error HTTP/2 names, and no frame makes room for more than it carries", Fuzz.body(() -> {
            List<byte[]> seeds = new ArrayList<>();
            seeds.add(H2Frames.encode(H2Frames.SETTINGS, 0, 0, new byte[]{0, 3, 0, 0, 0, 100}));
            seeds.add(H2Frames.encode(H2Frames.HEADERS, H2Frames.END_HEADERS | H2Frames.END_STREAM, 1, new byte[]{(byte) 0x82, (byte) 0x84, (byte) 0x87}));
            seeds.add(H2Frames.encode(H2Frames.DATA, H2Frames.END_STREAM, 1, "hello".getBytes()));
            seeds.add(H2Frames.encode(H2Frames.WINDOW_UPDATE, 0, 0, H2Frames.int32(65535)));
            seeds.add(H2Frames.encode(H2Frames.PING, 0, 0, new byte[8]));
            seeds.add(H2Frames.encode(H2Frames.GOAWAY, 0, 0, new byte[]{0, 0, 0, 1, 0, 0, 0, 0}));
            seeds.add(H2Frames.encode(H2Frames.RST_STREAM, 0, 3, H2Frames.int32(8)));
            Fuzz.target("h2-frame", seeds, Fuzz.expecting(IOException.class, H2Exception.class), Fuzz.Allowance.DEFAULT, input -> {
                ByteArrayInputStream in = new ByteArrayInputStream(input);
                H2Frames.Frame f;
                while ((f = H2Frames.read(in, H2Frames.DEFAULT_MAX_FRAME)) != null) { f.payload(); }
            });
        }));

        Harness.test("a header block is decoded, or refused as a compression error, and what the encoder writes the decoder reads back", Fuzz.body(() -> {
            Hpack.Encoder enc = new Hpack.Encoder(4096);
            List<byte[]> seeds = new ArrayList<>();
            seeds.add(enc.encode(fields(":method", "GET", ":path", "/a", ":scheme", "https", ":authority", "example.com", "cookie", "a=b")));
            seeds.add(enc.encode(fields("content-type", "text/html", "x-long", "v".repeat(3000), "set-cookie", "q=1; Path=/")));
            seeds.add(new byte[]{(byte) 0x82, (byte) 0x86, (byte) 0x84, (byte) 0x41, (byte) 0x8c, (byte) 0xf1, (byte) 0xe3, (byte) 0xc2, (byte) 0xe5, (byte) 0xf2, 0x3a, 0x6b, (byte) 0xa0, (byte) 0xab, (byte) 0x90, (byte) 0xf4, (byte) 0xff});
            seeds.add(new byte[]{0x3f, (byte) 0xe1, 0x1f});   // a table size update
            Fuzz.target("hpack-decode", seeds, Fuzz.expecting(Hpack.HpackException.class), Fuzz.Allowance.DEFAULT, input ->
                new Hpack.Decoder(4096).decode(input));
            Random r = new Random(Fuzz.SEED);
            for (int i = 0; i < 300; i++) {
                List<String[]> in = new ArrayList<>();
                int n = 1 + r.nextInt(8);
                for (int k = 0; k < n; k++) {
                    StringBuilder v = new StringBuilder();
                    int len = r.nextInt(r.nextBoolean() ? 20 : 600);
                    for (int j = 0; j < len; j++) v.append((char) (32 + r.nextInt(95)));
                    in.add(new String[]{"x-" + Integer.toString(r.nextInt(50), 36), v.toString()});
                }
                Hpack.Encoder e = new Hpack.Encoder(4096);
                Hpack.Decoder d = new Hpack.Decoder(4096);
                for (int round = 0; round < 3; round++) {   // the tables of both sides grow together, which is where a mismatch shows
                    List<String[]> out = d.decode(e.encode(in));
                    Expect.equal(out.size(), in.size(), "the fields read back are as many as were written");
                    for (int k = 0; k < in.size(); k++) {
                        Expect.equal(out.get(k)[0], in.get(k)[0], "a field name read back");
                        Expect.equal(out.get(k)[1], in.get(k)[1], "a field value read back");
                    }
                }
            }
        }));

        Harness.test("a whole HTTP/2 connection fed changed frames ends without an error of its own and without a thread lost", Fuzz.body(() -> {
            Hpack.Encoder enc = new Hpack.Encoder(4096);
            byte[] preface = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".getBytes();
            byte[] settings = H2Frames.encode(H2Frames.SETTINGS, 0, 0, new byte[]{0, 3, 0, 0, 0, 20, 0, 4, 0, 1, 0, 0});
            byte[] ack = H2Frames.encode(H2Frames.SETTINGS, H2Frames.ACK, 0, new byte[0]);
            byte[] get = enc.encode(List.of(new String[]{":method", "GET"}, new String[]{":scheme", "https"}, new String[]{":authority", "example.test"},
                    new String[]{":path", "/a?x=1"}, new String[]{"cookie", "a=b"}));
            byte[] post = enc.encode(List.of(new String[]{":method", "POST"}, new String[]{":scheme", "https"}, new String[]{":authority", "example.test"},
                    new String[]{":path", "/p"}, new String[]{"content-length", "5"}, new String[]{"content-type", "text/plain"}));
            List<byte[]> seeds = new ArrayList<>();
            seeds.add(cat(preface, settings, ack, H2Frames.encode(H2Frames.HEADERS, H2Frames.END_HEADERS | H2Frames.END_STREAM, 1, get)));
            seeds.add(cat(preface, settings, H2Frames.encode(H2Frames.HEADERS, H2Frames.END_HEADERS, 1, post),
                    H2Frames.encode(H2Frames.DATA, H2Frames.END_STREAM, 1, "hello".getBytes())));
            seeds.add(cat(preface, settings, H2Frames.encode(H2Frames.HEADERS, 0, 3, java.util.Arrays.copyOf(get, 5)),
                    H2Frames.encode(H2Frames.CONTINUATION, H2Frames.END_HEADERS | H2Frames.END_STREAM, 3, java.util.Arrays.copyOfRange(get, 5, get.length))));
            seeds.add(cat(preface, settings, H2Frames.encode(H2Frames.PING, 0, 0, new byte[8]), H2Frames.encode(H2Frames.WINDOW_UPDATE, 0, 0, H2Frames.int32(1000)),
                    H2Frames.encode(H2Frames.PRIORITY, 0, 5, new byte[]{0, 0, 0, 1, 10}), H2Frames.encode(H2Frames.RST_STREAM, 0, 7, H2Frames.int32(8)),
                    H2Frames.encode(H2Frames.GOAWAY, 0, 0, new byte[]{0, 0, 0, 1, 0, 0, 0, 0})));
            // The streams of a session run on threads of their own, which the session does not wait for: a case is over when
            // the session has returned and every request it dispatched has been answered or dropped, and only then is it asked
            // whether one of those threads ended with an error. (What those threads allocate is not counted against the case.)
            List<Throwable> lost = java.util.Collections.synchronizedList(new ArrayList<>());
            java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();
            Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((th, e) -> { if (th.getName().startsWith("proxy-h2-stream-")) lost.add(e); else if (before != null) before.uncaughtException(th, e); });
            try {
                Fuzz.target("h2-session", seeds, Fuzz.expecting(IOException.class), new Fuzz.Allowance(24L << 20, 256), input -> {
                    lost.clear();
                    H2Session session = new H2Session(new ByteArrayInputStream(input), java.io.OutputStream.nullOutputStream(), () -> { },
                            (head, body, respond) -> {
                                inFlight.incrementAndGet();
                                try { respond.send("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes()); }
                                finally { inFlight.decrementAndGet(); }
                            },
                            1 << 20, new H2Session.Budget(() -> 4 << 20), what -> { });
                    session.run();
                    for (int waited = 0; inFlight.get() > 0 && waited < 1000; waited++) Thread.sleep(1);
                    if (!lost.isEmpty()) throw new AssertionError("a thread of the session ended with " + lost.get(0), lost.get(0));
                });
            } finally { Thread.setDefaultUncaughtExceptionHandler(before); }
        }));

        Harness.test("a WebSocket frame is read, or refused, and a frame written is read back as it was", Fuzz.body(() -> {
            List<byte[]> seeds = new ArrayList<>();
            seeds.add(WebSocketFrame.encode(true, 1, "hello".getBytes(), true));
            seeds.add(WebSocketFrame.encode(true, 2, new byte[300], false));
            seeds.add(WebSocketFrame.encode(false, 0, new byte[70000], true));
            seeds.add(WebSocketFrame.encode(true, 8, new byte[]{3, (byte) 0xe8}, true));
            seeds.add(WebSocketFrame.encode(true, 9, new byte[0], false));
            Fuzz.target("websocket-frame", seeds, Fuzz.expecting(IOException.class), new Fuzz.Allowance(8L << 20, 64), input -> {
                ByteArrayInputStream in = new ByteArrayInputStream(input);
                while (WebSocketFrame.read(in) != null) { }
            });
            Random r = new Random(Fuzz.SEED);
            for (int i = 0; i < 300; i++) {
                byte[] p = new byte[r.nextInt(r.nextBoolean() ? 200 : 70000)];
                r.nextBytes(p);
                boolean mask = r.nextBoolean();
                WebSocketFrame f = WebSocketFrame.read(new ByteArrayInputStream(WebSocketFrame.encode(true, 1 + r.nextInt(2), p, mask)));
                Expect.isTrue(java.util.Arrays.equals(f.payload, p), "a payload of " + p.length + " read back as written");
            }
        }));
    }
}
