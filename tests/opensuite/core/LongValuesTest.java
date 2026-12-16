package opensuite.core;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.HashMap;
import java.util.Map;

/**
 * A preferences node refuses a value over {@link LongValues#PIECE} characters. These tests run the
 * storing of long values against a node that refuses them just so, as the real one does.
 */
public final class LongValuesTest {

    /** A node that throws for a value too long, as {@code java.util.prefs.Preferences} does. */
    private static final class StrictNode implements LongValues.Node {
        final Map<String, String> map = new HashMap<>();
        public String get(String key) { return map.get(key); }
        public void put(String key, String value) {
            if (value.length() > LongValues.PIECE) throw new IllegalArgumentException("Value too long");
            map.put(key, value);
        }
        public void remove(String key) { map.remove(key); }
    }

    public void run() {
        Harness.suite("long settings values");

        Harness.test("a short value is stored as it is", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", "short");
            Expect.equal(n.map.get("k"), "short", "stored plainly");
            Expect.equal(LongValues.read(n, "k"), "short", "read back");
            Expect.equal(n.map.size(), 1, "one key");
        });

        Harness.test("a value longer than the node takes comes back whole", () -> {
            StrictNode n = new StrictNode();
            String v = "abcdefghij".repeat(2500);
            LongValues.write(n, "scope", v);
            Expect.equal(LongValues.read(n, "scope"), v, "the whole value");
        });

        Harness.test("a value of exactly the limit and one beyond it both survive", () -> {
            StrictNode n = new StrictNode();
            String at = "x".repeat(LongValues.PIECE), over = "y".repeat(LongValues.PIECE + 1);
            LongValues.write(n, "a", at);
            LongValues.write(n, "b", over);
            Expect.equal(LongValues.read(n, "a"), at, "at the limit");
            Expect.equal(LongValues.read(n, "b"), over, "one over");
        });

        Harness.test("a shorter value written over a long one leaves no pieces behind", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", "z".repeat(LongValues.PIECE * 3));
            LongValues.write(n, "k", "now short");
            Expect.equal(LongValues.read(n, "k"), "now short", "the new value");
            Expect.equal(n.map.size(), 1, "the pieces are gone");
        });

        Harness.test("a long value written over a longer one drops the extra pieces", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", "a".repeat(LongValues.PIECE * 4));
            String less = "b".repeat(LongValues.PIECE + 5);
            LongValues.write(n, "k", less);
            Expect.equal(LongValues.read(n, "k"), less, "the new value");
            Expect.equal(n.map.size(), 3, "the marker and two pieces");
        });

        Harness.test("erasing a long value removes its pieces", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", "q".repeat(LongValues.PIECE * 2));
            LongValues.erase(n, "k");
            Expect.isTrue(n.map.isEmpty(), "nothing left");
            Expect.isTrue(LongValues.read(n, "k") == null, "reads as absent");
        });

        Harness.test("a value that looks like the marker is not mistaken for one", () -> {
            StrictNode n = new StrictNode();
            String odd = LongValues.MARKER + "7";
            LongValues.write(n, "k", odd);
            Expect.equal(LongValues.read(n, "k"), odd, "kept as written");
        });

        Harness.test("a missing piece reads as absent, not as a cut-short value", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", "w".repeat(LongValues.PIECE * 2));
            n.map.remove("k" + LongValues.PIECE_SUFFIX + "1");
            Expect.isTrue(LongValues.read(n, "k") == null, "absent");
        });

        Harness.test("a marker that claims a vast number of pieces is refused", () -> {
            StrictNode n = new StrictNode();
            n.map.put("k", LongValues.MARKER + "99999999");
            Expect.isTrue(LongValues.read(n, "k") == null, "absent");
            n.map.put("k", LongValues.MARKER + "not a number");
            Expect.isTrue(LongValues.read(n, "k") == null, "absent when garbled");
        });

        Harness.test("pieces are told apart from settings by their key", () -> {
            Expect.isTrue(LongValues.isPiece("scope" + LongValues.PIECE_SUFFIX + "3"), "a piece");
            Expect.isTrue(!LongValues.isPiece("scope"), "a setting");
            Expect.isTrue(!LongValues.isPiece("scope" + LongValues.PIECE_SUFFIX), "no number, a setting");
        });
    }
}
