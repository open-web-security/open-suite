package osertsuite.race.h2;

import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The race-only HTTP/2 client: one connection, one stream per request, and every request's
 * final DATA frame written in one buffer and one flush.
 *
 * <p>It is deliberately small. It speaks the part of HTTP/2 a group send needs — the
 * connection preface, SETTINGS, HEADERS with CONTINUATION, DATA with flow control, PING and
 * the response frames — and nothing else. Normal sends stay with {@link HttpClient} and the
 * JDK's client; this exists because only a raw frame writer can hold the last frame of every
 * stream and release them together.
 *
 * <p>The connection is used once. The frame plan is built after the server's SETTINGS are in,
 * and a group that will not fit (too many streams, a body larger than the flow-control window)
 * is refused before any request frame is written, so the caller can send it another way.
 */
public final class H2Race {

    private static final byte[] PREFACE = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] EMPTY = new byte[0];

    private static final int DATA = 0;
    private static final int HEADERS = 1;
    private static final int RST_STREAM = 3;
    private static final int SETTINGS = 4;
    private static final int PUSH_PROMISE = 5;
    private static final int PING = 6;
    private static final int GOAWAY = 7;
    private static final int WINDOW_UPDATE = 8;
    private static final int CONTINUATION = 9;

    private static final int END_STREAM = 0x1;
    private static final int ACK = 0x1;
    private static final int END_HEADERS = 0x4;
    private static final int PADDED = 0x8;
    private static final int PRIORITY = 0x20;

    private static final int CONNECTION_WINDOW = 65535;
    private static final int MAX_HEADER_BYTES = 1 << 20;
    private static final int DEFAULT_MAX_FRAME = 16384;
    private static final int DEFAULT_WINDOW = 65535;
    private static final int DEFAULT_TABLE = 4096;

    /** The connection a race can use; production wraps a socket, a test a recorder. */
    public interface Wire extends Closeable {
        InputStream in() throws IOException;
        OutputStream out() throws IOException;
        void setSoTimeout(int millis) throws IOException;
        String remoteIp();
    }

    /** What became of one request in the batch. */
    public static final class Sent {
        public final HttpClient.Result result;
        public final String error;
        public final long millis;
        public final long endedNanos;

        Sent(HttpClient.Result result, String error, long millis, long endedNanos) {
            this.result = result;
            this.error = error;
            this.millis = millis;
            this.endedNanos = endedNanos;
        }
    }

    /** The whole batch: one entry per request, in request order. */
    public static final class Batch {
        public final Sent[] sent;
        public final long spreadNanos;

        Batch(Sent[] sent, long spreadNanos) {
            this.sent = sent;
            this.spreadNanos = spreadNanos;
        }
    }

    /**
     * Builds the requests that actually go on the wire. It is called once the connection has
     * room for the whole group, so a rule that changes a request runs only when the batch will
     * really take it.
     */
    public interface Preparer {
        List<HttpMessage> prepare(List<HttpMessage> requests) throws Refused;
    }

    /** The connection failed before any request frame; nothing of the group was sent. */
    public static final class NothingSent extends IOException {
        public NothingSent(String message, Throwable cause) { super(message, cause); }
    }

    /** The group cannot go on one connection; no request frame has been written. */
    public static final class Refused extends Exception {
        public final String reason;

        public Refused(String reason) {
            super(reason);
            this.reason = reason;
        }
    }

    private H2Race() { }

    /** The production wire: the socket's own streams and address. */
    public static Wire wire(Socket socket) {
        return new Wire() {
            @Override public InputStream in() throws IOException { return socket.getInputStream(); }
            @Override public OutputStream out() throws IOException { return socket.getOutputStream(); }
            @Override public void setSoTimeout(int millis) throws IOException { socket.setSoTimeout(millis); }
            @Override public String remoteIp() {
                try { return ((java.net.InetSocketAddress) socket.getRemoteSocketAddress()).getAddress().getHostAddress(); }
                catch (Exception ignored) { return ""; }
            }
            @Override public void close() throws IOException { socket.close(); }
        };
    }

    /**
     * Send every request on one HTTP/2 connection. All frames but each request's last DATA frame
     * go first; after {@code settleMillis} the PING and every last frame go in one write.
     *
     * @throws Refused when no request frame has been written, so the caller may fall back
     */
    public static Batch sendAll(Wire wire, HttpService service, List<HttpMessage> requests,
                                boolean unpackGzip, int settleMillis, long answerMillis)
            throws IOException, Refused {
        return sendAll(wire, service, requests, null, unpackGzip, settleMillis, answerMillis);
    }

    /** The same, with the session and traffic rules applied only once the batch is certain. */
    public static Batch sendAll(Wire wire, HttpService service, List<HttpMessage> requests,
                                Preparer preparer, boolean unpackGzip, int settleMillis, long answerMillis)
            throws IOException, Refused {
        if (requests.isEmpty()) throw new IllegalArgumentException("no requests");
        long startedNanos = System.nanoTime();
        InputStream in = wire.in();
        OutputStream out = wire.out();

        Settings settings;
        try {
            out.write(PREFACE);
            out.write(frame(SETTINGS, 0, 0, settingsPayload()));
            out.flush();
            int handshakeMs = (int) Math.min(Math.max(1000, answerMillis), 10_000);
            wire.setSoTimeout(handshakeMs);
            settings = readSettings(wire, in, out, handshakeMs);
            out.write(frame(SETTINGS, ACK, 0, EMPTY));
            out.flush();
        } catch (Refused e) {
            throw e;
        } catch (IOException e) {
            throw new NothingSent("the HTTP/2 connection failed before the requests were sent", e);
        }

        int n = requests.size();
        if (settings.maxConcurrentStreams < n) {
            throw new Refused("the server allows only " + settings.maxConcurrentStreams + " concurrent streams");
        }
        if (settings.maxFrameSize < 16384 || settings.maxFrameSize > 16777215) {
            throw new Refused("the server asked for an invalid maximum frame size (" + settings.maxFrameSize + ")");
        }

        checkWindows(settings, requests);
        List<HttpMessage> onWire = requests;
        if (preparer != null) {
            onWire = preparer.prepare(requests);
            if (onWire == null || onWire.size() != n) {
                throw new Refused("the prepared group is not the same size as the one offered");
            }
            checkWindows(settings, onWire);
        }

        Hpack.Encoder encoder = new Hpack.Encoder(settings.headerTableSize);
        Prepared[] prepared = new Prepared[n];
        for (int i = 0; i < n; i++) {
            prepared[i] = prepare(onWire.get(i), service, i * 2 + 1, settings.maxFrameSize, encoder);
        }

        ByteArrayOutputStream before = new ByteArrayOutputStream();
        ByteArrayOutputStream release = new ByteArrayOutputStream();
        release.write(frame(PING, 0, 0, new byte[8]));
        for (Prepared p : prepared) {
            for (int i = 0; i < p.frames.size() - 1; i++) before.write(p.frames.get(i));
            release.write(p.frames.get(p.frames.size() - 1));
        }
        out.write(before.toByteArray());
        out.flush();
        sleep(settleMillis);

        long sentAt = System.currentTimeMillis();
        long releasedNanos = System.nanoTime();
        out.write(release.toByteArray());
        out.flush();

        return readAnswers(wire, service, onWire, prepared, unpackGzip, answerMillis,
                startedNanos, sentAt, releasedNanos);
    }

    // ---- requests ----

    private static void checkWindows(Settings settings, List<HttpMessage> requests) throws Refused {
        long bodyBytes = 0;
        for (HttpMessage request : requests) {
            if (request.body().length > settings.initialWindowSize) {
                throw new Refused("a request body is larger than the server's stream window ("
                        + settings.initialWindowSize + " bytes)");
            }
            bodyBytes += request.body().length;
            if (bodyBytes > CONNECTION_WINDOW) {
                throw new Refused("the group's bodies are larger than the connection window ("
                        + CONNECTION_WINDOW + " bytes)");
            }
        }
    }

    private static Prepared prepare(HttpMessage request, HttpService service, int streamId,
                                    int maxFrame, Hpack.Encoder encoder) throws Refused {
        List<byte[]> frames = new ArrayList<>();
        byte[] block;
        try {
            block = encoder.encode(headers(request, service));
        } catch (Hpack.HpackException e) {
            throw new Refused("a request header cannot be sent over HTTP/2: " + e.getMessage());
        }
        int at = 0;
        for (int first = 0; ; first++) {
            int take = Math.min(maxFrame, block.length - at);
            byte[] chunk = new byte[take];
            System.arraycopy(block, at, chunk, 0, take);
            at += take;
            boolean last = at >= block.length;
            frames.add(frame(first == 0 ? HEADERS : CONTINUATION, last ? END_HEADERS : 0, streamId, chunk));
            if (last) break;
        }
        byte[] body = request.body();
        if (body.length == 0) {
            frames.add(frame(DATA, END_STREAM, streamId, EMPTY));
        } else {
            int early = body.length - 1;
            for (int off = 0; off < early; off += maxFrame) {
                int take = Math.min(maxFrame, early - off);
                byte[] chunk = new byte[take];
                System.arraycopy(body, off, chunk, 0, take);
                frames.add(frame(DATA, 0, streamId, chunk));
            }
            frames.add(frame(DATA, END_STREAM, streamId, new byte[]{body[body.length - 1]}));
        }
        return new Prepared(frames, streamId, request);
    }

    private static List<String[]> headers(HttpMessage request, HttpService service) {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{":method", request.method()});
        out.add(new String[]{":scheme", service.secure() ? "https" : "http"});
        out.add(new String[]{":authority", authority(service)});
        String path = request.path();
        if (path.isEmpty()) path = "/";
        String query = request.query();
        if (!query.isEmpty()) path += "?" + query;
        out.add(new String[]{":path", path});
        for (String line : request.headerLines()) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (name.isEmpty()) continue;
            switch (name) {
                case "connection", "keep-alive", "proxy-connection", "transfer-encoding",
                        "upgrade", "host", "expect", "content-length":
                    continue;
                case "te":
                    if (!value.equalsIgnoreCase("trailers")) continue;
                    break;
                default:
                    break;
            }
            out.add(new String[]{name, value});
        }
        if (request.body().length > 0) {
            out.add(new String[]{"content-length", String.valueOf(request.body().length)});
        }
        return out;
    }

    private static String authority(HttpService service) {
        String host = service.host();
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) host = "[" + host + "]";
        return service.defaultPort() ? host : host + ":" + service.port();
    }

    private static final class Prepared {
        final List<byte[]> frames;
        final int streamId;
        final HttpMessage request;

        Prepared(List<byte[]> frames, int streamId, HttpMessage request) {
            this.frames = frames;
            this.streamId = streamId;
            this.request = request;
        }
    }

    // ---- settings ----

    private static final class Settings {
        int headerTableSize = DEFAULT_TABLE;
        int maxConcurrentStreams = Integer.MAX_VALUE;
        int initialWindowSize = DEFAULT_WINDOW;
        int maxFrameSize = DEFAULT_MAX_FRAME;
    }

    private static byte[] settingsPayload() {
        // SETTINGS_ENABLE_PUSH = 0: server push has no place in a race.
        return new byte[]{0, 2, 0, 0, 0, 0};
    }

    private static Settings readSettings(Wire wire, InputStream in, OutputStream out, long timeoutMs) throws IOException, Refused {
        Settings settings = new Settings();
        // An overall deadline, as readAnswers has: the socket timeout alone
        // is per read, so a server dripping WINDOW_UPDATE or PING frames,
        // each just inside it, would hold the handshake open indefinitely
        // without ever sending its SETTINGS.
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new SocketTimeoutException("timed out waiting for the server's SETTINGS");
            wire.setSoTimeout((int) Math.max(1, Math.min(Integer.MAX_VALUE, remaining / 1_000_000L)));
            Frame f = readFrame(in);
            if (f == null) throw new EOFException("the server closed the connection before its SETTINGS");
            switch (f.type) {
                case SETTINGS:
                    if ((f.flags & ACK) == 0) {
                        apply(settings, f.payload);
                        return settings;
                    }
                    break;
                case PING:
                    if ((f.flags & ACK) == 0) write(out, frame(PING, ACK, 0, f.payload));
                    break;
                case WINDOW_UPDATE:
                    break;
                case GOAWAY:
                    throw new IOException("the server closed the connection before the requests were sent");
                default:
                    break;
            }
        }
    }

    private static void apply(Settings settings, byte[] payload) throws Refused {
        for (int i = 0; i + 6 <= payload.length; i += 6) {
            int id = ((payload[i] & 0xff) << 8) | (payload[i + 1] & 0xff);
            long value = ((long) (payload[i + 2] & 0xff) << 24) | ((long) (payload[i + 3] & 0xff) << 16)
                    | ((long) (payload[i + 4] & 0xff) << 8) | (payload[i + 5] & 0xff);
            switch (id) {
                case 1 -> settings.headerTableSize = (int) Math.min(Integer.MAX_VALUE, value);
                case 3 -> settings.maxConcurrentStreams = (int) Math.min(Integer.MAX_VALUE, value);
                case 4 -> {
                    if (value > Integer.MAX_VALUE) throw new Refused("the server asked for an invalid initial window");
                    settings.initialWindowSize = (int) value;
                }
                case 5 -> settings.maxFrameSize = (int) Math.min(Integer.MAX_VALUE, value);
                default -> { }
            }
        }
    }

    // ---- answers ----

    private static Batch readAnswers(Wire wire, HttpService service, List<HttpMessage> requests,
                                     Prepared[] prepared, boolean unpackGzip, long answerMillis,
                                     long startedNanos, long sentAt, long releasedNanos) throws IOException {
        int n = requests.size();
        Map<Integer, State> byStream = new HashMap<>();
        for (int i = 0; i < n; i++) {
            byStream.put(prepared[i].streamId, new State(prepared[i].streamId));
        }
        Hpack.Decoder decoder = new Hpack.Decoder(DEFAULT_TABLE);
        InputStream in = wire.in();
        OutputStream out = wire.out();
        int left = n;
        long deadline = releasedNanos + Math.max(1, answerMillis) * 1_000_000L;
        boolean closed = false;

        while (left > 0) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            // Wait for the whole remaining time; a short timeout could cut a frame in half.
            wire.setSoTimeout((int) Math.max(1, Math.min(Integer.MAX_VALUE, remaining / 1_000_000L)));
            Frame f;
            try {
                f = readFrame(in);
            } catch (SocketTimeoutException e) {
                break;
            } catch (IOException e) {
                closed = true;
                break;
            }
            if (f == null) { closed = true; break; }

            State state = byStream.get(f.stream);
            switch (f.type) {
                case SETTINGS:
                    if ((f.flags & ACK) == 0) {
                        if (f.payload.length % 6 != 0) throw new IOException("a SETTINGS frame is not a multiple of 6 bytes");
                        write(out, frame(SETTINGS, ACK, 0, EMPTY));
                    }
                    break;
                case PING:
                    if (f.payload.length != 8) throw new IOException("a PING frame did not carry 8 bytes");
                    if ((f.flags & ACK) == 0) write(out, frame(PING, ACK, 0, f.payload));
                    break;
                case WINDOW_UPDATE:
                    break;
                case GOAWAY:
                    int last = lastStreamId(f.payload);
                    for (State s : byStream.values()) {
                        if (s.complete || s.streamId <= last) continue;
                        s.error = "the server did not process the request (GOAWAY)";
                        s.complete = true;
                        s.endedNanos = System.nanoTime();
                        left--;
                    }
                    break;
                case RST_STREAM:
                    if (state != null && !state.complete) {
                        state.error = "the server reset the stream (error " + errorCode(f.payload) + ")";
                        state.complete = true;
                        state.endedNanos = System.nanoTime();
                        left--;
                    }
                    break;
                case DATA:
                    if (state != null && !state.complete) {
                        if (state.firstByteNanos == 0) state.firstByteNanos = System.nanoTime();
                        int off = 0, len = f.payload.length;
                        if ((f.flags & PADDED) != 0 && len > 0) {
                            int pad = f.payload[0] & 0xff;
                            off = 1;
                            len = len - 1 - pad;
                        }
                        if (len < 0) {
                            state.error = "a padded DATA frame was shorter than its padding";
                            state.complete = true;
                            state.endedNanos = System.nanoTime();
                            left--;
                            write(out, frame(RST_STREAM, 0, f.stream, ints(1)));   // PROTOCOL_ERROR
                        } else if (len > 0) {
                            state.body.write(f.payload, off, len);
                            updateWindow(out, f.stream, f.payload.length);
                        } else if (f.payload.length > 0) {
                            updateWindow(out, f.stream, f.payload.length);
                        }
                        if (state.complete) {
                            // nothing more for this stream
                        } else if (state.body.size() > HttpClient.bodyLimit()) {
                            state.cut = true;
                            state.complete = true;
                            state.endedNanos = System.nanoTime();
                            left--;
                            write(out, frame(RST_STREAM, 0, f.stream, ints(8)));   // CANCEL
                        } else if ((f.flags & END_STREAM) != 0) {
                            state.complete = true;
                            state.endedNanos = System.nanoTime();
                            left--;
                        }
                    }
                    break;
                case HEADERS:
                    if (state != null && !state.complete) {
                        if (state.firstByteNanos == 0) state.firstByteNanos = System.nanoTime();
                        int off = 0, len = f.payload.length;
                        if ((f.flags & PADDED) != 0 && len > 0) {
                            int pad = f.payload[0] & 0xff;
                            off = 1;
                            len = len - 1 - pad;
                        }
                        if ((f.flags & PRIORITY) != 0 && len >= 5) { off += 5; len -= 5; }
                        if (len < 0) {
                            state.error = "a padded HEADERS frame was shorter than its padding";
                            state.complete = true;
                            state.endedNanos = System.nanoTime();
                            left--;
                            write(out, frame(RST_STREAM, 0, f.stream, ints(1)));
                        } else if (state.headerBlock.size() + len > MAX_HEADER_BYTES) {
                            state.error = "the answer's headers are larger than " + MAX_HEADER_BYTES + " bytes";
                            state.complete = true;
                            state.endedNanos = System.nanoTime();
                            left--;
                            write(out, frame(RST_STREAM, 0, f.stream, ints(11)));   // ENHANCE_YOUR_CALM
                        } else {
                            state.headerBlock.write(f.payload, off, len);
                            state.continuing = (f.flags & END_HEADERS) == 0;
                            state.endStreamAfterHeaders = state.continuing && (f.flags & END_STREAM) != 0;
                            boolean failed = false;
                            if (!state.continuing) failed = decode(decoder, state);
                            if (failed) {
                                left--;
                            } else if (!state.continuing && (f.flags & END_STREAM) != 0) {
                                state.complete = true;
                                state.endedNanos = System.nanoTime();
                                left--;
                            }
                        }
                    }
                    break;
                case CONTINUATION:
                    if (state != null && !state.complete && state.continuing) {
                        if (state.headerBlock.size() + f.payload.length > MAX_HEADER_BYTES) {
                            state.error = "the answer's headers are larger than " + MAX_HEADER_BYTES + " bytes";
                            state.complete = true;
                            state.endedNanos = System.nanoTime();
                            left--;
                            write(out, frame(RST_STREAM, 0, f.stream, ints(11)));
                        } else {
                            state.headerBlock.write(f.payload, 0, f.payload.length);
                            if ((f.flags & END_HEADERS) != 0) {
                                state.continuing = false;
                                boolean failed = decode(decoder, state);
                                if (failed) {
                                    left--;
                                } else if (state.endStreamAfterHeaders) {
                                    state.endStreamAfterHeaders = false;
                                    state.complete = true;
                                    state.endedNanos = System.nanoTime();
                                    left--;
                                }
                            }
                        }
                    }
                    break;
                case PUSH_PROMISE:
                    // Push was disabled in our SETTINGS; a push also carries a header block that
                    // would have to be decoded to keep the shared HPACK table in step. Closing is
                    // the only safe answer.
                    throw new IOException("the server pushed a stream after push was disabled");
                default:
                    break;
            }
        }

        Sent[] sent = new Sent[n];
        long now = System.nanoTime();
        for (int i = 0; i < n; i++) {
            State s = byStream.get(prepared[i].streamId);
            if (!s.complete) {
                String why = closed ? "the server closed the connection before the answer" : "no answer in time";
                sent[i] = new Sent(null, why, (now - startedNanos) / 1_000_000L, 0);
                continue;
            }
            if (s.error != null) {
                sent[i] = new Sent(null, s.error, (s.endedNanos - startedNanos) / 1_000_000L, s.endedNanos);
                continue;
            }
            String status = s.status();
            if (status == null) {
                sent[i] = new Sent(null, "the answer had no :status", (s.endedNanos - startedNanos) / 1_000_000L, s.endedNanos);
                continue;
            }
            HttpMessage response = new HttpMessage(responseBytes(s, status));
            if (unpackGzip) HttpClient.unpack(response);
            HttpClient.Result result = new HttpClient.Result();
            result.response = response;
            String ip = wire.remoteIp();
            result.remoteIp = ip == null ? "" : ip;
            result.sentAt = sentAt;
            result.firstByteMillis = s.firstByteNanos == 0 ? -1 : (s.firstByteNanos - releasedNanos) / 1_000_000L;
            result.millis = (s.endedNanos - startedNanos) / 1_000_000L;
            result.finalService = service;
            result.finalRequest = prepared[i].request;
            if (s.cut) result.note = "The response body was larger than " + (HttpClient.bodyLimit() >> 20)
                    + " MB; only the first " + (HttpClient.bodyLimit() >> 20) + " MB were kept.";
            sent[i] = new Sent(result, null, result.millis, s.endedNanos);
        }
        return new Batch(sent, 0);
    }

    /** True when the block was bad and the stream has been ended with that error. */
    private static boolean decode(Hpack.Decoder decoder, State state) {
        try {
            List<String[]> fields = decoder.decode(state.headerBlock.toByteArray());
            state.headerBlock.reset();
            if (state.headers.isEmpty()) state.headers = fields;
            else if (isInterim(state.headers) && hasStatus(fields)) state.headers = fields;
            else state.trailers.addAll(fields);
            return false;
        } catch (Hpack.HpackException e) {
            state.error = "the answer's headers could not be decoded: " + e.getMessage();
            state.complete = true;
            state.endedNanos = System.nanoTime();
            return true;
        }
    }

    private static boolean hasStatus(List<String[]> fields) {
        for (String[] f : fields) if (":status".equals(f[0])) return true;
        return false;
    }

    private static boolean isInterim(List<String[]> fields) {
        for (String[] f : fields) {
            if (":status".equals(f[0])) return f[1].startsWith("1");
        }
        return false;
    }

    private static int lastStreamId(byte[] payload) {
        if (payload.length < 4) return 0;
        return ((payload[0] & 0x7f) << 24) | ((payload[1] & 0xff) << 16)
                | ((payload[2] & 0xff) << 8) | (payload[3] & 0xff);
    }

    private static byte[] responseBytes(State state, String status) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, "HTTP/2 " + status + "\r\n");
        for (String[] f : state.headers) {
            if (f[0].startsWith(":")) continue;
            writeAscii(out, f[0] + ": " + f[1] + "\r\n");
        }
        for (String[] f : state.trailers) {
            if (f[0].startsWith(":")) continue;
            writeAscii(out, f[0] + ": " + f[1] + "\r\n");
        }
        writeAscii(out, "\r\n");
        byte[] body = state.body.toByteArray();
        int bodyLength = state.cut ? (int) Math.min(body.length, HttpClient.bodyLimit()) : body.length;
        out.write(body, 0, bodyLength);
        return out.toByteArray();
    }

    private static final class State {
        final int streamId;
        final ByteArrayOutputStream headerBlock = new ByteArrayOutputStream();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        List<String[]> headers = new ArrayList<>();
        final List<String[]> trailers = new ArrayList<>();
        boolean continuing;
        boolean endStreamAfterHeaders;
        boolean complete;
        boolean cut;
        String error;
        long firstByteNanos;
        long endedNanos;

        State(int streamId) { this.streamId = streamId; }

        String status() {
            for (String[] f : headers) if (":status".equals(f[0])) return f[1];
            return null;
        }
    }

    // ---- frames ----

    static final class Frame {
        final int type;
        final int flags;
        final int stream;
        final byte[] payload;

        Frame(int type, int flags, int stream, byte[] payload) {
            this.type = type;
            this.flags = flags;
            this.stream = stream;
            this.payload = payload;
        }
    }

    static Frame readFrame(InputStream in) throws IOException {
        byte[] head = readN(in, 9);
        if (head == null) return null;
        int length = ((head[0] & 0xff) << 16) | ((head[1] & 0xff) << 8) | (head[2] & 0xff);
        int type = head[3] & 0xff;
        int flags = head[4] & 0xff;
        int stream = ((head[5] & 0x7f) << 24) | ((head[6] & 0xff) << 16)
                | ((head[7] & 0xff) << 8) | (head[8] & 0xff);
        // We never raised SETTINGS_MAX_FRAME_SIZE, so a frame past the default is the server breaking the protocol (and would be
        // allocated whole from its own length field).
        if (length > DEFAULT_MAX_FRAME) throw new IOException("the server sent a frame of " + length + " bytes, more than the " + DEFAULT_MAX_FRAME + " allowed");
        byte[] payload = length == 0 ? EMPTY : readN(in, length);
        if (payload == null) throw new EOFException("the connection ended inside a frame");
        return new Frame(type, flags, stream, payload);
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] out = new byte[n];
        int at = 0;
        while (at < n) {
            int k = in.read(out, at, n - at);
            if (k < 0) {
                if (at == 0) return null;
                throw new EOFException("the connection ended inside a frame");
            }
            at += k;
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

    private static void write(OutputStream out, byte[] bytes) throws IOException {
        out.write(bytes);
        out.flush();
    }

    private static int errorCode(byte[] payload) {
        if (payload.length < 4) return -1;
        return ((payload[0] & 0xff) << 24) | ((payload[1] & 0xff) << 16)
                | ((payload[2] & 0xff) << 8) | (payload[3] & 0xff);
    }

    private static byte[] ints(int value) {
        return new byte[]{(byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8), (byte) value};
    }

    private static void updateWindow(OutputStream out, int stream, int bytes) {
        try {
            write(out, frame(WINDOW_UPDATE, 0, 0, ints(bytes)));
            write(out, frame(WINDOW_UPDATE, 0, stream, ints(bytes)));
        } catch (IOException ignored) {
            // The read loop will see the broken connection on its next frame.
        }
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
        out.write(bytes, 0, bytes.length);
    }

    private static void sleep(int millis) {
        if (millis <= 0) return;
        try { Thread.sleep(millis); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
