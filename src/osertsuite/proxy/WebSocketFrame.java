package osertsuite.proxy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A single RFC 6455 WebSocket frame. Reading unmasks the payload; encoding masks
 * it again when sending client-to-server, so a frame can be parsed, inspected or
 * edited and put back on the wire correctly in either direction.
 */
public final class WebSocketFrame {

    public boolean fin;
    public int opcode;
    /** The three bits kept for extensions, where they stand in the first byte (0x40, 0x20, 0x10). Under permessage-deflate, 0x40 on a message's first frame says it is compressed. */
    public int rsv;
    public byte[] payload = new byte[0];

    /** Read one frame, returning null at end of stream. Payload is returned unmasked. */
    /** The largest payload one frame may declare. Longer messages are sent as several frames. */
    public static final long MAX_PAYLOAD = 64L << 20;

    public static WebSocketFrame read(InputStream in) throws IOException {
        int b0 = in.read();
        if (b0 < 0) return null;
        int b1 = readByte(in);
        WebSocketFrame f = new WebSocketFrame();
        f.fin = (b0 & 0x80) != 0;
        f.rsv = b0 & 0x70;
        f.opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7F;
        if (len == 126) {
            len = (readByte(in) << 8) | readByte(in);
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) len = (len << 8) | readByte(in);
        }
        // The length is the sender's word alone, so room is made for the
        // payload only as its bytes actually arrive, in pieces: a header
        // declaring 64 MiB followed by silence costs a small buffer, not
        // 64 MiB, on every connection it is sent on.
        if (len < 0 || len > MAX_PAYLOAD) throw new IOException("frame too large: it declares " + len + " bytes");
        byte[] mask = new byte[4];
        if (masked) readFully(in, mask);
        // Room is made for what the frame holds and no more: a frame with nothing in it (a ping, a close) costs no buffer.
        int pieceSize = (int) Math.min(len, 8192);
        ByteArrayOutputStream buf = new ByteArrayOutputStream(pieceSize);
        byte[] piece = new byte[pieceSize];
        long remaining = len;
        while (remaining > 0) {
            int k = in.read(piece, 0, (int) Math.min(piece.length, remaining));
            if (k < 0) throw new IOException("unexpected end of WebSocket stream");
            buf.write(piece, 0, k);
            remaining -= k;
        }
        byte[] p = buf.toByteArray();
        if (masked) for (int i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
        f.payload = p;
        return f;
    }

    /** Encode a frame no extension has touched, masking the payload when {@code mask} is true (client-to-server). */
    public static byte[] encode(boolean fin, int opcode, byte[] payload, boolean mask) {
        return encode(fin, 0, opcode, payload, mask);
    }

    /** Encode a frame with the bits an extension set on it, as {@link #rsv} holds them. */
    public static byte[] encode(boolean fin, int rsv, int opcode, byte[] payload, boolean mask) {
        if (payload == null) payload = new byte[0];
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write((fin ? 0x80 : 0) | (rsv & 0x70) | (opcode & 0x0F));
        int lenCode = payload.length < 126 ? payload.length : (payload.length <= 0xFFFF ? 126 : 127);
        o.write((mask ? 0x80 : 0) | lenCode);
        if (lenCode == 126) {
            o.write((payload.length >> 8) & 0xFF);
            o.write(payload.length & 0xFF);
        } else if (lenCode == 127) {
            for (int i = 7; i >= 0; i--) o.write((int) (((long) payload.length >> (8 * i)) & 0xFF));
        }
        if (mask) {
            byte[] key = new byte[4];
            new java.security.SecureRandom().nextBytes(key);
            o.write(key, 0, 4);
            for (int i = 0; i < payload.length; i++) o.write(payload[i] ^ key[i & 3]);
        } else {
            o.writeBytes(payload);
        }
        return o.toByteArray();
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new IOException("unexpected end of WebSocket stream");
        return b & 0xFF;
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int k = in.read(buf, off, buf.length - off);
            if (k < 0) throw new IOException("unexpected end of WebSocket stream");
            off += k;
        }
    }
}
