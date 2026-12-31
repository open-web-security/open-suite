package osertsuite.proxy.h2;

import osertsuite.race.h2.Hpack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A browser's end of an HTTP/2 connection, small enough to read in a test: it writes frames
 * as told and reads what the server sends back. Every wait is a blocking read on a socket
 * that has a timeout, so a server that says nothing fails the test instead of hanging it.
 */
public final class H2Peer {

    /** What came back on one stream. */
    public static final class Answer {
        public int status;
        public final List<String[]> fields = new ArrayList<>();
        public final ByteArrayOutputStream body = new ByteArrayOutputStream();
        /** The size of each DATA frame, in order. */
        public final List<Integer> dataFrames = new ArrayList<>();
        /** The error code of an RST_STREAM that ended the stream, or -1. */
        public int resetCode = -1;
        public boolean ended;

        public String header(String name) {
            for (String[] f : fields) if (f[0].equals(name)) return f[1];
            return null;
        }

        public String text() { return body.toString(StandardCharsets.ISO_8859_1); }
    }

    private static final byte[] PREFACE = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);

    private final InputStream in;
    private final OutputStream out;
    private final Hpack.Encoder encoder = new Hpack.Encoder(4096);
    private final Hpack.Decoder decoder = new Hpack.Decoder(4096);
    private final List<H2Frames.Frame> sideFrames = new ArrayList<>();

    public H2Peer(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    /** Send the preface and the browser's settings, read the server's, and acknowledge them. */
    public void handshake(int... settings) throws Exception {
        out.write(PREFACE);
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        for (int i = 0; i + 1 < settings.length; i += 2) {
            s.write(settings[i] >> 8);
            s.write(settings[i]);
            s.writeBytes(H2Frames.int32(settings[i + 1]));
        }
        send(H2Frames.SETTINGS, 0, 0, s.toByteArray());
        while (true) {
            H2Frames.Frame f = next();
            if (f.type() == H2Frames.SETTINGS && !f.has(H2Frames.ACK)) { send(H2Frames.SETTINGS, H2Frames.ACK, 0, new byte[0]); break; }
        }
    }

    public static List<String[]> request(String method, String path, String authority, String... more) {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{":method", method});
        out.add(new String[]{":scheme", "https"});
        out.add(new String[]{":authority", authority});
        out.add(new String[]{":path", path});
        for (int i = 0; i + 1 < more.length; i += 2) out.add(new String[]{more[i], more[i + 1]});
        return out;
    }

    /** HEADERS (and CONTINUATION when the block is split at {@code split} bytes), then the body as DATA frames of at most {@code chunk} bytes. */
    public void open(int stream, List<String[]> fields, byte[] body, int chunk, int split) throws Exception {
        byte[] block = encoder.encode(fields);
        boolean noBody = body == null || body.length == 0;
        int first = split > 0 ? Math.min(split, block.length) : block.length;
        send(H2Frames.HEADERS, (first == block.length ? H2Frames.END_HEADERS : 0) | (noBody ? H2Frames.END_STREAM : 0), stream,
                java.util.Arrays.copyOfRange(block, 0, first));
        for (int at = first; at < block.length; at += split) {
            int n = Math.min(split, block.length - at);
            send(H2Frames.CONTINUATION, at + n == block.length ? H2Frames.END_HEADERS : 0, stream, java.util.Arrays.copyOfRange(block, at, at + n));
        }
        for (int at = 0; !noBody && at < body.length; at += chunk) {
            int n = Math.min(chunk, body.length - at);
            send(H2Frames.DATA, at + n == body.length ? H2Frames.END_STREAM : 0, stream, java.util.Arrays.copyOfRange(body, at, at + n));
        }
    }

    public void open(int stream, List<String[]> fields, byte[] body) throws Exception { open(stream, fields, body, 16384, 0); }

    public void open(int stream, List<String[]> fields) throws Exception { open(stream, fields, null, 16384, 0); }

    public void send(int type, int flags, int stream, byte[] payload) throws IOException {
        out.write(H2Frames.encode(type, flags, stream, payload));
        out.flush();
    }

    /** Exactly these bytes, for a frame that is meant to be cut short. */
    public void sendRaw(byte[] bytes) throws IOException {
        out.write(bytes);
        out.flush();
    }

    public void windowUpdate(int stream, int increment) throws IOException {
        send(H2Frames.WINDOW_UPDATE, 0, stream, H2Frames.int32(increment));
    }

    public void reset(int stream, int code) throws IOException { send(H2Frames.RST_STREAM, 0, stream, H2Frames.int32(code)); }

    /** The next frame of any kind. */
    public H2Frames.Frame next() throws Exception {
        H2Frames.Frame f = H2Frames.read(in, H2Frames.LARGEST_MAX_FRAME);
        if (f == null) throw new java.io.EOFException("the server closed the connection");
        return f;
    }

    /** Frames read while waiting for an answer that were not part of it, in the order they came. */
    public List<H2Frames.Frame> sideFrames() { return sideFrames; }

    /** What has come so far on each stream, so answers that arrive out of order are not lost while another is awaited. */
    private final java.util.Map<Integer, Answer> answers = new java.util.HashMap<>();
    private final java.util.Map<Integer, ByteArrayOutputStream> blocks = new java.util.HashMap<>();
    private final java.util.Set<Integer> blockEnds = new java.util.HashSet<>();

    private Answer answer(int stream) { return answers.computeIfAbsent(stream, k -> new Answer()); }

    /** Take one frame off the wire into the stream it belongs to. */
    private void pump(java.util.function.BiConsumer<Integer, Integer> onData) throws Exception {
        H2Frames.Frame f = next();
        if (f.stream() == 0) { sideFrames.add(f); return; }
        Answer a = answer(f.stream());
        switch (f.type()) {
            case H2Frames.HEADERS, H2Frames.CONTINUATION -> {
                ByteArrayOutputStream block = blocks.computeIfAbsent(f.stream(), k -> new ByteArrayOutputStream());
                block.writeBytes(f.payload());
                if (f.type() == H2Frames.HEADERS && f.has(H2Frames.END_STREAM)) blockEnds.add(f.stream());
                if (f.has(H2Frames.END_HEADERS)) {
                    List<String[]> fields = decoder.decode(block.toByteArray());
                    block.reset();
                    for (String[] field : fields) {
                        if (field[0].equals(":status")) a.status = Integer.parseInt(field[1]);
                        else a.fields.add(field);
                    }
                    if (blockEnds.remove(f.stream())) a.ended = true;
                }
            }
            case H2Frames.DATA -> {
                a.body.writeBytes(f.payload());
                a.dataFrames.add(f.payload().length);
                if (onData != null) onData.accept(f.stream(), f.payload().length);
                if (f.has(H2Frames.END_STREAM)) a.ended = true;
            }
            case H2Frames.RST_STREAM -> a.resetCode = H2Frames.readInt32(f.payload(), 0);
            default -> sideFrames.add(f);
        }
    }

    /**
     * Read until the stream ends (END_STREAM, or a reset), collecting what came on it; what comes on other streams
     * meanwhile is kept for when they are awaited. {@code onData} is told the stream and the size of each DATA frame as
     * it arrives, so a test can hand out window a little at a time.
     */
    public Answer await(int stream, java.util.function.BiConsumer<Integer, Integer> onData) throws Exception {
        Answer a = answer(stream);
        while (!a.ended && a.resetCode < 0) pump(onData);
        return a;
    }

    public Answer await(int stream) throws Exception { return await(stream, null); }

    /** Read until a GOAWAY, and return its error code. */
    public int awaitGoAway() throws Exception {
        while (true) {
            H2Frames.Frame f = next();
            if (f.type() == H2Frames.GOAWAY) return H2Frames.readInt32(f.payload(), 4);
        }
    }

    /** Read until the server closes the connection; true if it did. */
    public boolean awaitClose() throws IOException {
        try {
            while (true) if (H2Frames.read(in, H2Frames.LARGEST_MAX_FRAME) == null) return true;
        } catch (H2Exception e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }
}
