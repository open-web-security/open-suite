package osertsuite.proxy.h2;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;

/** HTTP/2 framing (RFC 9113 section 4): the frame types, flags, error codes and settings, and reading and writing one frame. */
final class H2Frames {
    private H2Frames() {}

    static final int DATA = 0, HEADERS = 1, PRIORITY = 2, RST_STREAM = 3, SETTINGS = 4,
            PUSH_PROMISE = 5, PING = 6, GOAWAY = 7, WINDOW_UPDATE = 8, CONTINUATION = 9;

    static final int END_STREAM = 0x1, ACK = 0x1, END_HEADERS = 0x4, PADDED = 0x8, PRIORITY_FLAG = 0x20;

    static final int NO_ERROR = 0, PROTOCOL_ERROR = 1, INTERNAL_ERROR = 2, FLOW_CONTROL_ERROR = 3,
            STREAM_CLOSED = 5, FRAME_SIZE_ERROR = 6, REFUSED_STREAM = 7, CANCEL = 8,
            COMPRESSION_ERROR = 9, ENHANCE_YOUR_CALM = 11;

    static final int SETTINGS_ENABLE_PUSH = 2, SETTINGS_MAX_CONCURRENT_STREAMS = 3,
            SETTINGS_INITIAL_WINDOW_SIZE = 4, SETTINGS_MAX_FRAME_SIZE = 5, SETTINGS_MAX_HEADER_LIST_SIZE = 6;

    static final int DEFAULT_WINDOW = 65535;
    static final int MAX_WINDOW = Integer.MAX_VALUE;
    static final int DEFAULT_MAX_FRAME = 16384;
    static final int LARGEST_MAX_FRAME = (1 << 24) - 1;

    /** One frame as it came off the wire. */
    record Frame(int type, int flags, int stream, byte[] payload) {
        boolean has(int flag) { return (flags & flag) != 0; }
    }

    /**
     * Read the next frame, or null when the stream ended between frames. A read that times out
     * between frames throws {@link SocketTimeoutException} with nothing lost, so the caller may
     * read again; one that times out inside a frame is a failure, as half a frame cannot be resumed.
     */
    static Frame read(InputStream in, int maxPayload) throws IOException, H2Exception {
        int first = in.read();
        if (first < 0) return null;
        byte[] head = new byte[9];
        head[0] = (byte) first;
        readFully(in, head, 1, 8);
        int length = ((head[0] & 0xff) << 16) | ((head[1] & 0xff) << 8) | (head[2] & 0xff);
        if (length > maxPayload) throw H2Exception.connection(FRAME_SIZE_ERROR, "a frame of " + length + " bytes is larger than the " + maxPayload + " allowed");
        int stream = ((head[5] & 0x7f) << 24) | ((head[6] & 0xff) << 16) | ((head[7] & 0xff) << 8) | (head[8] & 0xff);
        byte[] payload = new byte[length];
        readFully(in, payload, 0, length);
        return new Frame(head[3] & 0xff, head[4] & 0xff, stream, payload);
    }

    private static void readFully(InputStream in, byte[] into, int from, int count) throws IOException {
        int at = from, end = from + count;
        try {
            while (at < end) {
                int n = in.read(into, at, end - at);
                if (n < 0) throw new EOFException("the connection ended inside a frame");
                at += n;
            }
        } catch (SocketTimeoutException e) {
            throw new IOException("the connection stalled inside a frame", e);
        }
    }

    /** The bytes of a frame. */
    static byte[] encode(int type, int flags, int stream, byte[] payload, int from, int length) {
        byte[] out = new byte[9 + length];
        out[0] = (byte) (length >> 16);
        out[1] = (byte) (length >> 8);
        out[2] = (byte) length;
        out[3] = (byte) type;
        out[4] = (byte) flags;
        out[5] = (byte) (stream >> 24);
        out[6] = (byte) (stream >> 16);
        out[7] = (byte) (stream >> 8);
        out[8] = (byte) stream;
        System.arraycopy(payload, from, out, 9, length);
        return out;
    }

    static byte[] encode(int type, int flags, int stream, byte[] payload) {
        return encode(type, flags, stream, payload, 0, payload.length);
    }

    /** A 32-bit big-endian integer. */
    static byte[] int32(int value) {
        return new byte[]{(byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8), (byte) value};
    }

    static int readInt32(byte[] b, int at) {
        return ((b[at] & 0xff) << 24) | ((b[at + 1] & 0xff) << 16) | ((b[at + 2] & 0xff) << 8) | (b[at + 3] & 0xff);
    }
}
