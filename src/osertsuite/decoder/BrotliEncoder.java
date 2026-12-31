package osertsuite.decoder;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Compresses bytes to the brotli format (RFC 7932).
 *
 * <p>Deliberately small: repeated runs are found with hash chains, and each
 * block of the input gets one prefix code for literals, one for commands and
 * one for distances. It does not use the format's built-in dictionary or
 * context modelling, so the output is larger than a full encoder's, and any
 * brotli decoder reads it.
 */
final class BrotliEncoder {

    private static final int WINDOW_BITS = 22;
    private static final int MAX_DISTANCE = (1 << WINDOW_BITS) - 16;
    private static final int BLOCK = 1 << 18;
    private static final int MIN_MATCH = 4;
    private static final int HASH_BITS = 16;
    private static final int MAX_CHAIN = 32;

    private static final int LITERALS = 256, COMMANDS = 704, DISTANCES = 64;

    private static final int[] INSERT_EXTRA = {
        0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 7, 8, 9, 10, 12, 14, 24 };
    private static final int[] COPY_EXTRA = {
        0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 7, 8, 9, 10, 24 };
    private static final int[] INSERT_BASE = bases(0, INSERT_EXTRA);
    private static final int[] COPY_BASE = bases(2, COPY_EXTRA);

    /** Which group of 64 command symbols holds an insert and a copy code, by their top bits. */
    private static final int[][] CELL = { { 2, 3, 6 }, { 4, 5, 8 }, { 7, 9, 10 } };

    /** The order code length code lengths are written in, and how each length is written. */
    private static final int[] LENGTH_ORDER = { 1, 2, 3, 4, 0, 5, 17, 6, 16, 7, 8, 9, 10, 11, 12, 13, 14, 15 };
    private static final int[] LENGTH_CODE = { 0, 7, 3, 2, 1, 15 };
    private static final int[] LENGTH_CODE_BITS = { 2, 4, 3, 2, 2, 4 };

    private record Command(int literalsAt, int insert, int copy, int distance) {}

    private record Code(int[] length, int[] bits) {}

    private final byte[] in;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private long pending;
    private int pendingBits;

    private final int[] head = new int[1 << HASH_BITS];
    private final int[] previous;

    private BrotliEncoder(byte[] in) {
        this.in = in;
        this.previous = new int[in.length];
        Arrays.fill(head, -1);
    }

    static byte[] encode(byte[] data) {
        return new BrotliEncoder(data).run();
    }

    private byte[] run() {
        write(((WINDOW_BITS - 17) << 1) | 1, 4);
        int lastDistance = 4;                       // the format's starting value
        for (int at = 0; at < in.length; at += BLOCK) {
            lastDistance = block(at, Math.min(in.length, at + BLOCK), lastDistance);
        }
        write(3, 2);                                // last block, and empty
        if (pendingBits > 0) out.write((int) pending);
        return out.toByteArray();
    }

    private int block(int from, int to, int lastDistance) {
        List<Command> commands = commands(from, to);

        int[] literalCount = new int[LITERALS], commandCount = new int[COMMANDS], distanceCount = new int[DISTANCES];
        int last = lastDistance;
        for (Command c : commands) {
            commandCount[symbol(c)]++;
            for (int i = 0; i < c.insert; i++) literalCount[in[c.literalsAt + i] & 0xff]++;
            if (c.distance > 0) {
                distanceCount[distanceSymbol(c.distance, last)]++;
                last = c.distance;
            }
        }

        write(0, 1);                                // not the last block
        int length = to - from - 1, nibbles = length < 1 << 16 ? 4 : 5;
        write(nibbles - 4, 2);
        write(length, nibbles * 4);
        write(0, 1);                                // compressed
        write(0, 3);                                // one block type for each of the three kinds
        write(0, 6);                                // no postfix bits, no direct distances
        write(0, 2);                                // literal context mode, unused with a single code
        write(0, 2);                                // one literal code, one distance code
        Code literal = writeCode(literalCount), command = writeCode(commandCount), distance = writeCode(distanceCount);

        last = lastDistance;
        for (Command c : commands) {
            write(command, symbol(c));
            int insert = codeOf(INSERT_BASE, c.insert), copy = codeOf(COPY_BASE, c.copy);
            write(c.insert - INSERT_BASE[insert], INSERT_EXTRA[insert]);
            write(c.copy - COPY_BASE[copy], COPY_EXTRA[copy]);
            for (int i = 0; i < c.insert; i++) write(literal, in[c.literalsAt + i] & 0xff);
            if (c.distance > 0) {
                write(distance, distanceSymbol(c.distance, last));
                if (c.distance != last) {
                    int d = c.distance + 3, bits = extraBits(c.distance);
                    write(d & ((1 << bits) - 1), bits);
                }
                last = c.distance;
            }
        }
        return last;
    }

