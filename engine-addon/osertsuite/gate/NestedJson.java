package osertsuite.gate;

import java.util.ArrayList;
import java.util.List;

/**
 * The leaves of a JSON text, and a way to put a payload in the place of one without touching the rest of the text.
 *
 * <p>A parameter of a request can carry JSON in its value ({@code filter={"user":{"id":7}}}). The engine takes that value
 * for one string. This reads it, lists the leaves (strings, numbers, {@code true} and {@code false}; {@code null} has no
 * value to replace) with the place of each in the text, and builds the text again with one leaf replaced by a string. What
 * is not replaced stays as the request had it: its spacing, its order and its escapes.
 *
 * <p>This class knows nothing of the engine. A text that is not an object or an array, is not valid JSON, is too long or too
 * deep, or has too many leaves, has no leaves: it is a value like any other.
 */
public final class NestedJson {

    private NestedJson() {}

    /** The longest text read, in characters; a value longer than this is not searched for leaves. */
    public static final int MAX_LENGTH = 1 << 20;
    /** The deepest nesting read. */
    public static final int MAX_DEPTH = 32;
    /** The most leaves one text gives: the first ones, so that a large body is not made into thousands of points. */
    public static final int MAX_LEAVES = 50;
    /** The most values and names read in one text, leaves or not, so that the work stays small whatever the text is; a text with more has no leaves. */
    public static final int MAX_WORK = 10_000;

    /**
     * One leaf: where it is ({@code path}, as {@code user.id} or {@code items[1].name}; a name with a dot or a bracket in it is written
     * {@code ["a.b"]}), the span of its token in the text,
     * and its value as text (a string's contents with the escapes resolved; a number or a word as written).
     */
    public record Leaf(String path, int start, int end, String value, boolean string) {}

    /** The leaves of a text, in the order they are written; empty when the text has none or is not read (see the class description). */
    public static List<Leaf> leaves(String text) {
        if (text == null || text.length() > MAX_LENGTH) return List.of();
        int first = skip(text, 0);
        if (first >= text.length() || (text.charAt(first) != '{' && text.charAt(first) != '[')) return List.of();
        Reader r = new Reader(text);
        try {
            r.value(first, 0);
            if (skip(text, r.at) != text.length()) return List.of();   // something after the end of it
        } catch (IllegalArgumentException e) {
            return List.of();
        }
        return r.leaves;
    }

