package osertsuite.race.h2;

import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** The raw HTTP/2 race writer, against a scripted wire: frame shape, one release write, refusals, answers. */
public final class H2RaceTest {

    private static final HttpService SVC = new HttpService("example.test", 443, true);
    private static final int END_STREAM = 1;
    private static final int END_HEADERS = 4;
    private static final int PADDED = 8;

    /** Records every write separately, so the release can be shown to be one of them. */
    private static final class Recorder extends OutputStream {
        final List<byte[]> writes = new ArrayList<>();
        @Override public void write(int b) { write(new byte[]{(byte) b}, 0, 1); }
        @Override public void write(byte[] b, int off, int len) {
            writes.add(Arrays.copyOfRange(b, off, off + len));
        }
    }

    private static final class FakeWire implements H2Race.Wire {
        final ByteArrayInputStream in;
        final Recorder out = new Recorder();
        FakeWire(byte[] input) { in = new ByteArrayInputStream(input); }
        @Override public InputStream in() { return in; }
        @Override public OutputStream out() { return out; }
        @Override public void setSoTimeout(int millis) { }
        @Override public String remoteIp() { return "192.0.2.1"; }
        @Override public void close() { }
    }

    private static final class F {
        final int type, flags, stream;
        final byte[] payload;
        F(int type, int flags, int stream, byte[] payload) { this.type = type; this.flags = flags; this.stream = stream; this.payload = payload; }
    }

