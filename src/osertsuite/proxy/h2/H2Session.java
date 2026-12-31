package osertsuite.proxy.h2;

import osertsuite.core.Debug;
import osertsuite.race.h2.Hpack;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The server side of one HTTP/2 connection from a browser (RFC 9113): the connection preface, the
 * settings, flow control in both directions, and one request after another taken off its streams.
 *
 * <p>Each request is handed to an {@link Exchange} in HTTP/1.1 form, so everything the proxy does to
 * a request (rules, interception, history, the scanner's copy) is the one code path HTTP/1.1 uses.
 * The answer comes back the same way and is sent on the stream it belongs to. The exchanges run on
 * their own threads, so a request held for interception does not hold the connection's others.
 *
 * <p>What it leaves out, on purpose: server push (never sent), priorities (read and ignored), and
 * the extended CONNECT of RFC 8441 (not advertised, so a browser opens WebSockets over HTTP/1.1).
 * A request or a response is held whole before it is passed on, as the HTTP/1.1 path holds them.
 */
public final class H2Session {

    /** What answers a request. */
    @FunctionalInterface
    public interface Exchange {
        /**
         * Handle one request. The answer is passed to {@code respond} as soon as it is ready, which may be before this
         * returns, so that what the proxy still does after answering (telling its listeners) does not hold the browser.
         * Returning without answering drops the request.
         *
         * @param head    the request line and header lines, ending in the blank line
         * @param body    the request body, empty when it has none
         * @param respond takes the response as HTTP/1.1 bytes, once
         */
        void answer(byte[] head, byte[] body, Responder respond) throws Exception;
    }

    /** Where an {@link Exchange} puts its answer. */
    @FunctionalInterface
    public interface Responder {
        void send(byte[] http1Response) throws IOException;
    }

    /**
     * The request bytes held on behalf of HTTP/2 streams, counted across every connection, so that many connections
     * with many parallel uploads cannot between them use up the memory. Whoever holds bytes gives them back.
     */
    public static final class Budget {
        private final LongSupplier limit;
        private final AtomicLong held = new AtomicLong();

        /** @param limit the most that may be held at once; asked each time, as the setting behind it can change */
        public Budget(LongSupplier limit) { this.limit = limit; }

        /** Take {@code bytes} of the budget; false, taking nothing, when that would pass the limit. */
        boolean tryTake(long bytes) {
            while (true) {
                long now = held.get();
                if (now + bytes > limit.getAsLong()) return false;
                if (held.compareAndSet(now, now + bytes)) return true;
            }
        }

        void give(long bytes) { held.addAndGet(-bytes); }

        long held() { return held.get(); }
    }

    private static final byte[] PREFACE = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);

    /** Streams open at once; a browser opens a few dozen at most. */
    static final int MAX_CONCURRENT_STREAMS = 100;
    /** The largest header block, decoded, that is accepted. */
    static final int MAX_HEADER_BYTES = 256 * 1024;
    static final int HEADER_TABLE_BYTES = 4096;
    /** What the browser may send on a stream before waiting for us; large, so an upload is not held up a round trip at a time. */
    static final int STREAM_WINDOW = 1 << 20;
    static final int CONNECTION_WINDOW_BONUS = 16 * STREAM_WINDOW;
    /** How long a response waits for the browser to make room for it before the stream is given up. */
    static final long WINDOW_WAIT_MILLIS = 120_000;
    /** How long one write to the browser may take before the connection is given up: a browser that stopped reading holds every stream. */
    static final long WRITE_TIMEOUT_MILLIS = 120_000;

    /** Checks, for every session, whether a write has been stuck too long. */
    private static final ScheduledExecutorService WATCHDOG = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "proxy-h2-write-watchdog");
        t.setDaemon(true);
        return t;
    });
    /** A header field costs this much on top of its name and value in a header list's size (RFC 9113 section 6.5.2). */
    private static final int FIELD_OVERHEAD = 32;

    private final InputStream in;
    private final OutputStream out;
    private final Closeable connection;
    private final Exchange exchange;
    private final long bodyLimit;
    private final Budget budget;
    private final Consumer<String> report;
    private final long writeTimeoutMillis;

    private final Object writeLock = new Object();
    /** Guards the send windows and the browser's frame size; waited on by responses short of window. */
    private final Object flow = new Object();
    private long connectionWindow = H2Frames.DEFAULT_WINDOW;
    private int peerInitialWindow = H2Frames.DEFAULT_WINDOW;
    private int peerMaxFrame = H2Frames.DEFAULT_MAX_FRAME;
    private volatile boolean closed;

    private final Map<Integer, Stream> streams = new ConcurrentHashMap<>();
    /** Streams whose request is with the exchange. */
    private final AtomicInteger handling = new AtomicInteger();
    /** When the write in progress began, in nanoseconds, or 0 when none is; guarded by the write lock. */
    private volatile long writeStartedNanos;
    /** The browser said it will open no more streams; the connection ends when the ones open are answered. */
    private volatile boolean draining;

    private final Hpack.Decoder decoder = new Hpack.Decoder(HEADER_TABLE_BYTES);
    private final Hpack.Encoder encoder = new Hpack.Encoder(HEADER_TABLE_BYTES);

    // The header block being assembled; touched by the reading thread only.
    private volatile int highestStream;
    private int blockStream;
    private boolean blockEnds;
    private boolean blockForClosedStream;
    private ByteArrayOutputStream block;

    /**
     * @param connection what to close to end the connection from this side: it wakes the read that is waiting for the browser
     * @param bodyLimit  the most a request body may come to; one past it is answered 413
     * @param budget     the request bytes held, shared by every connection; a body that would pass it is answered 503
     * @param report     told of what the user should hear of, such as a request refused for its size
     */
    public H2Session(InputStream in, OutputStream out, Closeable connection, Exchange exchange, long bodyLimit, Budget budget, Consumer<String> report) {
        this(in, out, connection, exchange, bodyLimit, budget, report, WRITE_TIMEOUT_MILLIS);
    }

    H2Session(InputStream in, OutputStream out, Closeable connection, Exchange exchange, long bodyLimit, Budget budget, Consumer<String> report,
              long writeTimeoutMillis) {
        this.in = in;
        this.out = out;
        this.connection = connection;
        this.exchange = exchange;
        this.bodyLimit = bodyLimit;
        this.budget = budget;
        this.report = report;
        this.writeTimeoutMillis = writeTimeoutMillis;
    }

    /** One request on its way: read off the wire, then with the exchange, then answered. */
    private static final class Stream {
        final int id;
        final List<String[]> fields;
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        /** Every byte of body received, counted against the limit. */
        long bodyBytes;
        /** The bytes of it held, counted against the session's total. */
        long held;
        boolean ended;
        boolean dispatched;
        volatile boolean reset;
        /** What the browser lets us send on this stream; guarded by the session's flow lock. */
        long sendWindow;

        Stream(int id, List<String[]> fields, int sendWindow) {
            this.id = id;
            this.fields = fields;
            this.sendWindow = sendWindow;
        }

        String method() {
            for (String[] f : fields) if (f[0].equals(":method")) return f[1];
            return "";
        }
    }

    // ---- the connection ----

    /** Serve the connection until the browser or a failure ends it. Returns when it is over; the caller closes the socket. */
    public void run() {
        long period = Math.max(1, writeTimeoutMillis / 4);
        ScheduledFuture<?> watch = WATCHDOG.scheduleWithFixedDelay(this::checkWrite, period, period, TimeUnit.MILLISECONDS);
        try {
            readPreface();
            write(H2Frames.encode(H2Frames.SETTINGS, 0, 0, settings()));
            write(H2Frames.encode(H2Frames.WINDOW_UPDATE, 0, 0, H2Frames.int32(CONNECTION_WINDOW_BONUS)));
            readFrames();
            goAway(H2Frames.NO_ERROR, "");
        } catch (H2Exception e) {
            Debug.log("proxy h2 connection refused: " + e.getMessage());
            goAway(e.code, e.getMessage());
        } catch (IOException e) {
            Debug.log("proxy h2 connection ended: " + e);
        } finally {
            watch.cancel(false);
            close();
        }
    }

    /** Ends the connection when a write has been stuck past the time allowed: the browser has stopped reading. */
    private void checkWrite() {
        long started = writeStartedNanos;
        if (started != 0 && System.nanoTime() - started > writeTimeoutMillis * 1_000_000) {
            Debug.log("proxy h2 connection given up: a write to the browser took more than " + writeTimeoutMillis / 1000 + " s");
            abort();
        }
    }

    private void readPreface() throws IOException, H2Exception {
        byte[] got = new byte[PREFACE.length];
        int at = 0;
        while (at < got.length) {
            int n = in.read(got, at, got.length - at);
            if (n < 0) throw new IOException("the browser left before its preface");
            at += n;
        }
        if (!Arrays.equals(got, PREFACE)) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "no HTTP/2 connection preface");
    }

    private static byte[] settings() {
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        setting(s, H2Frames.SETTINGS_MAX_CONCURRENT_STREAMS, MAX_CONCURRENT_STREAMS);
        setting(s, H2Frames.SETTINGS_INITIAL_WINDOW_SIZE, STREAM_WINDOW);
        setting(s, H2Frames.SETTINGS_MAX_HEADER_LIST_SIZE, MAX_HEADER_BYTES);
        return s.toByteArray();
    }

    private static void setting(ByteArrayOutputStream s, int id, int value) {
        s.write(id >> 8);
        s.write(id);
        s.writeBytes(H2Frames.int32(value));
    }

    private void readFrames() throws IOException, H2Exception {
        while (!closed) {
            H2Frames.Frame f;
            try {
                f = H2Frames.read(in, H2Frames.DEFAULT_MAX_FRAME);
            } catch (SocketTimeoutException idle) {
                // A browser that is waiting on an answer sends nothing; one with nothing in hand has gone quiet.
                if (handling.get() > 0) continue;
                return;
            }
            if (f == null) return;
            if (blockStream != 0 && (f.type() != H2Frames.CONTINUATION || f.stream() != blockStream)) {
                throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "a frame in the middle of a header block");
            }
            try {
                switch (f.type()) {
                    case H2Frames.DATA -> onData(f);
                    case H2Frames.HEADERS -> onHeaders(f);
                    case H2Frames.PRIORITY -> onPriority(f);
                    case H2Frames.RST_STREAM -> onReset(f);
                    case H2Frames.SETTINGS -> onSettings(f);
                    case H2Frames.PUSH_PROMISE -> throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "a browser may not push");
                    case H2Frames.PING -> onPing(f);
                    case H2Frames.GOAWAY -> {
                        // No more streams from the browser, but those open are still answered.
                        draining = true;
                        if (handling.get() == 0) return;
                    }
                    case H2Frames.WINDOW_UPDATE -> onWindowUpdate(f);
                    case H2Frames.CONTINUATION -> onContinuation(f);
                    default -> { /* a frame type this does not know is ignored (RFC 9113 section 4.1) */ }
                }
            } catch (H2Exception e) {
                if (e.endsConnection()) throw e;
                Debug.log("proxy h2 stream " + e.stream + ": " + e.getMessage());
                resetStream(e.stream, e.code);
                dropUndispatched(e.stream);
            }
        }
    }

    // ---- frames from the browser ----

    private void onSettings(H2Frames.Frame f) throws IOException, H2Exception {
        if (f.stream() != 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "SETTINGS on a stream");
        byte[] p = f.payload();
        if (f.has(H2Frames.ACK)) {
            if (p.length != 0) throw H2Exception.connection(H2Frames.FRAME_SIZE_ERROR, "SETTINGS acknowledgement with a payload");
            return;
        }
        if (p.length % 6 != 0) throw H2Exception.connection(H2Frames.FRAME_SIZE_ERROR, "SETTINGS of " + p.length + " bytes");
        for (int at = 0; at < p.length; at += 6) {
            int id = ((p[at] & 0xff) << 8) | (p[at + 1] & 0xff);
            int value = H2Frames.readInt32(p, at + 2);
            switch (id) {
                case H2Frames.SETTINGS_ENABLE_PUSH -> {
                    if (value != 0 && value != 1) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "ENABLE_PUSH of " + value);
                }
                case H2Frames.SETTINGS_INITIAL_WINDOW_SIZE -> {
                    if (value < 0) throw H2Exception.connection(H2Frames.FLOW_CONTROL_ERROR, "an initial window above 2^31-1");
                    changeInitialWindow(value);
                }
                case H2Frames.SETTINGS_MAX_FRAME_SIZE -> {
                    if (value < H2Frames.DEFAULT_MAX_FRAME || value > H2Frames.LARGEST_MAX_FRAME) {
                        throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "MAX_FRAME_SIZE of " + value);
                    }
                    synchronized (flow) { peerMaxFrame = value; }
                }
                default -> { /* the table size is not used (nothing is indexed on the way out); the rest only limit what we do not do */ }
            }
        }
        write(H2Frames.encode(H2Frames.SETTINGS, H2Frames.ACK, 0, new byte[0]));
    }

    /** A new initial window moves every open stream's window by the difference (RFC 9113 section 6.9.2). */
    private void changeInitialWindow(int value) throws H2Exception {
        synchronized (flow) {
            long delta = (long) value - peerInitialWindow;
            peerInitialWindow = value;
            for (Stream s : streams.values()) {
                s.sendWindow += delta;
                if (s.sendWindow > H2Frames.MAX_WINDOW) throw H2Exception.connection(H2Frames.FLOW_CONTROL_ERROR, "a stream window above 2^31-1");
            }
            flow.notifyAll();
        }
    }

    private void onPing(H2Frames.Frame f) throws IOException, H2Exception {
        if (f.stream() != 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "PING on a stream");
        if (f.payload().length != 8) throw H2Exception.connection(H2Frames.FRAME_SIZE_ERROR, "PING of " + f.payload().length + " bytes");
        if (!f.has(H2Frames.ACK)) write(H2Frames.encode(H2Frames.PING, H2Frames.ACK, 0, f.payload()));
    }

    private void onPriority(H2Frames.Frame f) throws H2Exception {
        if (f.stream() == 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "PRIORITY on stream 0");
        if (f.payload().length != 5) throw H2Exception.stream(H2Frames.FRAME_SIZE_ERROR, f.stream(), "PRIORITY of " + f.payload().length + " bytes");
    }

    private void onWindowUpdate(H2Frames.Frame f) throws H2Exception {
        if (f.payload().length != 4) throw H2Exception.connection(H2Frames.FRAME_SIZE_ERROR, "WINDOW_UPDATE of " + f.payload().length + " bytes");
        int increment = H2Frames.readInt32(f.payload(), 0) & 0x7fffffff;
        if (f.stream() == 0) {
            if (increment == 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "a window increment of 0");
            synchronized (flow) {
                connectionWindow += increment;
                if (connectionWindow > H2Frames.MAX_WINDOW) throw H2Exception.connection(H2Frames.FLOW_CONTROL_ERROR, "the connection window above 2^31-1");
                flow.notifyAll();
            }
            return;
        }
        if (increment == 0) throw H2Exception.stream(H2Frames.PROTOCOL_ERROR, f.stream(), "a window increment of 0");
        Stream s = streams.get(f.stream());
        if (s == null) {
            if (f.stream() > highestStream) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "WINDOW_UPDATE on a stream not yet opened");
            return;   // a stream already closed
        }
        synchronized (flow) {
            s.sendWindow += increment;
            if (s.sendWindow > H2Frames.MAX_WINDOW) throw H2Exception.stream(H2Frames.FLOW_CONTROL_ERROR, s.id, "a stream window above 2^31-1");
            flow.notifyAll();
        }
    }

    private void onReset(H2Frames.Frame f) throws H2Exception {
        if (f.stream() == 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "RST_STREAM on stream 0");
        if (f.payload().length != 4) throw H2Exception.connection(H2Frames.FRAME_SIZE_ERROR, "RST_STREAM of " + f.payload().length + " bytes");
        if (f.stream() > highestStream) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "RST_STREAM on a stream not yet opened");
        Stream s = streams.get(f.stream());
        if (s == null) return;
        s.reset = true;
        dropUndispatched(s.id);
        synchronized (flow) { flow.notifyAll(); }
    }

    private void onData(H2Frames.Frame f) throws IOException, H2Exception {
        if (f.stream() == 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "DATA on stream 0");
        byte[] p = f.payload();
        int offset = 0, length = p.length;
        if (f.has(H2Frames.PADDED)) {
            if (p.length < 1) throw H2Exception.connection(H2Frames.FRAME_SIZE_ERROR, "padded DATA with no pad length");
            int pad = p[0] & 0xff;
            if (pad >= p.length) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "padding longer than the frame");
            offset = 1;
            length = p.length - 1 - pad;
        }
        // The browser's whole frame, padding too, counts against the windows; give it back at once, as the body is held, not paced.
        byte[] credit = p.length > 0 ? H2Frames.encode(H2Frames.WINDOW_UPDATE, 0, 0, H2Frames.int32(p.length)) : new byte[0];
        Stream s = streams.get(f.stream());
        if (s == null || s.ended) write(credit);
        if (s == null) {
            if (f.stream() > highestStream) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "DATA on a stream not yet opened");
            return;   // a stream answered and closed already (a request too large, say): what the browser still sends is dropped
        }
        if (s.ended) throw H2Exception.stream(H2Frames.STREAM_CLOSED, s.id, "DATA after the end of the request");
        s.bodyBytes += length;
        if (s.bodyBytes > bodyLimit) {
            report.accept("Refused a request body larger than " + (bodyLimit >> 20) + " MB");
            write(credit);
            refuse(s, 413);
            return;
        }
        if (!budget.tryTake(length)) {
            report.accept("Refused a request because the HTTP/2 request bodies being held already came to the limit of " + (2 * bodyLimit >> 20) + " MB");
            write(credit);
            refuse(s, 503);
            return;
        }
        s.held += length;
        s.body.write(p, offset, length);
        if (f.has(H2Frames.END_STREAM)) {
            write(credit);
            s.ended = true;
            dispatch(s);
        } else {
            write(p.length > 0 ? concatFrames(credit, H2Frames.encode(H2Frames.WINDOW_UPDATE, 0, s.id, H2Frames.int32(p.length))) : credit);
        }
    }

    private static byte[] concatFrames(byte[] a, byte[] b) {
        byte[] out = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private void onHeaders(H2Frames.Frame f) throws IOException, H2Exception {
        int stream = f.stream();
        if (stream == 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "HEADERS on stream 0");
        byte[] p = f.payload();
        int offset = 0, end = p.length;
        if (f.has(H2Frames.PADDED)) {
            if (p.length < 1) throw H2Exception.connection(H2Frames.FRAME_SIZE_ERROR, "padded HEADERS with no pad length");
            end -= 1 + (p[0] & 0xff);
            offset = 1;
        }
        if (f.has(H2Frames.PRIORITY_FLAG)) offset += 5;
        if (end < offset) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "HEADERS shorter than its padding and priority");
        blockForClosedStream = false;
        if (!streams.containsKey(stream)) {
            if ((stream & 1) == 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "a request on the even stream " + stream);
            // A number at or below the highest seen is a stream already closed (RFC 9113 section 5.1.1): its block is still
            // decoded, which the table needs, and the stream alone is refused.
            if (stream <= highestStream) blockForClosedStream = true;
            else highestStream = stream;
        }
        block = new ByteArrayOutputStream();
        blockStream = stream;
        blockEnds = f.has(H2Frames.END_STREAM);
        appendBlock(p, offset, end - offset);
        if (f.has(H2Frames.END_HEADERS)) finishBlock();
    }

    private void onContinuation(H2Frames.Frame f) throws IOException, H2Exception {
        if (blockStream == 0) throw H2Exception.connection(H2Frames.PROTOCOL_ERROR, "CONTINUATION with no header block open");
        appendBlock(f.payload(), 0, f.payload().length);
        if (f.has(H2Frames.END_HEADERS)) finishBlock();
    }

    private void appendBlock(byte[] p, int from, int length) throws H2Exception {
        if ((long) block.size() + length > MAX_HEADER_BYTES) {
            throw H2Exception.connection(H2Frames.ENHANCE_YOUR_CALM, "a header block above " + MAX_HEADER_BYTES + " bytes");
        }
        block.write(p, from, length);
    }

    /** A header block is complete: decode it, which every block needs for the table's sake, and start the request or take its trailers. */
    private void finishBlock() throws IOException, H2Exception {
        int stream = blockStream;
        boolean ends = blockEnds;
        byte[] bytes = block.toByteArray();
        blockStream = 0;
        block = null;
        List<String[]> fields;
        try { fields = decoder.decode(bytes); }
        catch (Hpack.HpackException e) { throw H2Exception.connection(H2Frames.COMPRESSION_ERROR, e.getMessage()); }

        if (blockForClosedStream) throw H2Exception.stream(H2Frames.STREAM_CLOSED, stream, "HEADERS on a stream already closed");
        Stream existing = streams.get(stream);
        if (existing != null) {
            // Trailers: nothing in them reaches the server, as the HTTP/1.1 path does not forward them either.
            if (existing.ended) throw H2Exception.stream(H2Frames.STREAM_CLOSED, stream, "HEADERS after the end of the request");
            if (!ends) throw H2Exception.stream(H2Frames.PROTOCOL_ERROR, stream, "trailers without the end of the stream");
            existing.ended = true;
            dispatch(existing);
            return;
        }
        long size = 0;
        for (String[] f : fields) size += f[0].length() + f[1].length() + FIELD_OVERHEAD;
        if (size > MAX_HEADER_BYTES) {
            report.accept("Refused a request whose headers were larger than " + (MAX_HEADER_BYTES >> 10) + " KB");
            refuseUnopened(stream, 431);
            return;
        }
        if (draining) throw H2Exception.stream(H2Frames.REFUSED_STREAM, stream, "a request after the browser's GOAWAY");
        if (streams.size() >= MAX_CONCURRENT_STREAMS) {
            throw H2Exception.stream(H2Frames.REFUSED_STREAM, stream, "more than " + MAX_CONCURRENT_STREAMS + " streams open");
        }
        Stream s;
        synchronized (flow) { s = new Stream(stream, fields, peerInitialWindow); }
        streams.put(stream, s);
        if (ends) {
            s.ended = true;
            dispatch(s);
        }
    }

    // ---- requests ----

    private void dispatch(Stream s) {
        s.dispatched = true;
        handling.incrementAndGet();
        Thread.ofVirtual().name("proxy-h2-stream-" + s.id).start(() -> serve(s));
    }

    private void serve(Stream s) {
        boolean[] answered = new boolean[1];
        try {
            if (closed || s.reset) return;   // nobody is waiting for it
            byte[] head = H2Messages.requestHead(s.fields, s.body.size(), s.id);
            exchange.answer(head, s.body.toByteArray(), http1 -> {
                if (s.reset) return;
                answered[0] = true;
                send(s, H2Messages.reply(http1, "HEAD".equals(s.method())));
            });
            if (!answered[0] && !s.reset) resetStream(s.id, H2Frames.CANCEL);
        } catch (H2Exception e) {
            Debug.log("proxy h2 stream " + s.id + ": " + e.getMessage());
            resetStream(s.id, e.code);
        } catch (IOException e) {
            if (!closed && !s.reset) {
                Debug.log("proxy h2 stream " + s.id + " failed: " + e);
                resetStream(s.id, H2Frames.INTERNAL_ERROR);
            }
        } catch (Exception e) {
            Debug.log("proxy h2 stream " + s.id + " failed: " + e);
            if (!answered[0]) resetStream(s.id, H2Frames.INTERNAL_ERROR);
        } finally {
            streams.remove(s.id);
            release(s);
            if (handling.decrementAndGet() == 0 && draining) abort();
        }
    }

    // ---- responses ----

    private void send(Stream s, H2Messages.Reply reply) throws IOException {
        List<String[]> fields = new ArrayList<>(reply.fields().size() + 1);
        fields.add(new String[]{":status", String.valueOf(reply.status())});
        fields.addAll(reply.fields());
        byte[] body = reply.body();
        writeHeaders(s.id, fields, body.length == 0);
        for (int at = 0; at < body.length; ) {
            int n = reserve(s, body.length - at);
            boolean last = at + n == body.length;
            write(H2Frames.encode(H2Frames.DATA, last ? H2Frames.END_STREAM : 0, s.id, body, at, n));
            at += n;
        }
    }

    /** The header block as a HEADERS frame and as many CONTINUATIONs as the browser's frame size needs, with nothing between them. */
    private void writeHeaders(int stream, List<String[]> fields, boolean endStream) throws IOException {
        int max;
        synchronized (flow) { max = peerMaxFrame; }
        synchronized (writeLock) {
            byte[] encoded;
            try { encoded = encoder.encode(fields); }
            catch (Hpack.HpackException e) { throw new IOException("a response field cannot be sent: " + e.getMessage(), e); }
            ByteArrayOutputStream frames = new ByteArrayOutputStream(encoded.length + 64);
            int at = 0;
            boolean first = true;
            do {
                int n = Math.min(max, encoded.length - at);
                boolean last = at + n == encoded.length;
                int flags = (last ? H2Frames.END_HEADERS : 0) | (first && endStream ? H2Frames.END_STREAM : 0);
                frames.writeBytes(H2Frames.encode(first ? H2Frames.HEADERS : H2Frames.CONTINUATION, flags, stream, encoded, at, n));
                at += n;
                first = false;
            } while (at < encoded.length);
            write(frames.toByteArray());
        }
    }

    /** Wait until both windows have room and take up to {@code wanted} bytes of it, never more than one frame. */
    private int reserve(Stream s, int wanted) throws IOException {
        long deadline = System.nanoTime() + WINDOW_WAIT_MILLIS * 1_000_000;
        synchronized (flow) {
            while (true) {
                if (closed) throw new IOException("the connection closed");
                if (s.reset) throw new IOException("the browser reset the stream");
                long room = Math.min(connectionWindow, s.sendWindow);
                if (room > 0) {
                    int n = (int) Math.min(Math.min(room, wanted), peerMaxFrame);
                    connectionWindow -= n;
                    s.sendWindow -= n;
                    return n;
                }
                long left = (deadline - System.nanoTime()) / 1_000_000;
                if (left <= 0) throw new IOException("the browser left no room for the response for " + (WINDOW_WAIT_MILLIS / 1000) + " s");
                try { flow.wait(left); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted while waiting for window");
                }
            }
        }
    }

    // ---- refusing and ending ----

    /** Answer a stream's request with a bare status and stop it taking the rest of the request. */
    private void refuse(Stream s, int status) throws IOException {
        streams.remove(s.id);
        release(s);
        refuseUnopened(s.id, status);
    }

    private void refuseUnopened(int stream, int status) throws IOException {
        writeHeaders(stream, List.of(new String[]{":status", String.valueOf(status)}, new String[]{"content-length", "0"}), true);
        resetStream(stream, H2Frames.NO_ERROR);
    }

    private void resetStream(int stream, int code) {
        try { write(H2Frames.encode(H2Frames.RST_STREAM, 0, stream, H2Frames.int32(code))); }
        catch (IOException gone) { /* the connection is over, which resets every stream */ }
    }

    /** A stream the browser reset or we refused before its request was whole has nobody to answer it. */
    private void dropUndispatched(int stream) {
        Stream s = streams.get(stream);
        if (s != null && !s.dispatched) {
            streams.remove(stream);
            release(s);
        }
    }

    private void release(Stream s) {
        budget.give(s.held);
        s.held = 0;
    }

    /** Tell the browser the connection is ending, and why, and the last stream that will be answered. */
    private void goAway(int code, String why) {
        byte[] text = why == null ? new byte[0] : why.getBytes(StandardCharsets.ISO_8859_1);
        byte[] payload = new byte[8 + text.length];
        System.arraycopy(H2Frames.int32(highestStream), 0, payload, 0, 4);
        System.arraycopy(H2Frames.int32(code), 0, payload, 4, 4);
        System.arraycopy(text, 0, payload, 8, text.length);
        try { write(H2Frames.encode(H2Frames.GOAWAY, 0, 0, payload)); }
        catch (IOException gone) { /* nobody left to tell */ }
    }

    private void write(byte[] bytes) throws IOException {
        synchronized (writeLock) {
            if (closed) throw new IOException("the connection closed");
            writeStartedNanos = System.nanoTime();
            try {
                out.write(bytes);
                out.flush();
            } catch (IOException e) {
                abort();
                throw e;
            } finally {
                writeStartedNanos = 0;
            }
        }
    }

    /** End the connection from this side: every waiting stream gives up, and the read waiting for the browser is woken. */
    private void abort() {
        close();
        try { connection.close(); }
        catch (IOException ignored) { /* already closed, or closing fails: either way it is over */ }
    }

    private void close() {
        closed = true;
        synchronized (flow) { flow.notifyAll(); }
    }
}
