package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** The ECB block shuffler payload type: which blocks move, what stays, what it refuses, and the limits on memory. */
public final class EcbBlockShufflerTest {

    private static final Rearrangement SWAP = new SwapBlocks();
    private static final Rearrangement ALL = new AllBlockOrders();

    private static List<String> make(Rearrangement way, String value, boolean hex, int size, int cap) {
        BlockValue v = BlockValue.of(value, hex, size);
        PayloadCollector out = new PayloadCollector(cap, EcbBlockShufflerGenerator.MAX_PAYLOAD_CHARS);
        if (v != null) way.make(v, out);
        return out.payloads();
    }

    private static List<String> swaps(String v, boolean hex, int size) { return make(SWAP, v, hex, size, 100_000); }
    private static List<String> all(String v, int size) { return make(ALL, v, false, size, 100_000); }

    public void run() {
        Harness.suite("intruder ECB block shuffler");

        Harness.test("swapping pairs makes one value per pair of different blocks, lower block first", () -> {
            Expect.equal(swaps("AAAABBBBCCCC", false, 4), List.of("BBBBAAAACCCC", "CCCCBBBBAAAA", "AAAACCCCBBBB"), "three blocks, three pairs");
            Expect.equal(swaps("AAAABBBBAAAA", false, 4), List.of("BBBBAAAAAAAA", "AAAAAAAABBBB"), "the pair of equal blocks changes nothing");
            Expect.isTrue(swaps("AAAAAAAA", false, 4).isEmpty(), "all blocks equal: nothing to rearrange");
            // blocks a, a, b, a: each a is swapped with the b only, and in the order of the positions
            Expect.equal(swaps("AAAABBAA", false, 2), List.of("BBAAAAAA", "AABBAAAA", "AAAAAABB"), "a,a,b,a");
        });

        Harness.test("every ordering is made once, never the original", () -> {
            List<String> six = all("AABBCC", 2);
            Expect.equal(six.size(), 5, "three different blocks: 3! less the original");
            Expect.equal(new java.util.HashSet<>(six).size(), 5, "none twice");
            Expect.isFalse(six.contains("AABBCC"), "never the original");
            for (String s : six) Expect.equal(sorted(s), sorted("AABBCC"), "the same letters, only moved: " + s);
            Expect.equal(all("AAAABBBB", 4), List.of("BBBBAAAA"), "two blocks");
            Expect.equal(all("AABBAA", 2), List.of("AAAABB", "BBAAAA"), "equal blocks make each distinct ordering once, in order");
            Expect.equal(all("AABBCCDD", 2).size(), 23, "four blocks: 4! less the original");
            for (String s : swaps("AABBCCDD", false, 2)) Expect.equal(sorted(s), sorted("AABBCCDD"), "a swap only moves letters: " + s);
        });

        Harness.test("a partial block at the end stays at the end, whatever the order", () -> {
            Expect.equal(swaps("AAAABBBBCC", false, 4), List.of("BBBBAAAACC"), "tail CC kept");
            for (String s : all("AABBCCD", 2)) Expect.isTrue(s.endsWith("D"), "the tail is last in " + s);
        });

        Harness.test("hex values are read and written as hex, and bad hex makes nothing", () -> {
            Expect.equal(swaps("aabbccdd", true, 1), List.of("bbaaccdd", "ccbbaadd", "ddbbccaa", "aaccbbdd", "aaddccbb", "aabbddcc"), "six pairs of the four bytes");
            Expect.equal(swaps("aabbCCdd", true, 1), swaps("aabbccdd", true, 1), "the case of the digits does not matter; digits come out lower case");
            Expect.isTrue(swaps("aabbc", true, 1).isEmpty(), "odd number of digits");
            Expect.isTrue(swaps("zzzz", true, 1).isEmpty(), "not hex");
            Expect.isTrue(swaps("", true, 1).isEmpty(), "empty hex");
        });

        Harness.test("a block size that cannot be used, or too few blocks, makes nothing", () -> {
            Expect.isTrue(swaps("AAAABBBB", false, 0).isEmpty(), "size 0");
            Expect.isTrue(swaps("AAAABBBB", false, -4).isEmpty(), "negative size");
            Expect.isTrue(swaps("AAAABBBB", false, 5).isEmpty(), "one block and a tail");
            Expect.isTrue(swaps("AAAABBBB", false, Integer.MAX_VALUE).isEmpty(), "a size larger than the value");
            Expect.isTrue(swaps("", false, 4).isEmpty(), "empty value");
            Expect.isTrue(make(SWAP, "AABB", false, 2, 0).isEmpty(), "a cap of 0");
            Expect.equal(make(SWAP, "AABBCC", false, 2, 2).size(), 2, "stops at the cap");
        });

        Harness.test("non-ASCII bytes survive the rearranging", () -> {
            Expect.equal(swaps("éèÿ\u0000", false, 2), List.of("ÿ\u0000éè"), "latin-1 bytes and a NUL");
        });

        Harness.test("what each way says it makes is what it makes", () -> {
            for (String v : new String[]{ "AABBCC", "AABBAA", "AAAA", "AABBCCDDEEFFGGHH", "AAAABBBB", "A", "" }) {
                BlockValue b = BlockValue.of(v, false, 2);
                Expect.equal(SWAP.count(b), (long) swaps(v, false, 2).size(), "pairs of " + v);
                if (b.count() <= AllBlockOrders.MAX_BLOCKS) Expect.equal(ALL.count(b), (long) all(v, 2).size(), "orderings of " + v);
            }
        });

        Harness.test("nine blocks are too many for every ordering, eight make 40,319; huge values are handled", () -> {
            Expect.isTrue(all("ABCDEFGHI", 1).isEmpty(), "nine blocks make nothing in the all-orderings mode");
            Expect.equal(all("ABCDEFGH", 1).size(), 40_319, "eight different blocks: 8! less the original");
            Expect.isTrue(ALL.problem(BlockValue.of("ABCDEFGHI", false, 1)).contains("9 blocks"), "…and the way says so");
            Expect.isTrue(swaps("x".repeat(1_600_000), false, 16).isEmpty(), "100,000 equal blocks make nothing, without comparing them pairwise");
            String oneOdd = "x".repeat(8_000 - 16) + "y".repeat(16);
            Expect.equal(swaps(oneOdd, false, 16).size(), 499, "one odd block among equal ones is swapped with each");
            Expect.equal(make(SWAP, hexBlocks(300), true, 2, 700).size(), 700, "capped at the limit asked for");
        });

        Harness.test("the payloads of one generate call share the memory limit", () -> {
            PayloadCollector out = new PayloadCollector(100, 25);
            Expect.isTrue(out.add("aaaaaaaaaa") && out.add("bbbbbbbbbb"), "two of ten characters fit");
            Expect.isTrue(out.add("cccccccccc") == false && out.full(), "the third would pass 25: refused, and it is full");
            Expect.equal(out.payloads().size(), 2, "only the two held");
            PayloadCollector twice = new PayloadCollector(100, 100);
            twice.add("same"); twice.add("same");
            Expect.equal(twice.payloads(), List.of("same"), "a payload made twice is held once");
        });

        Harness.test("the payload type counts what it generates, says why it cannot, and has no overflow", () -> {
            EcbBlockShufflerGenerator g = new EcbBlockShufflerGenerator();
            field(g, "blockSize").setText("4");
            g.setBase(List.of("AAAABBBBCCCC"));
            Expect.equal(g.count(), 3, "three pairs");
            Expect.equal(g.generate().size(), g.count(), "count matches generate");
            g.setBase(List.of("AAAABBBBCCCC", "AAAABBBBCCCC"));
            Expect.equal(g.generate().size(), 3, "the same value twice gives its results once");

            g.setBase(List.of("ABCDEFGHI"));
            field(g, "blockSize").setText("1");
            Expect.isTrue(g.problem(AttackType.SNIPER) == null, "pair swapping has no problem with nine blocks");
            ways(g)[1].setSelected(true);
            Expect.isTrue(g.problem(AttackType.SNIPER).contains("9 blocks"), "every ordering of nine blocks is refused, and says so");
            field(g, "blockSize").setText("2");
            Expect.isTrue(g.problem(AttackType.SNIPER) == null, "a larger block size brings it within the limit");
            for (String bad : new String[]{ "0", "-3", "abc", "" }) {
                field(g, "blockSize").setText(bad);
                Expect.isTrue(g.problem(AttackType.SNIPER).contains("block size"), "block size '" + bad + "' is refused");
            }

            field(g, "blockSize").setText("1");
            ways(g)[0].setSelected(true);
            g.setBase(List.of("x".repeat(6_000_000 - 1) + "y", "z".repeat(6_000_000 - 1) + "w"));
            Expect.isTrue(g.problem(AttackType.SNIPER).contains("too long"), "two values that fit alone but not together are refused");
            Expect.equal(g.count(), 0, "…and not built to be counted");
            g.setBase(List.of("x".repeat(11_000_000 - 1) + "y"));
            Expect.isTrue(g.problem(AttackType.SNIPER).contains("too long"), "a value whose results would fill the memory is refused, without comparing its blocks");
            g.setBase(List.of("x".repeat(11_000_000)));
            Expect.isTrue(g.problem(AttackType.SNIPER) == null, "…but not when all its blocks are alike and nothing would be made");
            g.setBase(List.of("x".repeat(3000) + "y"));
            field(g, "blockSize").setText("1");
            Expect.isTrue(g.problem(AttackType.SNIPER) == null, "3,001 blocks of one byte make 3,000 values of 3 KB: they fit");
            g.setBase(List.of("zz"));
            Expect.isTrue(g.problem(AttackType.SNIPER) == null, "a value with no pair to swap is no problem, it just makes nothing");

            g.setBase(List.of("aabbc"));
            source(g).use("aabbc", true);
            Expect.isTrue(g.problem(AttackType.SNIPER).contains("hex"), "a value that is not hex is refused, and says so");
            Expect.isTrue(g.generate().isEmpty(), "…and generates nothing");
            source(g).use("aabbccdd", true);
            field(g, "blockSize").setText("1");
            Expect.equal(g.generate().size(), 6, "a typed string is used instead of the base values");

            source(g).use("caf\u00e9\u20ac", false);
            Expect.isTrue(g.problem(AttackType.SNIPER).contains("more than one byte"), "a character that does not fit a byte is refused, not turned into a ?");
            Expect.equal(g.count(), 0, "…and counts nothing");
            Expect.isTrue(g.generate().isEmpty(), "…and makes nothing");
        });
    }

    private static String sorted(String s) {
        char[] c = s.toCharArray();
        java.util.Arrays.sort(c);
        return new String(c);
    }

    private static javax.swing.JTextField field(Object owner, String name) { return (javax.swing.JTextField) member(owner, name); }
    private static javax.swing.JRadioButton[] ways(Object owner) { return (javax.swing.JRadioButton[]) member(owner, "ways"); }
    private static ValueSource source(Object owner) { return (ValueSource) member(owner, "source"); }

    private static Object member(Object owner, String name) {
        try {
            java.lang.reflect.Field f = owner.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(owner);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    /** {@code n} blocks of two bytes as four hex digits, each different. */
    private static String hexBlocks(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(String.format("%04x", i));
        return sb.toString();
    }
}
