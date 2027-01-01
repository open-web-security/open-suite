package osertsuite.core;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

/**
 * The single-file, log-structured project store (issue #37). One file holds the
 * whole session and is written in place as traffic is recorded, so opening is a
 * seek rather than an unpack and saving is a flush rather than a repack.
 *
 * <p>Layout: an 8 byte header (magic + format version), then a sequence of
 * length-prefixed, CRC-checked records. Each record is {@code [int payloadLen]
 * [int crc32][byte type][data...]}; the offset returned by {@link #append}
 * points at the length field, and {@code payloadLen} counts the type byte and
 * the data. Record types:
 *
 * <ul>
 *   <li>{@link #BODY}: raw request or response bytes, referenced by offset from
 *       an index entry. Read back on demand through {@link #readBody}.
 *   <li>{@link #ENTRY}: one history entry's index (its metadata and the offsets
 *       of its bodies), appended as the entry is recorded so the index is
 *       durable per exchange, not only at a periodic save.
 *   <li>{@link #WS}: one WebSocket frame's index (its metadata and the offset
 *       of its payload), appended as the frame is relayed.
 *   <li>{@link #SNAPSHOT}: the small mutable session state (scope, settings,
 *       findings, tool states, tasks), appended when it changes or on save.
 *   <li>{@link #TOMBSTONE}: marks an earlier entry removed.
 * </ul>
 *
 * <p>The latest ENTRY for a given number and the latest SNAPSHOT win; superseded
 * records are dead space a compaction reclaims. {@link #open} rebuilds by
 * scanning the record headers, reading only the small index and snapshot
 * payloads and seeking over the bodies, and a torn tail from a crash mid-write
 * is detected by the framing and truncated, costing at most the last record.
 *
 * <p>Reads and the single writer use positional channel I/O, serialised by the
 * platform per record, so a detail-view read never blocks behind the writer.
 */
public final class ProjectStore implements Closeable {

    public static final byte BODY = 1;
    public static final byte ENTRY = 2;
    public static final byte SNAPSHOT = 3;
    public static final byte TOMBSTONE = 4;
    public static final byte WS = 5;
    /** A body or a snapshot stored deflated. Written when that is smaller; read back as the plain kind. */
    static final byte BODY_Z = 6;
    static final byte SNAPSHOT_Z = 7;

    // How much of the file is snapshots, and how much of that is the latest one: the rest is dead space.
    private long snapshotBytes, lastSnapshotBytes;
    private byte[] lastSnapshotHash;

    /** Bytes taken by snapshots that a later one has replaced. */
    public long deadSnapshotBytes() { synchronized (lock) { return snapshotBytes - lastSnapshotBytes; } }
    /** The size of the file as written so far. */
    public long size() { synchronized (lock) { return end; } }