    private static List<HttpMessage> requests(int n, String body) {
        List<HttpMessage> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String head = (body.isEmpty() ? "GET" : "POST") + " /r" + (i + 1) + " HTTP/1.1\r\n"
                    + "Host: example.test\r\n"
                    + "X-Test: " + i + "\r\n"
                    + (body.isEmpty() ? "" : "Content-Length: " + body.length() + "\r\n")
                    + "\r\n";
            out.add(new HttpMessage((head + body).getBytes(StandardCharsets.ISO_8859_1)));
        }
        return out;
    }

    private static byte[] frame(int type, int flags, int stream, byte[] payload) {
        byte[] out = new byte[9 + payload.length];
        out[0] = (byte) ((payload.length >> 16) & 0xff);
        out[1] = (byte) ((payload.length >> 8) & 0xff);
        out[2] = (byte) (payload.length & 0xff);
        out[3] = (byte) type;
        out[4] = (byte) flags;
        out[5] = (byte) ((stream >> 24) & 0x7f);
        out[6] = (byte) ((stream >> 16) & 0xff);
        out[7] = (byte) ((stream >> 8) & 0xff);
        out[8] = (byte) (stream & 0xff);
        System.arraycopy(payload, 0, out, 9, payload.length);
        return out;
    }

    private static byte[] settings(int id, int value) {
        return new byte[]{0, (byte) id, 0, 0, (byte) (value >> 8), (byte) value};
    }

    private static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static byte[] statusBlock() {
        try {
            Hpack.Encoder enc = new Hpack.Encoder(4096);
            return enc.encode(java.util.Collections.singletonList(new String[]{":status", "200"}));
        } catch (Hpack.HpackException e) {
            throw new RuntimeException(e);
        }
    }

    private static byte[] block(String[]... fields) {
        try {
            return new Hpack.Encoder(4096).encode(Arrays.asList(fields));
        } catch (Hpack.HpackException e) {
            throw new RuntimeException(e);
        }
    }

    private static byte[] goaway(int last) {
        return new byte[]{(byte) ((last >> 24) & 0x7f), (byte) (last >> 16), (byte) (last >> 8), (byte) last, 0, 0, 0, 0};
    }

    private static List<Integer> windowIncrements(FakeWire wire) {
        List<Integer> out = new ArrayList<>();
        for (byte[] write : wire.out.writes) {
            for (F f : frames(write)) {
                if (f.type != 8 || f.payload.length < 4) continue;
                out.add(((f.payload[0] & 0x7f) << 24) | ((f.payload[1] & 0xff) << 16)
                        | ((f.payload[2] & 0xff) << 8) | (f.payload[3] & 0xff));
            }
        }
        return out;
    }

    private static byte[] answer(int stream, String body) {
        try {
            Hpack.Encoder enc = new Hpack.Encoder(4096);
            byte[] block = enc.encode(List.of(
                    new String[]{":status", "200"},
                    new String[]{"content-type", "text/plain"},
                    new String[]{"content-length", String.valueOf(body.length())}));
            return cat(frame(1, 4, stream, block), frame(0, 1, stream, body.getBytes(StandardCharsets.ISO_8859_1)));
        } catch (Hpack.HpackException e) {
            throw new RuntimeException(e);
        }
    }

    private static H2Race.Batch send(FakeWire wire, List<HttpMessage> requests, int settle, long answerMillis) {
        try { return H2Race.sendAll(wire, SVC, requests, false, settle, answerMillis); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    /** The refusal reason, or null when it was not refused. */
    private static String refusal(FakeWire wire, List<HttpMessage> requests, long answerMillis) {
        try { H2Race.sendAll(wire, SVC, requests, false, 0, answerMillis); return null; }
        catch (H2Race.Refused e) { return e.reason; }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static byte[] server(int n, String prefix, String settingsPayload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] settings = frame(4, 0, 0, settingsPayload.getBytes(StandardCharsets.ISO_8859_1));
        out.write(settings, 0, settings.length);
        for (int i = 0; i < n; i++) {
            byte[] answer = answer(i * 2 + 1, prefix + (i + 1));
            out.write(answer, 0, answer.length);
        }
        return out.toByteArray();
    }

    private static List<F> frames(byte[] bytes) {
        int at = bytes.length >= 24 && bytes[0] == 'P' && bytes[1] == 'R' && bytes[2] == 'I' ? 24 : 0;
        List<F> out = new ArrayList<>();
        while (at + 9 <= bytes.length) {
            int len = ((bytes[at] & 0xff) << 16) | ((bytes[at + 1] & 0xff) << 8) | (bytes[at + 2] & 0xff);
            if (at + 9 + len > bytes.length) break;
            out.add(new F(bytes[at + 3] & 0xff, bytes[at + 4] & 0xff, (bytes[at + 5] & 0x7f) << 24
                    | (bytes[at + 6] & 0xff) << 16 | (bytes[at + 7] & 0xff) << 8 | (bytes[at + 8] & 0xff),
                    Arrays.copyOfRange(bytes, at + 9, at + 9 + len)));
            at += 9 + len;
        }
        return out;
    }

    private static byte[] release(FakeWire wire) {
        for (byte[] write : wire.out.writes) {
            List<F> fs = frames(write);
            if (!fs.isEmpty() && fs.get(0).type == 6) return write;
        }
        return null;
    }

    private static byte[] before(FakeWire wire) {
        for (byte[] write : wire.out.writes) {
            List<F> fs = frames(write);
            if (!fs.isEmpty() && fs.get(0).type == 1) return write;
        }
        return null;
    }

    public void run() {
        Harness.suite("race h2 wire");

        Harness.test("a frame longer than the default maximum is refused before its payload is allocated", () -> {
            byte[] head = {0x00, 0x40, 0x01, 0, 0, 0, 0, 0, 1};   // length 16385, DATA, stream 1
            boolean refused = false;
            try { H2Race.readFrame(new java.io.ByteArrayInputStream(head)); }
            catch (java.io.IOException e) { refused = e.getMessage().contains("16385"); }
            Expect.isTrue(refused, "refused with the length named");
            byte[] ok = new byte[9 + 16384];
            ok[1] = 0x40; ok[3] = 0; ok[8] = 1;
            try { Expect.isTrue(H2Race.readFrame(new java.io.ByteArrayInputStream(ok)) != null, "a frame at the maximum is read"); }
            catch (java.io.IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a server that drips frames but never sends SETTINGS meets the handshake deadline", () -> {
            byte[] windowUpdate = frame(8, 0, 0, new byte[]{0, 0, 0, 1});
            InputStream endless = new InputStream() {
                private int at;
                @Override public int read() {
                    int b = windowUpdate[at] & 0xFF;
                    at = (at + 1) % windowUpdate.length;
                    return b;
                }
            };
            H2Race.Wire wire = new H2Race.Wire() {
                @Override public InputStream in() { return endless; }
                @Override public OutputStream out() { return new ByteArrayOutputStream(); }
                @Override public void setSoTimeout(int millis) { }
                @Override public String remoteIp() { return "192.0.2.1"; }
                @Override public void close() { }
            };
            String[] outcome = new String[1];
            Thread t = new Thread(() -> {
                try {
                    H2Race.sendAll(wire, SVC, requests(1, ""), false, 0, 1000);
                    outcome[0] = "sent";
                } catch (H2Race.NothingSent e) {
                    outcome[0] = "nothing";
                } catch (Exception e) {
                    outcome[0] = "other: " + e;
                }
            });
            t.setDaemon(true);
            t.start();
            try { t.join(5000); } catch (InterruptedException e) { throw new RuntimeException(e); }
            Expect.isFalse(t.isAlive(), "the handshake gave up instead of reading dripped frames forever");
            Expect.equal(outcome[0], "nothing", "nothing was sent, so the caller may fall back");
        });

        Harness.test("a GET group: headers before the release, every empty final DATA in one write", () -> {
            FakeWire wire = new FakeWire(server(3, "ok:", ""));
            H2Race.Batch batch = send(wire, requests(3, ""), 0, 1000);
            Expect.equal(batch.spreadNanos, 0L, "the release is one write");
            byte[] before = before(wire);
            byte[] release = release(wire);
            Expect.notNull(before, "the headers went before the release");
            Expect.notNull(release, "the release was written");
            int releases = 0;
            for (byte[] write : wire.out.writes) {
                List<F> fs = frames(write);
                if (!fs.isEmpty() && fs.get(0).type == 6) releases++;
            }
            Expect.equal(releases, 1, "exactly one release write");

            Set<Integer> headersBefore = new HashSet<>();
            for (F f : frames(before)) {
                if (f.type == 1) headersBefore.add(f.stream);
                Expect.isFalse(f.type == 0 && (f.flags & 1) != 0, "no final DATA was written before the release");
            }
            Expect.equal(headersBefore, Set.of(1, 3, 5), "all three streams opened before the release");

            Set<Integer> endedInRelease = new HashSet<>();
            boolean ping = false;
            for (F f : frames(release)) {
                if (f.type == 6 && f.stream == 0) ping = true;
                if (f.type == 0 && (f.flags & 1) != 0) endedInRelease.add(f.stream);
                Expect.isFalse(f.type == 1, "no HEADERS was held back");
            }
            Expect.isTrue(ping, "the release carries the PING");
            Expect.equal(endedInRelease, Set.of(1, 3, 5), "all three final DATA frames left together");

            for (int i = 0; i < 3; i++) {
                Expect.isTrue(batch.sent[i].result != null && batch.sent[i].result.ok(), "answer " + (i + 1));
                Expect.equal(batch.sent[i].result.response.bodyText(), "ok:" + (i + 1), "body " + (i + 1));
                Expect.equal(batch.sent[i].result.response.startLine(), "HTTP/2 200", "status " + (i + 1));
            }
        });

        Harness.test("a POST body: all but the last byte before, the last byte and END_STREAM in the release", () -> {
            FakeWire wire = new FakeWire(server(3, "ok:", ""));
            H2Race.Batch batch = send(wire, requests(3, "hello"), 0, 1000);
            byte[] before = before(wire);
            Expect.notNull(before, "headers went before");

            List<F> early = frames(before);
            List<Integer> lengths = new ArrayList<>();
            for (F f : early) {
                if (f.type == 0 && f.stream == 1) lengths.add(f.payload.length);
                Expect.isFalse(f.type == 0 && (f.flags & 1) != 0, "no body ended before the release");
            }
            Expect.equal(lengths, List.of(4), "all but the last byte of the body was sent early");

            List<F> last = frames(release(wire));
            int lastLength = -1;
            for (F f : last) if (f.type == 0 && f.stream == 1 && (f.flags & 1) != 0) lastLength = f.payload.length;
            Expect.equal(lastLength, 1, "the release carries the last byte");

            List<String[]> headers = null;
            for (F f : early) {
                if (f.type == 1 && f.stream == 1) {
                    try { headers = new Hpack.Decoder(4096).decode(f.payload); }
                    catch (Hpack.HpackException e) { throw new RuntimeException(e); }
                }
            }
            Expect.notNull(headers, "the request headers decode");
            String method = null, path = null, authority = null, length = null, host = null, connection = null;
            for (String[] h : headers) {
                if (h[0].equals(":method")) method = h[1];
                if (h[0].equals(":path")) path = h[1];
                if (h[0].equals(":authority")) authority = h[1];
                if (h[0].equals("content-length")) length = h[1];
                if (h[0].equals("host")) host = h[1];
                if (h[0].equals("connection")) connection = h[1];
            }
            Expect.equal(method, "POST", ":method");
            Expect.equal(path, "/r1", ":path");
            Expect.equal(authority, "example.test", ":authority");
            Expect.equal(length, "5", "content-length");
            Expect.isNull(host, "host is not sent twice");
            Expect.isNull(connection, "connection is not sent");
            Expect.isTrue(batch.sent[0].result != null && batch.sent[0].result.ok(), "the POST answered");
        });

        Harness.test("the preparer runs only after the server has room for the group", () -> {
            AtomicBoolean called = new AtomicBoolean();
            H2Race.Preparer preparer = rs -> { called.set(true); return rs; };
            FakeWire wire = new FakeWire(server(3, "ok:", "\u0000\u0003\u0000\u0000\u0000\u0002"));
            boolean refused = false;
            try { H2Race.sendAll(wire, SVC, requests(3, ""), preparer, false, 0, 1000); }
            catch (H2Race.Refused e) { refused = true; }
            catch (IOException e) { throw new RuntimeException(e); }
            Expect.isTrue(refused, "refused");
            Expect.isFalse(called.get(), "the preparer did not run");
        });

        Harness.test("a server that allows two streams refuses three before any HEADERS", () -> {
            FakeWire wire = new FakeWire(server(3, "ok:", "\u0000\u0003\u0000\u0000\u0000\u0002"));
            String why = refusal(wire, requests(3, ""), 1000);
            Expect.isTrue(why != null && why.contains("2"), "refused with the limit: " + why);
            for (byte[] write : wire.out.writes) {
                for (F f : frames(write)) Expect.isFalse(f.type == 1, "no HEADERS was written");
            }
        });

        Harness.test("a body larger than the stream window is refused before any HEADERS", () -> {
            // INITIAL_WINDOW_SIZE = 1000
            FakeWire wire = new FakeWire(server(1, "ok:", "\u0000\u0004\u0000\u0000\u0003\u00e8"));
            String why = refusal(wire, requests(1, "x".repeat(2000)), 1000);
            Expect.isTrue(why != null && why.contains("window"), "refused with the window: " + why);
            for (byte[] write : wire.out.writes) {
                for (F f : frames(write)) Expect.isFalse(f.type == 1, "no HEADERS was written");
            }
        });

        Harness.test("one stream reset by the server is that request's error, the others answer", () -> {
            byte[] rst = frame(3, 0, 3, new byte[]{0, 0, 0, 8});
            byte[] input = cat(server(1, "ok:", ""), rst, answer(5, "ok:3"));
            FakeWire wire = new FakeWire(input);
            H2Race.Batch batch = send(wire, requests(3, ""), 0, 1000);
            Expect.isTrue(batch.sent[0].result != null && batch.sent[0].result.ok(), "stream 1 answered");
            Expect.isTrue(batch.sent[1].result == null && batch.sent[1].error.contains("reset"), "stream 3 reports the reset");
            Expect.isTrue(batch.sent[2].result != null && batch.sent[2].result.ok(), "stream 5 answered");
        });

        Harness.test("a header block over the frame size is HEADERS and CONTINUATION, not withheld", () -> {
            List<HttpMessage> rs = requests(1, "");
            String big = "GET /r1 HTTP/1.1\r\nHost: example.test\r\nX-Big: " + "a".repeat(20000) + "\r\n\r\n";
            rs.set(0, new HttpMessage(big.getBytes(StandardCharsets.ISO_8859_1)));
            FakeWire wire = new FakeWire(server(1, "ok:", ""));
            send(wire, rs, 0, 1000);
            List<F> early = frames(before(wire));
            int headers = 0, continuations = 0;
            for (F f : early) {
                if (f.stream != 1) continue;
                if (f.type == 1) headers++;
                if (f.type == 9) continuations++;
            }
            Expect.equal(headers, 1, "one HEADERS");
            Expect.isTrue(continuations >= 1, "at least one CONTINUATION");
            for (F f : frames(release(wire))) Expect.isFalse(f.type == 1 || f.type == 9, "the header block was not withheld");
        });

        Harness.test("a body over the frame size is split, and only the last byte is withheld", () -> {
            FakeWire wire = new FakeWire(server(1, "ok:", ""));
            send(wire, requests(1, "x".repeat(20000)), 0, 1000);
            List<Integer> early = new ArrayList<>();
            for (F f : frames(before(wire))) if (f.type == 0 && f.stream == 1) early.add(f.payload.length);
            Expect.equal(early, List.of(16384, 3615), "the early DATA frames");
            int last = -1;
            for (F f : frames(release(wire))) if (f.type == 0 && f.stream == 1) last = f.payload.length;
            Expect.equal(last, 1, "the withheld byte");
        });

        Harness.test("a header block over the cap is stopped and the stream is reset", () -> {
            // A header block past the cap, in frames of the allowed size: HEADERS, then CONTINUATION until the block ends.
            java.io.ByteArrayOutputStream blocks = new java.io.ByteArrayOutputStream();
            int total = (1 << 20) + 1;
            byte[] piece = new byte[16384];
            try {
                blocks.write(frame(1, 0, 1, piece));
                for (int sent = piece.length; sent < total; sent += piece.length) blocks.write(frame(9, sent + piece.length >= total ? 4 : 0, 1, piece));
            } catch (IOException e) { throw new RuntimeException(e); }
            FakeWire wire = new FakeWire(cat(frame(4, 0, 0, new byte[0]), blocks.toByteArray()));
            H2Race.Batch batch = send(wire, requests(1, ""), 0, 200);
            Expect.isNull(batch.sent[0].result, "no response");
            Expect.isTrue(batch.sent[0].error.contains("larger"), "the error: " + batch.sent[0].error);
        });

        Harness.test("a response body over the cap is cut with the usual note", () -> {
            long old = HttpClient.bodyLimitBytes;
            HttpClient.bodyLimitBytes = 1024;
            try {
                byte[] input = cat(frame(4, 0, 0, new byte[0]), frame(1, 4, 1, statusBlock()),
                        frame(0, 1, 1, new byte[2048]));
                FakeWire wire = new FakeWire(input);
                H2Race.Batch batch = send(wire, requests(1, ""), 0, 200);
                Expect.isTrue(batch.sent[0].result != null && batch.sent[0].result.ok(), "a response");
                Expect.isTrue(batch.sent[0].result.note.contains("larger"), "the note: " + batch.sent[0].result.note);
                Expect.equal(batch.sent[0].result.response.body().length, 1024, "cut at the cap");
            } finally {
                HttpClient.bodyLimitBytes = old;
            }
        });

        Harness.test("a GOAWAY keeps the streams it says it processed", () -> {
            byte[] input = cat(server(1, "ok:", ""), frame(7, 0, 0, goaway(3)), answer(3, "ok:2"));
            FakeWire wire = new FakeWire(input);
            H2Race.Batch batch = send(wire, requests(3, ""), 0, 500);
            Expect.isTrue(batch.sent[0].result != null && batch.sent[0].result.ok(), "stream 1 answered");
            Expect.isTrue(batch.sent[1].result != null && batch.sent[1].result.ok(), "stream 3 answered after the GOAWAY");
            Expect.isTrue(batch.sent[2].result == null && batch.sent[2].error.contains("GOAWAY"), "stream 5 is the one it did not process");
        });

        Harness.test("a split header block with END_STREAM completes after its CONTINUATION", () -> {
            byte[] whole = block(new String[]{":status", "200"}, new String[]{"x-big", "a".repeat(20000)});
            int cut = whole.length / 2;
            byte[] first = Arrays.copyOfRange(whole, 0, cut);
            byte[] rest = Arrays.copyOfRange(whole, cut, whole.length);
            byte[] input = cat(frame(4, 0, 0, new byte[0]), frame(1, END_STREAM, 1, first),
                    frame(9, END_HEADERS, 1, rest));
            FakeWire wire = new FakeWire(input);
            H2Race.Batch batch = send(wire, requests(1, ""), 0, 500);
            Expect.isTrue(batch.sent[0].result != null && batch.sent[0].result.ok(), "the answer: " + batch.sent[0].error);
            Expect.equal(batch.sent[0].result.response.startLine(), "HTTP/2 200", "the final status");
        });

        Harness.test("padded DATA returns the whole payload length to the windows", () -> {
            int pad = 5, data = 20;
            byte[] payload = new byte[1 + data + pad];
            payload[0] = (byte) pad;
            Arrays.fill(payload, 1, 1 + data, (byte) 'x');
            byte[] input = cat(frame(4, 0, 0, new byte[0]), frame(1, END_HEADERS, 1, statusBlock()),
                    frame(0, PADDED | END_STREAM, 1, payload));
            FakeWire wire = new FakeWire(input);
            H2Race.Batch batch = send(wire, requests(1, ""), 0, 500);
            Expect.equal(batch.sent[0].result.response.body().length, data, "the data bytes");
            List<Integer> increments = windowIncrements(wire);
            Expect.equal(increments, List.of(26, 26), "both windows got the padding too");
        });

        Harness.test("an interim 103 is replaced by the final 200", () -> {
            byte[] input = cat(frame(4, 0, 0, new byte[0]),
                    frame(1, END_HEADERS, 1, block(new String[]{":status", "103"}, new String[]{"link", "</x>"})),
                    frame(1, END_HEADERS, 1, block(new String[]{":status", "200"}, new String[]{"content-type", "text/plain"})),
                    frame(0, END_STREAM, 1, "ok".getBytes(StandardCharsets.ISO_8859_1)));
            FakeWire wire = new FakeWire(input);
            H2Race.Batch batch = send(wire, requests(1, ""), 0, 500);
            Expect.isTrue(batch.sent[0].result != null && batch.sent[0].result.ok(), "the answer");
            Expect.equal(batch.sent[0].result.response.startLine(), "HTTP/2 200", "the final status");
        });

        Harness.test("a frame cut in half ends the unfinished streams, not the batch", () -> {
            byte[] input = cat(server(1, "ok:", ""), new byte[]{0, 0, 10, 0, 0, 0, 0, 0, 3});
            FakeWire wire = new FakeWire(input);
            H2Race.Batch batch = send(wire, requests(2, ""), 0, 500);
            Expect.isTrue(batch.sent[0].result != null && batch.sent[0].result.ok(), "stream 1 answered");
            Expect.isTrue(batch.sent[1].result == null && batch.sent[1].error != null, "stream 3 failed");
        });

        Harness.test("the server's MAX_FRAME_SIZE splits the early body", () -> {
            // MAX_FRAME_SIZE = 32768
            byte[] input = cat(frame(4, 0, 0, new byte[]{0, 5, 0, 0, (byte) 0x80, 0}), answer(1, "ok:1"));
            FakeWire wire = new FakeWire(input);
            send(wire, requests(1, "x".repeat(40000)), 0, 500);
            List<Integer> early = new ArrayList<>();
            for (F f : frames(before(wire))) if (f.type == 0 && f.stream == 1) early.add(f.payload.length);
            Expect.equal(early, List.of(32768, 7231), "the early frames at the server's size");
        });

        Harness.test("a connection that ends after SETTINGS gives every request an error, not a hang", () -> {
            FakeWire wire = new FakeWire(frame(4, 0, 0, new byte[0]));
            H2Race.Batch batch = send(wire, requests(2, ""), 0, 200);
            for (int i = 0; i < 2; i++) {
                Expect.isNull(batch.sent[i].result, "no answer " + i);
                Expect.notNull(batch.sent[i].error, "an error " + i);
            }
        });
    }
}
