package osertsuite.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The first TLS record of a connection that did not ask for a tunnel, as an invisible listener reads it: the record is kept whole, so the
 * TLS layer can be given it back, and the server name the client asks for is read from it. Every length is checked against what is
 * there; anything that does not add up gives no name rather than an error.
 */
final class ClientHello {
    /** The TLS record type of a handshake, the first byte a TLS client sends. */
    static final int HANDSHAKE = 0x16;
    /** The most a record may hold: 2^14 bytes, plus room a peer may add. */
    static final int MOST_RECORD = (1 << 14) + 2048;

    private ClientHello() {}

    /** Read the rest of a record whose first byte, {@link #HANDSHAKE}, was already read; the whole record is returned, that byte included. */
    static byte[] readRecord(InputStream in) throws IOException {
        byte[] header = in.readNBytes(4);
        if (header.length < 4) throw new IOException("the connection ended in a TLS record header");
        int length = ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
        if (length == 0 || length > MOST_RECORD) throw new IOException("a TLS record of " + length + " bytes");
        byte[] body = in.readNBytes(length);
        if (body.length < length) throw new IOException("the connection ended in a TLS record");
        byte[] record = new byte[5 + length];
        record[0] = (byte) HANDSHAKE;
        System.arraycopy(header, 0, record, 1, 4);
        System.arraycopy(body, 0, record, 5, length);
        return record;
    }

    /** The host name a ClientHello record asks for (its server name extension), or null when it names none or the record is not one. */
    static String serverName(byte[] record) {
        try {
            if (record == null || record.length < 5 + 4 || (record[0] & 0xFF) != HANDSHAKE) return null;
            int end = Math.min(record.length, 5 + u16(record, 3));
            int p = 5;
            if ((record[p] & 0xFF) != 1) return null;                       // ClientHello
            int helloEnd = Math.min(end, p + 4 + u24(record, p + 1));
            p += 4 + 2 + 32;                                                 // type, length, version, random
            p = skip8(record, p, helloEnd);                                  // session id
            p = skip16(record, p, helloEnd);                                 // cipher suites
            p = skip8(record, p, helloEnd);                                  // compression methods
            if (p < 0 || p + 2 > helloEnd) return null;
            int extEnd = Math.min(helloEnd, p + 2 + u16(record, p));
            p += 2;
            while (p + 4 <= extEnd) {
                int type = u16(record, p), len = u16(record, p + 2);
                int data = p + 4;
                if (data + len > extEnd) return null;
                if (type == 0) return nameIn(record, data, data + len);
                p = data + len;
            }
            return null;
        } catch (IndexOutOfBoundsException e) {
            return null;
        }
    }

    /** The first host name in a server name extension's list. */
    private static String nameIn(byte[] b, int p, int end) {
        if (p + 2 > end) return null;
        int listEnd = Math.min(end, p + 2 + u16(b, p));
        p += 2;
        while (p + 3 <= listEnd) {
            int kind = b[p] & 0xFF, len = u16(b, p + 1);
            int at = p + 3;
            if (at + len > listEnd) return null;
            if (kind == 0) {
                String name = new String(b, at, len, StandardCharsets.US_ASCII);
                return plainHost(name) ? name.toLowerCase(java.util.Locale.ROOT) : null;
            }
            p = at + len;
        }
        return null;
    }

    /** A name made of letters, digits, dots and hyphens, as a host name is; anything else is not taken. */
    static boolean plainHost(String name) {
        if (name.isEmpty() || name.length() > 253 || name.startsWith(".") || name.startsWith("-")) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '.' || c == '-')) return false;
        }
        return true;
    }

    private static int skip8(byte[] b, int p, int end) {
        if (p < 0 || p + 1 > end) return -1;
        int q = p + 1 + (b[p] & 0xFF);
        return q > end ? -1 : q;
    }

    private static int skip16(byte[] b, int p, int end) {
        if (p < 0 || p + 2 > end) return -1;
        int q = p + 2 + u16(b, p);
        return q > end ? -1 : q;
    }

    private static int u16(byte[] b, int p) { return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); }

    private static int u24(byte[] b, int p) { return ((b[p] & 0xFF) << 16) | ((b[p + 1] & 0xFF) << 8) | (b[p + 2] & 0xFF); }
}
