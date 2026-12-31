package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A preferences node refuses a value over {@link LongValues#PIECE} characters, and stores each value
 * as text of its own. These tests run the storing of long values against a node that does both just
 * so, and that can be made to fail part way through a write, as a crash would.
 */
public final class LongValuesTest {

    /** A node that refuses a value too long or not well-formed text, as the real one does. */
    static class StrictNode implements LongValues.Node {
        final Map<String, String> map = java.util.Collections.synchronizedMap(new LinkedHashMap<>());
        private StrictNode parts, root = this;
        /** How many times the keys were listed. */
        final java.util.concurrent.atomic.AtomicInteger listed = new java.util.concurrent.atomic.AtomicInteger();
        /** Fail with an exception at this many more puts; negative for never. */
        int failAfter = -1;
        public String get(String key) { return map.get(key); }
        public void put(String key, String value) {
            synchronized (root) {
                if (root.failAfter == 0) throw new IllegalStateException("the process died here");
                if (root.failAfter > 0) root.failAfter--;
            }
            if (value.length() > LongValues.PIECE) throw new IllegalArgumentException("Value too long");
            if (key.length() > Preferences80) throw new IllegalArgumentException("Key too long");
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                boolean lone = Character.isHighSurrogate(c) ? i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))
                        : Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(value.charAt(i - 1)));
                if (lone) throw new IllegalArgumentException("a piece must be well-formed text: a lone surrogate at " + i);
            }
            map.put(key, value);
        }
        public void remove(String key) { map.remove(key); }
        public List<String> keys() { listed.incrementAndGet(); synchronized (map) { return new ArrayList<>(map.keySet()); } }
        public synchronized StrictNode parts() {
            if (parts == null) { parts = new StrictNode(); parts.root = root; }
            return parts;
        }
        /** Every key in the node and in the node of pieces. */
        int stored() { return map.size() + (parts == null ? 0 : parts.map.size()); }
        static final int Preferences80 = java.util.prefs.Preferences.MAX_KEY_LENGTH;
    }

    private static String text(int length, char c) { return String.valueOf(c).repeat(length); }

    public void run() {
        Harness.suite("long settings values");

        Harness.test("a short value, an empty one and one of exactly the limit are stored as they are", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", "short");
            Expect.equal(n.map.get("k"), "short", "stored plainly");
            LongValues.write(n, "e", "");
            Expect.equal(LongValues.read(n, "e"), "", "an empty value stays empty, not absent");
            String at = text(LongValues.PIECE, 'x');
            LongValues.write(n, "a", at);
            Expect.equal(n.map.get("a"), at, "at the limit it is still one value");
            Expect.equal(n.stored(), 3, "no pieces");
        });

        Harness.test("a value longer than the node takes comes back whole, one past the limit and far past it", () -> {
            StrictNode n = new StrictNode();
            for (int len : new int[] { LongValues.PIECE + 1, LongValues.PIECE * 2, LongValues.PIECE * 2 + 1, 25_000, 1_000_000 }) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < len; i++) sb.append((char) ('a' + i % 26));
                LongValues.write(n, "scope", sb.toString());
                Expect.equal(LongValues.read(n, "scope"), sb.toString(), "a value of " + len);
            }
        });

        Harness.test("a pair of surrogates is never cut between its halves, wherever the piece ends", () -> {
            StrictNode n = new StrictNode();
            String pair = "😀";
            for (int offset = LongValues.PIECE - 3; offset <= LongValues.PIECE + 1; offset++) {
                String v = text(offset, 'a') + pair + text(100, 'b') + pair;
                LongValues.write(n, "k", v);
                Expect.equal(LongValues.read(n, "k"), v, "a pair at " + offset);
            }
            String allPairs = pair.repeat(LongValues.PIECE);
            LongValues.write(n, "p", allPairs);
            Expect.equal(LongValues.read(n, "p"), allPairs, "nothing but pairs");
        });

        Harness.test("a shorter value written over a long one leaves no pieces behind", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", text(LongValues.PIECE * 3, 'z'));
            LongValues.write(n, "k", "now short");
            Expect.equal(LongValues.read(n, "k"), "now short", "the new value");
            Expect.equal(n.stored(), 1, "the pieces are gone: " + n.parts().map.keySet());
        });

        Harness.test("a long value written over another, longer or shorter, leaves only its own pieces", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", text(LongValues.PIECE * 4, 'a'));
            String less = text(LongValues.PIECE + 5, 'b');
            LongValues.write(n, "k", less);
            Expect.equal(LongValues.read(n, "k"), less, "the shorter");
            Expect.equal(n.stored(), 3, "the marker and two pieces: " + n.parts().map.keySet());
            String more = text(LongValues.PIECE * 5, 'c');
            LongValues.write(n, "k", more);
            Expect.equal(LongValues.read(n, "k"), more, "the longer");
            Expect.equal(n.stored(), 6, "the marker and five pieces: " + n.parts().map.keySet());
            for (int i = 0; i < 2 * LongValues.GENERATIONS + 3; i++) LongValues.write(n, "k", text(LongValues.PIECE + 1 + i % 7, 'd'));
            Expect.equal(n.stored(), 3, "after the generations have wrapped round: " + n.stored());
        });

        Harness.test("a write that dies part way leaves the value that was there whole", () -> {
            for (int dies = 0; dies < 6; dies++) {
                StrictNode n = new StrictNode();
                String old = text(LongValues.PIECE * 2 + 9, 'o');
                LongValues.write(n, "k", old);
                n.failAfter = dies;
                try { LongValues.write(n, "k", text(LongValues.PIECE * 3, 'n')); } catch (IllegalStateException expected) { /* died */ }
                n.failAfter = -1;
                String got = LongValues.read(n, "k");
                Expect.isTrue(old.equals(got) || text(LongValues.PIECE * 3, 'n').equals(got), "after dying at put " + dies + " the value is the old or the new, never a mixture");
            }
        });

        Harness.test("pieces left by a write that died are cleared by the next write", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", text(LongValues.PIECE * 2, 'a'));
            n.failAfter = 2;
            try { LongValues.write(n, "k", text(LongValues.PIECE * 4, 'b')); } catch (IllegalStateException expected) { /* died */ }
            n.failAfter = -1;
            Expect.isTrue(n.stored() > 3, "the dead write left pieces");
            LongValues.write(n, "k", text(LongValues.PIECE * 2, 'c'));
            Expect.equal(n.stored(), 3, "only the marker and two pieces remain: " + n.parts().map.keySet());
        });

        Harness.test("pieces of one key are never taken for those of a key that starts the same", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "scope", text(LongValues.PIECE * 2, 'a'));
            LongValues.write(n, "scope2", text(LongValues.PIECE * 2, 'b'));
            LongValues.write(n, "scope", "short");
            Expect.equal(LongValues.read(n, "scope2"), text(LongValues.PIECE * 2, 'b'), "the other key's value is whole");
            LongValues.erase(n, "scope");
            Expect.equal(LongValues.read(n, "scope2"), text(LongValues.PIECE * 2, 'b'), "and after the first is erased");
            Expect.equal(n.stored(), 3, "scope2 and its two pieces: " + n.parts().map.keySet());
        });

        Harness.test("erasing removes the value and every piece of it, and a value never written", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", text(LongValues.PIECE * 2, 'q'));
            LongValues.erase(n, "k");
            Expect.isTrue((n.stored() == 0), "nothing left: " + n.parts().map.keySet());
            Expect.isTrue(LongValues.read(n, "k") == null, "reads as absent");
            LongValues.erase(n, "never");
            Expect.isTrue((n.stored() == 0), "erasing what was never there changes nothing");
        });

        Harness.test("a value that looks like the marker is not mistaken for one", () -> {
            StrictNode n = new StrictNode();
            for (String odd : new String[] { LongValues.MARKER + "0:7", LongValues.MARKER, LongValues.MARKER + "garbage", LongValues.MARKER + "0:1" }) {
                LongValues.write(n, "k", odd);
                Expect.equal(LongValues.read(n, "k"), odd, "kept as written: " + odd);
            }
        });

        Harness.test("a missing piece, a damaged marker or one that names a vast number of pieces reads as absent, and is told apart", () -> {
            StrictNode n = new StrictNode();
            LongValues.write(n, "k", text(LongValues.PIECE * 2, 'w'));
            Expect.isTrue(!LongValues.damaged(n, "k"), "whole");
            String piece = n.parts().map.keySet().stream().findFirst().orElseThrow();
            n.parts().map.remove(piece);
            Expect.isTrue(LongValues.read(n, "k") == null && LongValues.damaged(n, "k"), "a missing piece");
            for (String bad : new String[] { "0:99999999", "0:0", "0:-1", "-1:2", "5000:2", "x:y", "0", "0:1:2", "" })
                { n.map.put("k", LongValues.MARKER + bad); Expect.isTrue(LongValues.read(n, "k") == null, "refused: " + bad); }
            Expect.isTrue(!LongValues.damaged(n, "nothing"), "a key not there is not damaged");
        });

        Harness.test("a value too long to ever read back is refused when written, not stored in part", () -> {
            StrictNode n = new StrictNode();
            try {
                LongValues.write(n, "k", text(LongValues.PIECE * (LongValues.MOST_PIECES + 1), 'x'));
                Expect.isTrue(false, "it should have been refused");
            } catch (IllegalArgumentException expected) { /* refused */ }
            Expect.isTrue((n.stored() == 0), "nothing was stored: " + n.stored());
        });

        Harness.test("a setting whose key looks like a piece's, or is as long as a key may be, is an ordinary setting and has long values too", () -> {
            StrictNode n = new StrictNode();
            String longKey = "k".repeat(java.util.prefs.Preferences.MAX_KEY_LENGTH);
            for (String key : new String[] { "foo#part1.2", "foo#part0.0", longKey, "", "a.b.c" }) {
                LongValues.write(n, key, "short");
                Expect.equal(LongValues.read(n, key), "short", "short under " + key.length() + ":" + key);
                String big = text(LongValues.PIECE * 2, 'v');
                LongValues.write(n, key, big);
                Expect.equal(LongValues.read(n, key), big, "long under " + key.length() + ":" + key);
            }
            Expect.equal(n.map.keySet().size(), 5, "the settings are the five keys and no piece among them: " + n.map.keySet());
            LongValues.write(n, "foo", text(LongValues.PIECE * 2, 'w'));
            LongValues.write(n, "foo", "x");
            Expect.equal(LongValues.read(n, "foo#part1.2"), text(LongValues.PIECE * 2, 'v'), "a key that looks like foo's piece is not swept with foo");
        });

        Harness.test("generations wrap round and the value is whole at every turn", () -> {
            StrictNode n = new StrictNode();
            for (int i = 0; i < LongValues.GENERATIONS + 5; i++) {
                String v = text(LongValues.PIECE + 1, (char) ('a' + i % 26));
                LongValues.write(n, "k", v);
                Expect.equal(LongValues.read(n, "k"), v, "write " + i);
            }
            Expect.equal(n.stored(), 3, "one marker and two pieces: " + n.stored());
        });

        Harness.test("short values cost no scan of the node, so loading hundreds of settings is not slow", () -> {
            StrictNode n = new StrictNode();
            for (int i = 0; i < 500; i++) LongValues.write(n, "key" + i, "value" + i);
            for (int i = 0; i < 500; i++) LongValues.write(n, "key" + i, "again" + i);
            Expect.equal(n.parts().listed.get() + n.listed.get(), 0, "keys listed");
            LongValues.write(n, "key1", text(LongValues.PIECE * 2, 'a'));
            LongValues.write(n, "key1", "short again");
            Expect.isTrue(n.parts().listed.get() >= 1, "a value that was in pieces is cleaned up");
        });

        Harness.test("a node that cannot list its keys does not stop a value being stored", () -> {
            StrictNode n = new StrictNode() {
                @Override public List<String> keys() { throw new IllegalStateException("the store is gone"); }
                @Override public synchronized StrictNode parts() { return new StrictNode() { @Override public List<String> keys() { throw new IllegalStateException("gone"); } }; }
            };
            LongValues.write(n, "k", "plain");
            LongValues.erase(n, "k");
            Expect.isTrue(LongValues.read(n, "k") == null, "erased although the keys could not be listed");
        });

        Harness.test("writers at once never leave a value that is a mixture, and a reader never sees one", () -> {
            StrictNode n = new StrictNode();
            String[] values = { text(LongValues.PIECE * 3, 'A'), text(LongValues.PIECE * 2 + 7, 'B'), text(LongValues.PIECE + 3, 'C') };
            java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicInteger mixed = new java.util.concurrent.atomic.AtomicInteger();
            LongValues.write(n, "k", values[0]);
            Thread reader = new Thread(() -> {
                while (!stop.get()) {
                    String got = LongValues.read(n, "k");
                    if (got != null && !(got.equals(values[0]) || got.equals(values[1]) || got.equals(values[2]))) mixed.incrementAndGet();
                }
            });
            reader.start();
            Thread[] writers = new Thread[3];
            for (int w = 0; w < writers.length; w++) {
                final int mine = w;
                writers[w] = new Thread(() -> { for (int i = 0; i < 150; i++) LongValues.write(n, "k", values[mine]); });
                writers[w].start();
            }
            try { for (Thread t : writers) t.join(); stop.set(true); reader.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            Expect.equal(mixed.get(), 0, "reads that were a mixture of two writes");
            String last = LongValues.read(n, "k");
            Expect.isTrue(last.equals(values[0]) || last.equals(values[1]) || last.equals(values[2]), "the final value is one of the written ones");
            int pieces = last.length() / LongValues.PIECE + (last.length() % LongValues.PIECE == 0 ? 0 : 1);
            Expect.equal(n.stored(), 1 + pieces, "and nothing else is left: " + n.stored());
        });
    }
}