    // ---- finding repeats ----

    private List<Command> commands(int from, int to) {
        List<Command> commands = new ArrayList<>();
        int literals = from, at = from;
        while (at < to) {
            int best = 0, distance = 0;
            if (at + MIN_MATCH <= to) {
                int candidate = head[hash(at)];
                for (int n = 0; n < MAX_CHAIN && candidate >= 0 && at - candidate <= MAX_DISTANCE; n++) {
                    int length = matching(candidate, at, to);
                    if (length > best) {
                        best = length;
                        distance = at - candidate;
                    }
                    candidate = previous[candidate];
                }
            }
            if (best >= MIN_MATCH) {
                commands.add(new Command(literals, at - literals, best, distance));
                for (int end = at + best; at < end; at++) remember(at);
                literals = at;
            } else {
                remember(at++);
            }
        }
        // What is left over: the copy is never reached, as the block ends first.
        if (literals < to) commands.add(new Command(literals, to - literals, 2, 0));
        return commands;
    }

    private void remember(int at) {
        if (at + MIN_MATCH > in.length) return;
        int h = hash(at);
        previous[at] = head[h];
        head[h] = at;
    }

    private int hash(int at) {
        int v = (in[at] & 0xff) | (in[at + 1] & 0xff) << 8 | (in[at + 2] & 0xff) << 16 | in[at + 3] << 24;
        return v * 0x9E3779B1 >>> 32 - HASH_BITS;
    }

    private int matching(int a, int b, int to) {
        int n = 0;
        while (b + n < to && in[a + n] == in[b + n]) n++;
        return n;
    }

    // ---- symbols ----

    private static int[] bases(int first, int[] extra) {
        int[] base = new int[extra.length];
        for (int i = 0; i < extra.length; i++) {
            base[i] = first;
            first += 1 << extra[i];
        }
        return base;
    }

    private static int codeOf(int[] base, int value) {
        int i = base.length - 1;
        while (base[i] > value) i--;
        return i;
    }

    private static int symbol(Command c) {
        int insert = codeOf(INSERT_BASE, c.insert), copy = codeOf(COPY_BASE, c.copy);
        return CELL[insert >> 3][copy >> 3] * 64 + ((insert & 7) << 3) + (copy & 7);
    }

    private static int extraBits(int distance) {
        return 30 - Integer.numberOfLeadingZeros(distance + 3);
    }

    private static int distanceSymbol(int distance, int last) {
        if (distance == last) return 0;
        int bits = extraBits(distance);
        return 16 + 2 * (bits - 1) + (distance + 3 >> bits & 1);
    }

    // ---- prefix codes ----

    /** Builds the prefix code for the counts and writes its description. */
    private Code writeCode(int[] count) {
        int[] used = java.util.stream.IntStream.range(0, count.length).filter(i -> count[i] > 0).toArray();
        if (used.length == 0) used = new int[] { 0 };
        int[] length = new int[count.length];
        if (used.length > 4) {
            length = lengths(count, 15);
            writeLengths(length);
        } else {
            // Up to four symbols are listed, and how many there are gives their lengths.
            int[][] shape = { { 0 }, { 1, 1 }, { 1, 2, 2 }, { 2, 2, 2, 2 } };
            write(1, 2);
            write(used.length - 1, 2);
            int symbolBits = 32 - Integer.numberOfLeadingZeros(count.length - 1);
            for (int i = 0; i < used.length; i++) {
                length[used[i]] = shape[used.length - 1][i];
                write(used[i], symbolBits);
            }
            if (used.length == 4) write(0, 1);
        }
        return new Code(length, canonical(length));
    }

