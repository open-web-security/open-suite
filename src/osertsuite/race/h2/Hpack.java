package osertsuite.race.h2;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * HPACK (RFC 7541), the header compression HTTP/2 uses.
 *
 * <p>The encoder writes every field as a literal header field without indexing
 * (section 6.2.2): one 0x00 byte, the name and the value. It never adds to the
 * dynamic table and never uses the Huffman code; both are legal HPACK and keep
 * the encoder small, which is all a request needs. The decoder is the complete
 * one a client needs for the answers it gets: the static table, a dynamic table
 * with the size updates and eviction rules of section 4, all four field
 * representations, and the Huffman code of Appendix B.
 *
 * <p>A header field is a two-element array, {@code {name, value}}, and the order
 * given to {@link Encoder#encode} is the order {@link Decoder#decode} returns.
 * Strings are treated as octets (ISO-8859-1), so a value of any byte round-trips
 * unchanged through either direction.
 *
 * <p>What it deliberately does not do: it does not check HTTP/2's rules for
 * header fields themselves (pseudo-headers first, no duplicates, no uppercase,
 * field sizes against SETTINGS_MAX_HEADER_LIST_SIZE). Those belong to the
 * connection layer that calls this codec.
 */
public final class Hpack {
    private Hpack() { }

    /** RFC 7541 Appendix A, index 1 first; an entry with no value has "". */
    private static final String[][] STATIC_TABLE = {
        {":authority", ""},
        {":method", "GET"},
        {":method", "POST"},
        {":path", "/"},
        {":path", "/index.html"},
        {":scheme", "http"},
        {":scheme", "https"},
        {":status", "200"},
        {":status", "204"},
        {":status", "206"},
        {":status", "304"},
        {":status", "400"},
        {":status", "404"},
        {":status", "500"},
        {"accept-charset", ""},
        {"accept-encoding", "gzip, deflate"},
        {"accept-language", ""},
        {"accept-ranges", ""},
        {"accept", ""},
        {"access-control-allow-origin", ""},
        {"age", ""},
        {"allow", ""},
        {"authorization", ""},
        {"cache-control", ""},
        {"content-disposition", ""},
        {"content-encoding", ""},
        {"content-language", ""},
        {"content-length", ""},
        {"content-location", ""},
        {"content-range", ""},
        {"content-type", ""},
        {"cookie", ""},
        {"date", ""},
        {"etag", ""},
        {"expect", ""},
        {"expires", ""},
        {"from", ""},
        {"host", ""},
        {"if-match", ""},
        {"if-modified-since", ""},
        {"if-none-match", ""},
        {"if-range", ""},
        {"if-unmodified-since", ""},
        {"last-modified", ""},
        {"link", ""},
        {"location", ""},
        {"max-forwards", ""},
        {"proxy-authenticate", ""},
        {"proxy-authorization", ""},
        {"range", ""},
        {"referer", ""},
        {"refresh", ""},
        {"retry-after", ""},
        {"server", ""},
        {"set-cookie", ""},
        {"strict-transport-security", ""},
        {"transfer-encoding", ""},
        {"user-agent", ""},
        {"vary", ""},
        {"via", ""},
        {"www-authenticate", ""},
    };

    /** A header list that cannot be encoded, or a block that is not valid HPACK. */
    public static final class HpackException extends Exception {
        private static final long serialVersionUID = 1L;

        public HpackException(String message) {
            super(message);
        }
    }

    /** Writes a header list as literal fields without indexing. */
    public static final class Encoder {
        /**
         * The largest dynamic table the peer allows. Nothing here is indexed, so
         * no size update is ever sent and the field is not read; it is kept so
         * that the indexing encoder this may grow into starts from the same
         * ceiling the caller declared.
         */
        private final int maxTableSize;

        public Encoder(int maxTableSize) {
            if (maxTableSize < 0) throw new IllegalArgumentException("maxTableSize < 0");
            this.maxTableSize = maxTableSize;
        }

        /**
         * The header list as one HPACK block, in order. Every field is a literal
         * header field without indexing: a 0x00 byte, the name and the value, both
         * as plain string literals.
         */
        public byte[] encode(List<String[]> headers) throws HpackException {
            if (headers == null) throw new HpackException("no header list");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (String[] field : headers) {
                if (field == null || field.length != 2) {
                    throw new HpackException("a header field is a name and a value");
                }
                String name = field[0];
                String value = field[1];
                checkName(name);
                if (value == null) throw new HpackException("null value for " + name);
                checkValue(name, value);
                out.write(0x00);                       // 0000 xxxx: literal without indexing, new name
                writeString(out, name);
                writeString(out, value);
            }
            return out.toByteArray();
        }
    }

    /** Reads header blocks, keeping the dynamic table between them. */
    public static final class Decoder {
        /** The 32 octets of overhead each entry costs (RFC 7541 section 4.1). */
        private static final int ENTRY_OVERHEAD = 32;

        /** The largest table this decoder allows; the peer may not signal more. */
        private final int maxTableSize;
        /** The ceiling the peer last signalled, at most maxTableSize. */
        private int tableMaxSize;
        /** The octets the entries take, each name and value plus the overhead. */
        private int tableSize;
        /** Newest first: an HPACK index of 62 is entry 0. */
        private final List<String[]> dynamic = new ArrayList<>();

        public Decoder(int maxTableSize) {
            if (maxTableSize < 0) throw new IllegalArgumentException("maxTableSize < 0");
            this.maxTableSize = maxTableSize;
            this.tableMaxSize = maxTableSize;
        }

        /**
         * The fields of one header block, in the order they were encoded. The
         * dynamic table carries over to the next block, as a connection needs.
         *
         * <p>A block that fails may already have changed the table as far as it
         * got; the connection is broken at that point anyway.
         */
        public List<String[]> decode(byte[] block) throws HpackException {
            if (block == null) throw new HpackException("no header block");
            List<String[]> out = new ArrayList<>();
            int[] at = {0};
            boolean fieldSeen = false;
            while (at[0] < block.length) {
                int first = block[at[0]] & 0xff;
                if ((first & 0x80) != 0) {
                    // 1xxxxxxx: indexed header field, prefix 7.
                    out.add(copy(field(readInteger(block, at, 7))));
                    fieldSeen = true;
                } else if ((first & 0x40) != 0) {
                    // 01xxxxxx: literal with incremental indexing, prefix 6.
                    int nameIndex = readInteger(block, at, 6);
                    String name = nameIndex == 0 ? readString(block, at) : field(nameIndex)[0];
                    String value = readString(block, at);
                    out.add(new String[]{name, value});
                    add(name, value);
                    fieldSeen = true;
                } else if ((first & 0x20) != 0) {
                    // 001xxxxx: dynamic table size update, prefix 5, only before fields.
                    if (fieldSeen) throw new HpackException("table size update after the first header field");
                    int size = readInteger(block, at, 5);
                    if (size > maxTableSize) {
                        throw new HpackException("table size " + size + " is above the allowed " + maxTableSize);
                    }
                    tableMaxSize = size;
                    evictTo(size);
                } else {
                    // 0000xxxx without indexing, 0001xxxx never indexed: prefix 4.
                    int nameIndex = readInteger(block, at, 4);
                    String name = nameIndex == 0 ? readString(block, at) : field(nameIndex)[0];
                    String value = readString(block, at);
                    out.add(new String[]{name, value});
                    fieldSeen = true;
                }
            }
            return out;
        }

        /** The field at an HPACK index: 1 to 61 the static table, 62 on the dynamic one. */
        private String[] field(int index) throws HpackException {
            if (index == 0) throw new HpackException("header index 0");
            if (index <= STATIC_TABLE.length) return STATIC_TABLE[index - 1];
            int i = index - STATIC_TABLE.length - 1;
            if (i >= dynamic.size()) throw new HpackException("header index " + index + " is past the table");
            return dynamic.get(i);
        }

        /** A new entry, evicting the oldest ones until it fits (RFC 7541 section 4.4). */
        private void add(String name, String value) {
            int size = name.length() + value.length() + ENTRY_OVERHEAD;
            if (size > tableMaxSize) {
                dynamic.clear();                        // an entry larger than the table empties it
                tableSize = 0;
                return;
            }
            evictTo(tableMaxSize - size);
            dynamic.add(0, new String[]{name, value});
            tableSize += size;
        }

        /** Drop the oldest entries until the table is no larger than {@code limit}. */
        private void evictTo(int limit) {
            while (tableSize > limit && !dynamic.isEmpty()) {
                String[] last = dynamic.remove(dynamic.size() - 1);
                tableSize -= last[0].length() + last[1].length() + ENTRY_OVERHEAD;
            }
        }

        /** The table's arrays are never handed out, so a caller cannot damage it. */
        private static String[] copy(String[] field) {
            return new String[]{field[0], field[1]};
        }
    }

    /**
     * RFC 7541 section 5.1: a value below the prefix's maximum fits in the
     * prefix's low bits; otherwise those bits are all ones and the rest follows
     * seven bits at a time, the high bit set on every octet but the last.
     */
    private static void writeInteger(ByteArrayOutputStream out, int mask, int prefixBits, int value) {
        int max = (1 << prefixBits) - 1;
        if (value < max) {
            out.write(mask | value);
            return;
        }
        out.write(mask | max);
        value -= max;
        while (value >= 128) {
            out.write((value & 0x7f) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    /** A string literal: no Huffman bit, the length in a 7-bit prefix, then the octets. */
    private static void writeString(ByteArrayOutputStream out, String text) {
        byte[] octets = text.getBytes(StandardCharsets.ISO_8859_1);
        writeInteger(out, 0x00, 7, octets.length);
        out.write(octets, 0, octets.length);
    }

    private static void checkName(String name) throws HpackException {
        if (name == null || name.isEmpty()) throw new HpackException("empty header name");
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c > 0xff) throw new HpackException("header name is not a byte string: " + name);
            if (c >= 'A' && c <= 'Z') throw new HpackException("header name is not lowercase: " + name);
            if (c == 0 || c == '\r' || c == '\n') {
                throw new HpackException("header name has a control character: " + name);
            }
        }
    }

    private static void checkValue(String name, String value) throws HpackException {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c > 0xff) throw new HpackException("value of " + name + " is not a byte string");
            if (c == 0 || c == '\r' || c == '\n') {
                throw new HpackException("value of " + name + " has a control character");
            }
        }
    }

    /** RFC 7541 section 5.1, reading the first byte's low bits and any continuation octets. */
    private static int readInteger(byte[] block, int[] at, int prefixBits) throws HpackException {
        if (at[0] >= block.length) throw new HpackException("truncated integer");
        int max = (1 << prefixBits) - 1;
        long value = block[at[0]++] & max;
        if (value < max) return (int) value;
        int shift = 0;
        while (true) {
            if (at[0] >= block.length) throw new HpackException("truncated integer");
            int next = block[at[0]++] & 0xff;
            value += (long) (next & 0x7f) << shift;
            if (value > Integer.MAX_VALUE) throw new HpackException("integer too large");
            if ((next & 0x80) == 0) return (int) value;
            shift += 7;
            if (shift > 28) throw new HpackException("integer too large");
        }
    }

    /** A string literal: an optional Huffman bit, the length, then that many octets. */
    private static String readString(byte[] block, int[] at) throws HpackException {
        if (at[0] >= block.length) throw new HpackException("truncated string");
        boolean huffman = (block[at[0]] & 0x80) != 0;
        int length = readInteger(block, at, 7);
        int left = block.length - at[0];
        if (length > left) {
            throw new HpackException("truncated string: " + length + " octets asked for, " + left + " left");
        }
        int from = at[0];
        at[0] += length;
        return huffman
                ? Huffman.decode(block, from, length)
                : new String(block, from, length, StandardCharsets.ISO_8859_1);
    }

    /**
     * The Huffman code of RFC 7541 Appendix B, decoded through a binary tree: one
     * node per bit of every code, the symbol at the leaf. The arrays are the
     * standard table: codes and code lengths for the octets 0 to 255 and for EOS.
     */
    private static final class Huffman {
        private static final int EOS = 256;
        private static final int[] CODES = {
            8184, 8388568, 268435426, 268435427, 268435428, 268435429, 268435430, 268435431,
            268435432, 16777194, 1073741820, 268435433, 268435434, 1073741821, 268435435, 268435436,
            268435437, 268435438, 268435439, 268435440, 268435441, 268435442, 1073741822, 268435443,
            268435444, 268435445, 268435446, 268435447, 268435448, 268435449, 268435450, 268435451,
            20, 1016, 1017, 4090, 8185, 21, 248, 2042,
            1018, 1019, 249, 2043, 250, 22, 23, 24,
            0, 1, 2, 25, 26, 27, 28, 29,
            30, 31, 92, 251, 32764, 32, 4091, 1020,
            8186, 33, 93, 94, 95, 96, 97, 98,
            99, 100, 101, 102, 103, 104, 105, 106,
            107, 108, 109, 110, 111, 112, 113, 114,
            252, 115, 253, 8187, 524272, 8188, 16380, 34,
            32765, 3, 35, 4, 36, 5, 37, 38,
            39, 6, 116, 117, 40, 41, 42, 7,
            43, 118, 44, 8, 9, 45, 119, 120,
            121, 122, 123, 32766, 2044, 16381, 8189, 268435452,
            1048550, 4194258, 1048551, 1048552, 4194259, 4194260, 4194261, 8388569,
            4194262, 8388570, 8388571, 8388572, 8388573, 8388574, 16777195, 8388575,
            16777196, 16777197, 4194263, 8388576, 16777198, 8388577, 8388578, 8388579,
            8388580, 2097116, 4194264, 8388581, 4194265, 8388582, 8388583, 16777199,
            4194266, 2097117, 1048553, 4194267, 4194268, 8388584, 8388585, 2097118,
            8388586, 4194269, 4194270, 16777200, 2097119, 4194271, 8388587, 8388588,
            2097120, 2097121, 4194272, 2097122, 8388589, 4194273, 8388590, 8388591,
            1048554, 4194274, 4194275, 4194276, 8388592, 4194277, 4194278, 8388593,
            67108832, 67108833, 1048555, 524273, 4194279, 8388594, 4194280, 33554412,
            67108834, 67108835, 67108836, 134217694, 134217695, 67108837, 16777201, 33554413,
            524274, 2097123, 67108838, 134217696, 134217697, 67108839, 134217698, 16777202,
            2097124, 2097125, 67108840, 67108841, 268435453, 134217699, 134217700, 134217701,
            1048556, 16777203, 1048557, 2097126, 4194281, 2097127, 2097128, 8388595,
            4194282, 4194283, 33554414, 33554415, 16777204, 16777205, 67108842, 8388596,
            67108843, 134217702, 67108844, 67108845, 134217703, 134217704, 134217705, 134217706,
            134217707, 268435454, 134217708, 134217709, 134217710, 134217711, 134217712, 67108846,
            1073741823
        };

        private static final byte[] LENGTHS = {
            13, 23, 28, 28, 28, 28, 28, 28,
            28, 24, 30, 28, 28, 30, 28, 28,
            28, 28, 28, 28, 28, 28, 30, 28,
            28, 28, 28, 28, 28, 28, 28, 28,
            6, 10, 10, 12, 13, 6, 8, 11,
            10, 10, 8, 11, 8, 6, 6, 6,
            5, 5, 5, 6, 6, 6, 6, 6,
            6, 6, 7, 8, 15, 6, 12, 10,
            13, 6, 7, 7, 7, 7, 7, 7,
            7, 7, 7, 7, 7, 7, 7, 7,
            7, 7, 7, 7, 7, 7, 7, 7,
            8, 7, 8, 13, 19, 13, 14, 6,
            15, 5, 6, 5, 6, 5, 6, 6,
            6, 5, 7, 7, 6, 6, 6, 5,
            6, 7, 6, 5, 5, 6, 7, 7,
            7, 7, 7, 15, 11, 14, 13, 28,
            20, 22, 20, 20, 22, 22, 22, 23,
            22, 23, 23, 23, 23, 23, 24, 23,
            24, 24, 22, 23, 24, 23, 23, 23,
            23, 21, 22, 23, 22, 23, 23, 24,
            22, 21, 20, 22, 22, 23, 23, 21,
            23, 22, 22, 24, 21, 22, 23, 23,
            21, 21, 22, 21, 23, 22, 23, 23,
            20, 22, 22, 22, 23, 22, 22, 23,
            26, 26, 20, 19, 22, 23, 22, 25,
            26, 26, 26, 27, 27, 26, 24, 25,
            19, 21, 26, 27, 27, 26, 27, 24,
            21, 21, 26, 26, 28, 27, 27, 27,
            20, 24, 20, 21, 22, 21, 21, 23,
            22, 22, 25, 25, 24, 24, 26, 23,
            26, 27, 26, 26, 27, 27, 27, 27,
            27, 28, 27, 27, 27, 27, 27, 26,
            30
        };

        /** Children for a 0 bit and a 1 bit; -1 where there is no code. */
        private static final int[] ZERO;
        private static final int[] ONE;
        /** The symbol at a leaf, -1 at an inner node. */
        private static final int[] SYMBOL;

        static {
            int bits = 0;
            for (byte length : LENGTHS) bits += length;
            ZERO = new int[1 + bits];
            ONE = new int[1 + bits];
            SYMBOL = new int[1 + bits];
            Arrays.fill(ZERO, -1);
            Arrays.fill(ONE, -1);
            Arrays.fill(SYMBOL, -1);
            int nodes = 1;
            for (int symbol = 0; symbol <= EOS; symbol++) {
                int node = 0;
                for (int bit = LENGTHS[symbol] - 1; bit >= 0; bit--) {
                    int[] child = ((CODES[symbol] >>> bit) & 1) == 0 ? ZERO : ONE;
                    if (child[node] < 0) child[node] = nodes++;
                    node = child[node];
                }
                SYMBOL[node] = symbol;
            }
        }

        private Huffman() { }

        /** The text of {@code length} Huffman-coded octets from {@code from}. */
        static String decode(byte[] data, int from, int length) throws HpackException {
            StringBuilder text = new StringBuilder(length);
            int node = 0;
            int bits = 0;
            boolean ones = true;
            for (int i = from; i < from + length; i++) {
                int octet = data[i] & 0xff;
                for (int shift = 7; shift >= 0; shift--) {
                    int bit = (octet >>> shift) & 1;
                    node = bit == 0 ? ZERO[node] : ONE[node];
                    if (node < 0) throw new HpackException("invalid Huffman code");
                    bits++;
                    ones &= bit == 1;
                    int symbol = SYMBOL[node];
                    if (symbol >= 0) {
                        if (symbol == EOS) throw new HpackException("Huffman code for EOS in a string");
                        text.append((char) symbol);
                        node = 0;
                        bits = 0;
                        ones = true;
                    }
                }
            }
            // What is left must be at most 7 one-bits: a prefix of the EOS code.
            if (node != 0 && (bits > 7 || !ones)) {
                throw new HpackException("Huffman padding is not a prefix of EOS");
            }
            return text.toString();
        }
    }
}
