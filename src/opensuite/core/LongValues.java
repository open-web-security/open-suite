package opensuite.core;

import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

/**
 * Keeps a value of any length in a preferences node, which takes none over {@link #PIECE}
 * characters (nor a key over 80). A longer value is cut into pieces kept in a node of their own
 * under short keys, and the key it was asked for holds a marker that names the pieces. Without this
 * the node refuses a long value and the setting is lost when the suite is closed, a scope or a
 * table of rules among them.
 *
 * <p>A value is written as a new <em>generation</em> of pieces, and only then does the marker move
 * to it, so a write that is cut short leaves the value that was there whole. The pieces of earlier
 * generations are removed after, together with any left by a write that never finished. A value is
 * cut where no surrogate pair is, as each piece is stored as text on its own. Writers in this
 * process take turns; a reader that finds a piece gone because a write moved on reads again.
 * Two processes writing the same key at once are not guarded against.
 *
 * <p>A build that does not know this reads the marker as the value, as text starting with a word
 * joiner and {@code chunks:}.
 *
 * <p>Pure over {@link Node}, so it is tested against a node of its own.
 */
final class LongValues {
    private LongValues() {}

    /** What a preferences node takes: the longest value in characters. */
    static final int PIECE = Preferences.MAX_VALUE_LENGTH;
    /** Starts the value of a key whose text is kept in pieces; the generation and the number of pieces follow. */
    static final String MARKER = "\u2060chunks:";
    /** The most pieces read back: 32 MB of text, more than any setting holds. */
    static final int MOST_PIECES = 4096;
    /** The numbers a key's generations run through before they start again; no more than two are ever stored. */
    static final int GENERATIONS = 1000;
    /** Characters of a key's digest that name its pieces. */
    private static final int ID_LENGTH = 16;
    /** Writers in this process take turns, whichever node they write to. */
    private static final Object WRITING = new Object();

    /** The part of a preferences node used here. */
    interface Node {
        String get(String key);
        /** @throws IllegalArgumentException for a value longer than {@link #PIECE} */
        void put(String key, String value);
        void remove(String key);
        /** Every key in the node. */
        List<String> keys();
        /** The node the pieces are kept in, apart from the settings. */
        Node parts();
    }

    /** Which pieces a marker names. */
    private record Pieces(int generation, int count) {}

    /** Store {@code value} under {@code key}, in pieces when it is long, replacing what was there. */
    static void write(Node node, String key, String value) {
        synchronized (WRITING) {
            String stored = node.get(key);
            Pieces before = parse(stored);
            if (value.length() <= PIECE && !value.startsWith(MARKER)) {
                node.put(key, value);
                // Only a value that was in pieces has pieces to clear; the others cost no scan.
                if (isMarker(stored)) sweep(node, key, -1);
                return;
            }
            int generation = before == null ? 0 : (before.generation() + 1) % GENERATIONS;
            List<String> cut = cut(value);
            if (cut.size() > MOST_PIECES) throw new IllegalArgumentException("The value is longer than a setting can be.");
            Node parts = node.parts();
            String id = idOf(key);
            for (int i = 0; i < cut.size(); i++) parts.put(pieceKey(id, generation, i), cut.get(i));
            node.put(key, MARKER + generation + ":" + cut.size());
            sweep(node, key, generation);
        }
    }

    /** The value stored under {@code key}, or null when there is none or a piece of it is missing. */
    static String read(Node node, String key) {
        for (int attempt = 0; ; attempt++) {
            String stored = node.get(key);
            if (stored == null || !stored.startsWith(MARKER)) return stored;
            String whole = assemble(node, key, parse(stored));
            // A write that moved on has taken the pieces this marker named: the marker is read again.
            if (whole != null || attempt >= 1) return whole;
        }
    }

    private static String assemble(Node node, String key, Pieces p) {
        if (p == null) return null;
        Node parts = node.parts();
        String id = idOf(key);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < p.count(); i++) {
            String piece = parts.get(pieceKey(id, p.generation(), i));
            if (piece == null) return null;
            sb.append(piece);
        }
        return sb.toString();
    }

    /** Whether {@code key} holds a value that is kept in pieces and cannot be put together. */
    static boolean damaged(Node node, String key) {
        String stored = node.get(key);
        return stored != null && stored.startsWith(MARKER) && read(node, key) == null;
    }

    /** Forget {@code key} and any pieces of its value. */
    static void erase(Node node, String key) {
        synchronized (WRITING) {
            node.remove(key);
            sweep(node, key, -1);
        }
    }

    private static boolean isMarker(String stored) { return stored != null && stored.startsWith(MARKER); }

    /** The name the pieces of {@code key} go by: a digest of it, so no key of any length or look can be taken for a piece. */
    private static String idOf(String key) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.substring(0, ID_LENGTH);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int generationOf(String pieceKey) {
        String[] parts = pieceKey.split("\\.");
        try { return parts.length == 3 ? Integer.parseInt(parts[1]) : -1; } catch (NumberFormatException e) { return -1; }
    }

    /**
     * Remove the pieces of {@code key} that are not of generation {@code keep}; all of them for -1.
     * What cannot be removed is left for the next write: the value has been stored already.
     */
    private static void sweep(Node node, String key, int keep) {
        try {
            Node parts = node.parts();
            String prefix = idOf(key) + ".";
            for (String k : new ArrayList<>(parts.keys()))
                if (k.startsWith(prefix) && generationOf(k) != keep) parts.remove(k);
        } catch (RuntimeException e) {
            Debug.log("could not clear old pieces of the setting " + key + ": " + e);
        }
    }

    /** The value in pieces of at most {@link #PIECE} characters, none ending in half a surrogate pair. */
    static List<String> cut(String value) {
        List<String> out = new ArrayList<>();
        for (int from = 0; from < value.length(); ) {
            int to = Math.min(value.length(), from + PIECE);
            if (to < value.length() && Character.isHighSurrogate(value.charAt(to - 1))) to--;
            out.add(value.substring(from, to));
            from = to;
        }
        if (out.isEmpty()) out.add("");
        return out;
    }

    private static String pieceKey(String id, int generation, int i) { return id + "." + generation + "." + i; }

    /** The pieces a stored value names, or null for a plain value or a marker that is not one. */
    private static Pieces parse(String stored) {
        if (!isMarker(stored)) return null;
        String[] parts = stored.substring(MARKER.length()).split(":", -1);
        if (parts.length != 2) return null;
        try {
            int generation = Integer.parseInt(parts[0]), count = Integer.parseInt(parts[1]);
            return generation >= 0 && generation < GENERATIONS && count >= 1 && count <= MOST_PIECES ? new Pieces(generation, count) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
