package opensuite.core;

import java.util.prefs.Preferences;

/**
 * Keeps a value of any length in a preferences node, which takes none over
 * {@link #PIECE} characters: a longer value is cut into pieces under keys of
 * their own, and the key it was asked for holds a marker with their number.
 * Without this the node refuses a long value and the setting is lost when the
 * suite is closed, a scope or a table of rules among them.
 *
 * <p>Pure over {@link Node}, so it is tested against a node of its own.
 */
final class LongValues {
    private LongValues() {}

    /** What a preferences node takes: the longest value in characters. */
    static final int PIECE = Preferences.MAX_VALUE_LENGTH;
    /** Starts the value of a key whose text is kept in pieces; the number of pieces follows. */
    static final String MARKER = "⁠chunks:";
    /** Follows the key of a piece, and then the piece's number. */
    static final String PIECE_SUFFIX = "#part";
    /** The most pieces read back: 32 MB of text, more than any setting holds. */
    static final int MOST_PIECES = 4096;

    /** The part of a preferences node used here. */
    interface Node {
        String get(String key);
        /** @throws IllegalArgumentException for a value longer than {@link #PIECE} */
        void put(String key, String value);
        void remove(String key);
    }

    /** Store {@code value} under {@code key}, in pieces when it is long, replacing what was there. */
    static void write(Node node, String key, String value) {
        int before = piecesOf(node.get(key));
        int pieces = 0;
        if (value.length() > PIECE || value.startsWith(MARKER)) {
            pieces = Math.max(1, (value.length() + PIECE - 1) / PIECE);
            if (pieces > MOST_PIECES) throw new IllegalArgumentException("The value is longer than a setting can be.");
            for (int i = 0; i < pieces; i++)
                node.put(pieceKey(key, i), value.substring(i * PIECE, Math.min(value.length(), (i + 1) * PIECE)));
            node.put(key, MARKER + pieces);
        } else {
            node.put(key, value);
        }
        for (int i = pieces; i < before; i++) node.remove(pieceKey(key, i));
    }

    /** The value stored under {@code key}, or null when there is none or a piece of it is missing. */
    static String read(Node node, String key) {
        String stored = node.get(key);
        if (stored == null || !stored.startsWith(MARKER)) return stored;
        int pieces = piecesOf(stored);
        if (pieces <= 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pieces; i++) {
            String piece = node.get(pieceKey(key, i));
            if (piece == null) return null;
            sb.append(piece);
        }
        return sb.toString();
    }

    /** Forget {@code key} and any pieces of its value. */
    static void erase(Node node, String key) {
        int pieces = piecesOf(node.get(key));
        node.remove(key);
        for (int i = 0; i < pieces; i++) node.remove(pieceKey(key, i));
    }

    /** Whether {@code key} is that of a piece and not of a setting. */
    static boolean isPiece(String key) {
        int at = key.lastIndexOf(PIECE_SUFFIX);
        if (at <= 0 || at + PIECE_SUFFIX.length() == key.length()) return false;
        for (int i = at + PIECE_SUFFIX.length(); i < key.length(); i++)
            if (!Character.isDigit(key.charAt(i))) return false;
        return true;
    }

    private static String pieceKey(String key, int i) { return key + PIECE_SUFFIX + i; }

    /** The number of pieces a stored value announces; 0 for a plain value, -1 for a marker that is not one. */
    private static int piecesOf(String stored) {
        if (stored == null || !stored.startsWith(MARKER)) return 0;
        try {
            int n = Integer.parseInt(stored.substring(MARKER.length()));
            return n >= 1 && n <= MOST_PIECES ? n : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