    private void writeLengths(int[] length) {
        int end = length.length;
        while (length[end - 1] == 0) end--;
        // Pairs of a symbol and its extra bits. Runs of zeros are kept apart by a plain zero, as two runs in a row would multiply.
        List<int[]> items = new ArrayList<>();
        for (int i = 0; i < end; ) {
            int zeros = 0;
            while (i + zeros < end && length[i + zeros] == 0 && zeros < 10) zeros++;
            boolean afterRun = !items.isEmpty() && items.getLast()[0] == 17;
            if (zeros >= 3 && !afterRun) {
                items.add(new int[] { 17, zeros - 3 });
                i += zeros;
            } else {
                items.add(new int[] { length[i++], 0 });
            }
        }
        int[] count = new int[18];
        for (int[] item : items) count[item[0]]++;
        int[] itemLength = lengths(count, 5);
        boolean single = Arrays.stream(count).filter(c -> c > 0).count() == 1;
        if (single) for (int i = 0; i < 18; i++) if (count[i] > 0) itemLength[i] = 1;

        write(0, 2);                                // no lengths skipped
        int space = 32;
        for (int s : LENGTH_ORDER) {
            write(LENGTH_CODE[itemLength[s]], LENGTH_CODE_BITS[itemLength[s]]);
            if (itemLength[s] > 0) space -= 32 >> itemLength[s];
            if (space <= 0) break;
        }
        // A lone symbol takes no bits.
        Code code = new Code(single ? new int[18] : itemLength, canonical(itemLength));
        for (int[] item : items) {
            write(code, item[0]);
            if (item[0] == 17) write(item[1], 3);
        }
    }

    /** Huffman code lengths no longer than the limit, by evening out the counts until they fit. */
    private static int[] lengths(int[] count, int limit) {
        for (int floor = 1; ; floor *= 2) {
            int[] length = new int[count.length];
            record Node(long weight, int symbol, Node left, Node right) {}
            PriorityQueue<Node> queue = new PriorityQueue<>((a, b) ->
                    a.weight != b.weight ? Long.compare(a.weight, b.weight) : Integer.compare(a.symbol, b.symbol));
            for (int i = 0; i < count.length; i++) {
                if (count[i] > 0) queue.add(new Node(Math.max(count[i], floor), i, null, null));
            }
            int next = count.length;
            while (queue.size() > 1) {
                Node a = queue.poll(), b = queue.poll();
                queue.add(new Node(a.weight + b.weight, next++, a, b));
            }
            int longest = 0;
            List<Node> level = queue.isEmpty() ? List.of() : List.of(queue.poll());
            for (int depth = 0; !level.isEmpty(); depth++) {
                List<Node> below = new ArrayList<>();
                for (Node n : level) {
                    if (n.left == null) {
                        length[n.symbol] = depth;
                        longest = depth;
                    } else {
                        below.add(n.left);
                        below.add(n.right);
                    }
                }
                level = below;
            }
            if (longest <= limit) return length;
        }
    }

    /** The bits of each symbol, reversed because the stream is filled from its lowest bit. */
    private static int[] canonical(int[] length) {
        int[] bits = new int[length.length];
        int code = 0;
        for (int n = 1; n <= 15; n++) {
            for (int i = 0; i < length.length; i++) {
                if (length[i] == n) bits[i] = Integer.reverse(code++) >>> 32 - n;
            }
            code <<= 1;
        }
        return bits;
    }

    // ---- bits ----

    private void write(Code code, int symbol) {
        write(code.bits[symbol], code.length[symbol]);
    }

    private void write(int value, int bits) {
        if (bits == 0) return;
        pending |= (long) value << pendingBits;
        pendingBits += bits;
        while (pendingBits >= 8) {
            out.write((int) pending);
            pending >>>= 8;
            pendingBits -= 8;
        }
    }
}