    static byte[] deflate(byte[] data) {
        java.util.zip.Deflater d = new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED);
        try {
            d.setInput(data);
            d.finish();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.max(64, data.length / 3));
            byte[] buf = new byte[8192];
            while (!d.finished()) out.write(buf, 0, d.deflate(buf));
            return out.toByteArray();
        } finally { d.end(); }
    }

    static byte[] inflate(byte[] data) throws IOException {
        java.util.zip.Inflater in = new java.util.zip.Inflater();
        try {
            in.setInput(data);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(data.length * 3);
            byte[] buf = new byte[8192];
            while (!in.finished()) {
                int n = in.inflate(buf);
                if (n == 0 && (in.needsInput() || in.needsDictionary())) throw new IOException("corrupt compressed record");
                // A record never unpacks past the largest one a project may hold,
                // so a small file cannot expand until memory runs out.
                if ((long) out.size() + n > unpackLimit) throw new IOException("compressed record unpacks past its limit");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException("corrupt compressed record", e);
        } finally { in.end(); }
    }

    /**
     * Append a snapshot unless it is the same as the last one written, which
     * most are while nothing but traffic is changing. Returns whether it was written.
     */
    public boolean appendSnapshot(byte[] data) throws IOException {
        byte[] h = Digests.sha256(data);
        synchronized (lock) {
            if (lastSnapshotHash != null && java.util.Arrays.equals(h, lastSnapshotHash)) return false;
        }
        append(SNAPSHOT, data);
        synchronized (lock) { lastSnapshotHash = h; }
        return true;
    }

    private static final int MAGIC = 0x4F545231;   // "OTR1"
    private static final int VERSION = 1;
    static final int HEADER = 8;                    // magic(4) + version(4)
    static final int FRAME = 8;                     // payloadLen(4) + crc32(4)
    private static final int MAX_RECORD = 512 * 1024 * 1024;
    /** The most one compressed record unpacks to: a record's limit, or a quarter of the memory there is. */
    static volatile long unpackLimit = Math.min(MAX_RECORD, Runtime.getRuntime().maxMemory() / 4);

    private final FileChannel ch;
    private final Path path;
    private final Object lock = new Object();
    private long end;
    private volatile boolean dirty;

    private final LinkedHashMap<Long, byte[]> cache = new LinkedHashMap<>(256, 0.75f, true);
    private long cacheBytes;
    private final long cacheCap;

    /** One record seen during {@link #scan}. {@code data} is null for a body (skipped for speed). */
    public interface Visitor { void record(byte type, long offset, byte[] data); }

    /** Open a project file to look at it. Nothing is written to it, so it may be one that cannot be. */
    public static ProjectStore reading(Path path, long cacheCapBytes) throws IOException {
        FileChannel ch = FileChannel.open(path, StandardOpenOption.READ);
        try { return new ProjectStore(path, cacheCapBytes, ch); }
        catch (IOException | RuntimeException e) { ch.close(); throw e; }
    }

    private ProjectStore(Path path, long cacheCapBytes, FileChannel reading) throws IOException {
        this.cacheCap = cacheCapBytes;
        this.path = path;
        this.ch = reading;
        if (ch.size() < HEADER) throw new IOException("not an OSERT Suite project file");
        readHeader();
    }

    private void readHeader() throws IOException {
        ByteBuffer h = ByteBuffer.allocate(HEADER);
        readFully(h, 0);
        h.flip();
        if (h.getInt() != MAGIC) throw new IOException("not an OSERT Suite project file");
        h.getInt();   // version, read forward-compatibly
        end = ch.size();   // real end set by scan(); until then, append after everything
    }

    public ProjectStore(Path path, long cacheCapBytes) throws IOException {
        this.cacheCap = cacheCapBytes;
        this.path = path;
        PrivateFiles.createIfAbsent(path);   // a project holds the history, cookies and tokens: not for other accounts
        this.ch = FileChannel.open(path,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        if (ch.size() < HEADER) {
            ByteBuffer h = ByteBuffer.allocate(HEADER);
            h.putInt(MAGIC).putInt(VERSION).flip();
            writeFully(h, 0);
            end = HEADER;
            ch.force(true);
        } else {
            readHeader();
        }
    }

    /** The file this store is open on. */
    public Path path() { return path; }

    /** Whether {@code file} begins with the project-store magic. */
    public static boolean looksLikeStore(java.io.File file) {
        try (java.io.DataInputStream in = new java.io.DataInputStream(
                new java.io.BufferedInputStream(new java.io.FileInputStream(file)))) {
            return in.readInt() == MAGIC;
        } catch (IOException e) { return false; }
    }

    /** Append a record of {@code type} carrying {@code data}; return its offset. */
    public long append(byte type, byte[] data) throws IOException {
        if (data == null) data = new byte[0];
        final byte[] plain = data;
        // Bodies and snapshots are text for the most part: stored deflated when that is smaller.
        if ((type == BODY || type == SNAPSHOT) && data.length >= 256) {
            byte[] z = deflate(data);
            if (z.length < data.length * 9 / 10) { data = z; type = type == BODY ? BODY_Z : SNAPSHOT_Z; }
        }
        int plen = 1 + data.length;
        long off;
        synchronized (lock) {
            off = end;
            end += FRAME + plen;
        }
        ByteBuffer rec = ByteBuffer.allocate(FRAME + plen);
        rec.position(FRAME);
        rec.put(type).put(data);
        CRC32 c = new CRC32();
        c.update(rec.array(), FRAME, plen);
        rec.putInt(0, plen).putInt(4, (int) c.getValue());
        rec.position(0);
        writeFully(rec, off);
        dirty = true;
        if (type == BODY || type == BODY_Z) synchronized (lock) { cachePut(off, plain); }
        if (type == SNAPSHOT || type == SNAPSHOT_Z) synchronized (lock) { snapshotBytes += FRAME + plen; lastSnapshotBytes = FRAME + plen; }
        return off;
    }

    /** Read the body record at {@code off}; {@code len} is a hint, the frame is authoritative. */
    public byte[] readBody(long off, int len) throws IOException {
        if (off < 0) return new byte[0];
        synchronized (lock) {
            byte[] hit = cache.get(off);
            if (hit != null) return hit;
        }
        byte[] data = readRecord(off, BODY);
        synchronized (lock) { cachePut(off, data); }
        return data;
    }

    /** Read one record's data at {@code off}, checking its type and checksum. */
    private byte[] readRecord(long off, byte expectType) throws IOException {
        ByteBuffer f = ByteBuffer.allocate(FRAME);
        readFully(f, off);
        f.flip();
        int plen = f.getInt();
        int crc = f.getInt();
        if (plen < 1 || plen > MAX_RECORD) throw new IOException("corrupt record length at " + off);
        // The claimed length is checked against the file before room is made
        // for it, as scan() already does: a record near the end of a small
        // file claiming hundreds of megabytes must not allocate them.
        if (off + FRAME + plen > ch.size()) throw new IOException("record at " + off + " claims " + plen + " bytes past the end of the file");
        ByteBuffer p = ByteBuffer.allocate(plen);
        readFully(p, off + FRAME);
        byte[] payload = p.array();
        CRC32 c = new CRC32();
        c.update(payload, 0, plen);
        if ((int) c.getValue() != crc) throw new IOException("corrupt record (bad checksum) at " + off);
        boolean packed = payload[0] == BODY_Z || payload[0] == SNAPSHOT_Z;
        byte kind = payload[0] == BODY_Z ? BODY : payload[0] == SNAPSHOT_Z ? SNAPSHOT : payload[0];
        if (expectType != 0 && kind != expectType) {
            throw new IOException("record at " + off + " is type " + payload[0] + ", expected " + expectType);
        }
        byte[] data = new byte[plen - 1];
        System.arraycopy(payload, 1, data, 0, plen - 1);
        return packed ? inflate(data) : data;
    }

    /**
     * Walk every intact record from the start, in write order, calling {@code v}.
     * Body records are reported with null data (their payload is seeked over, not
     * read, so a large project opens quickly); other records are read and
     * checksum-verified. A damaged record in the middle (bad checksum, bad
     * compression, or a bad length) is logged and stepped over to the next
     * record that checks out, so one flipped bit costs one record, not the rest
     * of the project. Only a torn tail, with nothing intact after it, is cut off.
     * Sets the append point to the end of the intact records.
     */
    public void scan(Visitor v) throws IOException { scan(v, true); }

    /** As {@link #scan(Visitor)}; with {@code repair} false the file is never changed. */
    public void scan(Visitor v, boolean repair) throws IOException {
        long pos = HEADER;
        long size = ch.size();
        while (pos + FRAME <= size) {
            ByteBuffer f = ByteBuffer.allocate(FRAME);
            readFully(f, pos);
            f.flip();
            int plen = f.getInt();
            int crc = f.getInt();
            boolean fits = plen >= 1 && plen <= MAX_RECORD && pos + FRAME + plen <= size;
            boolean good = false;
            if (fits) {
                ByteBuffer tb = ByteBuffer.allocate(1);
                readFully(tb, pos + FRAME);
                byte type = tb.get(0);
                if (type == BODY || type == BODY_Z) {
                    if (v != null) v.record(BODY, pos, null);   // skip the payload, just note it
                    good = true;
                } else {
                    ByteBuffer p = ByteBuffer.allocate(plen);
                    readFully(p, pos + FRAME);
                    byte[] payload = p.array();
                    CRC32 c = new CRC32();
                    c.update(payload, 0, plen);
                    if ((int) c.getValue() == crc) {
                        byte[] data = new byte[plen - 1];
                        System.arraycopy(payload, 1, data, 0, plen - 1);
                        if (type == SNAPSHOT_Z) {
                            try { data = inflate(data); type = SNAPSHOT; } catch (IOException bad) { data = null; }
                        }
                        if (data != null) {
                            if (type == SNAPSHOT) synchronized (lock) { snapshotBytes += FRAME + plen; lastSnapshotBytes = FRAME + plen; }
                            if (v != null) v.record(type, pos, data);
                            good = true;
                        }
                    }
                }
            }
            if (good) { pos += FRAME + plen; continue; }

            // A damaged record. The length may be the damaged part, so the frame's own end
            // is only trusted when a record that checks out starts there.
            long next = -1;
            if (fits) {
                long after = pos + FRAME + plen;
                if (after == size || validAt(after, size)) next = after;
            }
            // A sound length that runs past the end of the file is a record cut short by a crash:
            // the torn tail, as before. Searching on from there would read the inside of that
            // record, and a body is stored as the website sent it, so a website could plant a
            // record there for the project to read as its own.
            boolean torn = plen >= 1 && plen <= MAX_RECORD && pos + FRAME + plen > size;
            if (next < 0 && !torn) next = findValid(pos + 1, size);
            if (next >= 0) {
                Debug.error("project file: skipping a damaged record at " + pos + " (" + (next - pos) + " bytes)", null);
                pos = next;
                continue;
            }
            if (fits && pos + FRAME + plen == size) {
                // A whole frame and then nothing: damaged rather than torn. Keep it instead of guessing.
                Debug.error("project file: the last record at " + pos + " is damaged; left in place", null);
                pos = size;
            }
            break;   // torn tail
        }
        synchronized (lock) { end = pos; }
        if (repair && pos < ch.size()) ch.truncate(pos);
    }

    /** Whether a whole record whose checksum matches starts at {@code q}. */
    private boolean validAt(long q, long size) throws IOException {
        if (q + FRAME + 1 > size) return false;
        ByteBuffer f = ByteBuffer.allocate(FRAME + 1);
        readFully(f, q);
        f.flip();
        int plen = f.getInt();
        int crc = f.getInt();
        byte type = f.get();
        if (type < BODY || type > SNAPSHOT_Z || plen < 1 || plen > MAX_RECORD || q + FRAME + plen > size) return false;
        // The checksum is streamed in pieces: validating a candidate found
        // while resyncing must not allocate its whole claimed payload, and
        // the claim is the damaged file's own word.
        CRC32 c = new CRC32();
        ByteBuffer piece = ByteBuffer.allocate(65536);
        long at = q + FRAME;
        int remaining = plen;
        while (remaining > 0) {
            piece.clear();
            if (remaining < piece.capacity()) piece.limit(remaining);
            readFully(piece, at);
            c.update(piece.array(), 0, piece.position());
            at += piece.position();
            remaining -= piece.position();
        }
        return (int) c.getValue() == crc;
    }

    /**
     * Whether the bytes at {@code q} look like the start of a record, by
     * header alone (no checksum). Used to screen resync candidates: a
     * genuine record is followed by another record or by the end of the
     * file, so a candidate whose claimed end lands in the middle of
     * nothing is passed over without paying for its full checksum.
     */
    private boolean headerLooksValid(long q, long size) throws IOException {
        if (q + FRAME + 1 > size) return true;   // less than one frame follows; let the checksum decide
        ByteBuffer f = ByteBuffer.allocate(FRAME + 1);
        readFully(f, q);
        f.flip();
        int plen = f.getInt();
        f.getInt();
        byte type = f.get();
        return type >= BODY && type <= SNAPSHOT_Z && plen >= 1 && plen <= MAX_RECORD && q + FRAME + plen <= size;
    }

    /** The first offset from {@code from} on where a record that checks out starts, or -1. */
    private long findValid(long from, long size) throws IOException {
        ByteBuffer w = ByteBuffer.allocate(1 << 20);
        long ws = -1;
        int wl = 0;
        for (long q = from; q + FRAME + 1 <= size; q++) {
            if (ws < 0 || q < ws || q + FRAME + 1 > ws + wl) {
                w.clear().limit((int) Math.min(w.capacity(), size - q));
                readFully(w, q);
                ws = q;
                wl = w.position();
                if (wl < FRAME + 1) return -1;
            }
            int i = (int) (q - ws);
            byte type = w.get(i + FRAME);
            if (type < BODY || type > SNAPSHOT_Z) continue;
            int plen = w.getInt(i);
            if (plen < 1 || plen > MAX_RECORD || q + FRAME + plen > size) continue;
            // Screening by the following header first keeps resync linear
            // enough to open a badly damaged file: without it, every
            // plausible-looking length in the damaged region pays a full
            // payload checksum, which is quadratic in the region's size
            // (and, before streaming, allocated that much per candidate).
            long end = q + FRAME + plen;
            if (end != size && !headerLooksValid(end, size)) continue;
            if (validAt(q, size)) return q;
        }
        return -1;
    }

    /** Flush buffered writes to disk. Called on an interval and before a save. */
    public void sync() throws IOException {
        if (dirty) { ch.force(false); dirty = false; }
    }

    private void cachePut(long off, byte[] b) {
        cache.put(off, b);
        cacheBytes += b.length;
        while (cacheBytes > cacheCap && cache.size() > 1) {
            Iterator<Map.Entry<Long, byte[]>> it = cache.entrySet().iterator();
            Map.Entry<Long, byte[]> eldest = it.next();
            it.remove();
            cacheBytes -= eldest.getValue().length;
        }
    }

    private void writeFully(ByteBuffer b, long pos) throws IOException {
        while (b.hasRemaining()) pos += ch.write(b, pos);
    }

    private void readFully(ByteBuffer b, long pos) throws IOException {
        while (b.hasRemaining()) {
            int n = ch.read(b, pos);
            if (n < 0) throw new IOException("short read at " + pos);
            pos += n;
        }
    }

    @Override public void close() throws IOException {
        synchronized (lock) {
            try { ch.force(true); } catch (IOException ignore) {}
            ch.close();
        }
    }
}