    /** The text with the leaf's token replaced by the payload as a JSON string. */
    public static String put(String text, Leaf leaf, String payload) {
        return text.substring(0, leaf.start()) + quote(payload) + text.substring(leaf.end());
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /** A string as a JSON string literal. */
    static String quote(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> { if (c < 0x20) b.append("\\u00").append(HEX[c >> 4]).append(HEX[c & 15]); else b.append(c); }
            }
        }
        return b.append('"').toString();
    }

    private static int skip(String t, int i) {
        while (i < t.length() && (t.charAt(i) == ' ' || t.charAt(i) == '\t' || t.charAt(i) == '\n' || t.charAt(i) == '\r')) i++;
        return i;
    }

    /** A reader that notes the leaves; it throws {@link IllegalArgumentException} at anything that is not JSON. */
    private static final class Reader {
        final String t;
        final List<Leaf> leaves = new ArrayList<>();
        /** The places from the top to the value being read: a name or an array position, as they are written in a path. */
        final List<String> trail = new ArrayList<>();
        int at, work;

        Reader(String t) { this.t = t; }

        void value(int i, int depth) {
            if (++work > MAX_WORK) throw new IllegalArgumentException("too much to read");
            if (depth > MAX_DEPTH) throw new IllegalArgumentException("too deep");
            i = skip(t, i);
            if (i >= t.length()) throw new IllegalArgumentException("ends early");
            char c = t.charAt(i);
            if (c == '{') object(i, depth);
            else if (c == '[') array(i, depth);
            else if (c == '"') { StringBuilder s = new StringBuilder(); int end = string(i, s); leaf(i, end, s.toString(), true); }
            else if (word(i, "true")) leaf(i, i + 4, "true", false);
            else if (word(i, "false")) leaf(i, i + 5, "false", false);
            else if (word(i, "null")) at = i + 4;
            else { int end = number(i); leaf(i, end, t.substring(i, end), false); }
        }

        void leaf(int start, int end, String value, boolean string) {
            if (leaves.size() < MAX_LEAVES) leaves.add(new Leaf(path(), start, end, value, string));
            at = end;
        }

        /** The path of the value being read, built only for a leaf that is kept. */
        String path() {
            StringBuilder b = new StringBuilder();
            for (String step : trail) {
                if (step.startsWith("[")) b.append(step);   // a position, or a name written in brackets: no dot before it
                else b.append(b.length() == 0 ? "" : ".").append(step);
            }
            return b.toString();
        }

        void object(int i, int depth) {
            i = skip(t, i + 1);
            if (i < t.length() && t.charAt(i) == '}') { at = i + 1; return; }
            while (true) {
                i = skip(t, i);
                if (i >= t.length() || t.charAt(i) != '"') throw new IllegalArgumentException("a name is expected");
                StringBuilder key = new StringBuilder();
                i = skip(t, string(i, key));
                if (i >= t.length() || t.charAt(i) != ':') throw new IllegalArgumentException("a colon is expected");
                trail.add(step(key.toString()));
                value(i + 1, depth + 1);
                trail.remove(trail.size() - 1);
                i = skip(t, at);
                if (i < t.length() && t.charAt(i) == ',') { i++; continue; }
                if (i < t.length() && t.charAt(i) == '}') { at = i + 1; return; }
                throw new IllegalArgumentException("a comma or the end is expected");
            }
        }

        void array(int i, int depth) {
            i = skip(t, i + 1);
            if (i < t.length() && t.charAt(i) == ']') { at = i + 1; return; }
            for (int n = 0; ; n++) {
                trail.add("[" + n + "]");
                value(i, depth + 1);
                trail.remove(trail.size() - 1);
                i = skip(t, at);
                if (i < t.length() && t.charAt(i) == ',') { i++; continue; }
                if (i < t.length() && t.charAt(i) == ']') { at = i + 1; return; }
                throw new IllegalArgumentException("a comma or the end is expected");
            }
        }

        /** Reads the string that starts at {@code i}, adds its contents to {@code out}, and gives the position after it. */
        int string(int i, StringBuilder out) {
            for (i++; i < t.length(); i++) {
                char c = t.charAt(i);
                if (c == '"') return i + 1;
                if (c < 0x20) throw new IllegalArgumentException("a control character in a string");
                if (c != '\\') { out.append(c); continue; }
                if (++i >= t.length()) break;
                char e = t.charAt(i);
                switch (e) {
                    case '"', '\\', '/' -> out.append(e);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (i + 4 >= t.length()) throw new IllegalArgumentException("a short escape");
                        int code = 0;
                        for (int k = i + 1; k <= i + 4; k++) {
                            int d = Character.digit(t.charAt(k), 16);
                            if (d < 0 || t.charAt(k) > 'f') throw new IllegalArgumentException("a bad escape");
                            code = code * 16 + d;
                        }
                        out.append((char) code);
                        i += 4;
                    }
                    default -> throw new IllegalArgumentException("a bad escape");
                }
            }
            throw new IllegalArgumentException("a string is not closed");
        }

        /** A name as a step of a path: as it is, unless it has a dot or a bracket in it or is empty, which would read as another path. */
        static String step(String key) {
            return key.isEmpty() || key.indexOf('.') >= 0 || key.indexOf('[') >= 0 || key.indexOf(']') >= 0 ? "[" + quote(key) + "]" : key;
        }

        static boolean digit(char c) { return c >= '0' && c <= '9'; }

        boolean word(int i, String w) { return t.startsWith(w, i); }

        int number(int i) {
            int j = i;
            if (j < t.length() && t.charAt(j) == '-') j++;
            int digits = j;
            while (j < t.length() && digit(t.charAt(j))) j++;
            if (j == digits) throw new IllegalArgumentException("a value is expected");
            if (t.charAt(digits) == '0' && j - digits > 1) throw new IllegalArgumentException("a leading zero");
            if (j < t.length() && t.charAt(j) == '.') {
                int frac = ++j;
                while (j < t.length() && digit(t.charAt(j))) j++;
                if (j == frac) throw new IllegalArgumentException("digits are expected");
            }
            if (j < t.length() && (t.charAt(j) == 'e' || t.charAt(j) == 'E')) {
                j++;
                if (j < t.length() && (t.charAt(j) == '+' || t.charAt(j) == '-')) j++;
                int exp = j;
                while (j < t.length() && digit(t.charAt(j))) j++;
                if (j == exp) throw new IllegalArgumentException("digits are expected");
            }
            return j;
        }
    }
}
