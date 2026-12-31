package osertsuite.intruder;

import osertsuite.core.Bytes;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * A value cut into blocks of equal size, with a partial block left over at the end, and the means to write
 * it out again with its blocks in another order. The value is read as it is (one byte to a character, as
 * everywhere in the suite) or as ASCII hex, and is written out the same way; hex digits come out lower case.
 */
final class BlockValue {

    private final byte[] data;
    private final int size;
    private final boolean hex;
    private int[] ids;

    private BlockValue(byte[] data, int size, boolean hex) { this.data = data; this.size = size; this.hex = hex; }

    /** Whether a value read as it is can be: every character fits one byte, as the suite reads bytes. */
    static boolean oneBytePerChar(String value) { return value.chars().allMatch(c -> c <= 0xFF); }

    /**
     * The value in blocks of {@code size} bytes, or null when the size is below 1, {@code hex} is set and the value is not an even
     * run of hex digits, or it is not hex and has a character that does not fit one byte.
     */
    static BlockValue of(String value, boolean hex, int size) {
        if (size < 1 || (!hex && !oneBytePerChar(value))) return null;
        byte[] data;
        if (hex) {
            try { data = HexFormat.of().parseHex(value); }
            catch (IllegalArgumentException notHex) { return null; }   // odd length or a digit that is not hex: no value to work on
        } else {
            data = Bytes.bytes(value);
        }
        return new BlockValue(data, size, hex);
    }

    /** How many whole blocks there are. */
    int count() { return data.length / size; }

    /** How many characters the value takes when written out. */
    long chars() { return hex ? 2L * data.length : data.length; }

    /** Whether every whole block is the same as the first, which no rearranging changes. */
    boolean allEqual() {
        for (int i = 1; i < count(); i++)
            if (!Arrays.equals(data, 0, size, data, i * size, (i + 1) * size)) return false;
        return true;
    }

    /** For each block, the number of the first block equal to it, counted in order of first appearance: equal blocks have equal numbers. */
    int[] ids() {
        if (ids == null) {
            Map<ByteBuffer, Integer> seen = new HashMap<>();
            int[] out = new int[count()];
            for (int i = 0; i < out.length; i++) {
                ByteBuffer block = ByteBuffer.wrap(data, i * size, size);       // compared by content, without a copy
                Integer known = seen.get(block);
                if (known == null) { known = seen.size(); seen.put(block, known); }
                out[i] = known;
            }
            ids = out;
        }
        return ids;
    }

    /** The value with blocks {@code i} and {@code j} exchanged. */
    String swapped(int i, int j) {
        byte[] out = data.clone();
        System.arraycopy(data, j * size, out, i * size, size);
        System.arraycopy(data, i * size, out, j * size, size);
        return write(out);
    }

    /** The value with block {@code order[k]} in place of block {@code k}, for every block. */
    String arranged(int[] order) {
        byte[] out = data.clone();
        for (int k = 0; k < order.length; k++) System.arraycopy(data, order[k] * size, out, k * size, size);
        return write(out);
    }

    private String write(byte[] bytes) { return hex ? HexFormat.of().formatHex(bytes) : Bytes.str(bytes); }
}
