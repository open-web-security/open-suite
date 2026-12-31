package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** Tests the pure payload maths of the added Intruder payload types. */
public final class PayloadGeneratorsTest {

    public void run() {
        Harness.suite("intruder payload generators");

        Harness.test("custom iterator pairs every item with its separators, fastest on the right", () -> {
            List<String> out = CustomIteratorGenerator.combine(
                    List.of(List.of("a", "b"), List.of(), List.of("1", "2")),
                    List.of("@", ".", ""), 100);
            Expect.equal(out, List.of("a@1", "a@2", "b@1", "b@2"), "empty position skipped with its separator");
            Expect.isTrue(CustomIteratorGenerator.combine(List.of(List.of(), List.of()), List.of("", ""), 100).isEmpty(),
                    "nothing to iterate");
            Expect.equal(CustomIteratorGenerator.combine(List.of(List.of("x", "y", "z")), List.of(","), 2).size(), 2, "capped");
        });

        Harness.test("character blocks repeat the base string across a length range", () -> {
            List<String> out = CharacterBlocksGenerator.blocks("AB", 2, 6, 2, 100, false);
            Expect.equal(out, List.of("AB", "ABAB", "ABABAB"), "lengths 2, 4, 6");
            Expect.equal(out.get(2).length(), 6, "exact length even when not a multiple of the base");
            Expect.equal(CharacterBlocksGenerator.blocks("A", 0, 0, 1, 100, false), List.of(""), "zero length");
            Expect.isTrue(CharacterBlocksGenerator.blocks("", 1, 9, 1, 100, false).isEmpty(), "no base, no blocks");
            Expect.isTrue(CharacterBlocksGenerator.blocks("A", 9, 1, 1, 100, false).isEmpty(), "max below min");
        });

        Harness.test("character frobber raises one character's code per variant", () -> {
            Expect.equal(CharacterFrobberGenerator.frob("Abz"), List.of("Bbz", "Acz", "Ab{"), "each position in turn");
            Expect.equal(CharacterFrobberGenerator.frob("ÿ").get(0), "\u0000", "wraps within a byte");
            Expect.isTrue(CharacterFrobberGenerator.frob("").isEmpty(), "empty value");
        });

        Harness.test("bit flipper flips each selected bit of every byte", () -> {
            List<String> all = BitFlipperGenerator.flip("A", false, 0xff);
            Expect.equal(all.size(), 8, "eight bits of one byte");
            Expect.equal(all.get(0), "@", "'A' 0x41 flip bit 0 -> 0x40");
            Expect.equal(BitFlipperGenerator.flip("A", false, 0x01), List.of("@"), "only the chosen bit");
            List<String> hex = BitFlipperGenerator.flip("41", true, 0x01);
            Expect.equal(hex, List.of("40"), "hex in, hex out");
            Expect.isTrue(BitFlipperGenerator.flip("xyz", true, 0xff).isEmpty(), "invalid hex gives nothing");
        });

        Harness.test("brute forcer builds a long payload without running out of stack", () -> {
            // The payloads are made on the event thread when an attack starts, so a
            // StackOverflowError here would end the start of the attack with nothing shown.
            BruteForcerGenerator g = new BruteForcerGenerator();
            field(g, "charset").setText("a");
            field(g, "min").setText("200000");
            field(g, "max").setText("200000");
            Expect.equal(g.generate(), List.of("a".repeat(200000)), "one character set member, one payload");

            field(g, "charset").setText("ab");
            field(g, "min").setText("1");
            field(g, "max").setText("2");
            Expect.equal(g.generate(), List.of("a", "b", "aa", "ab", "ba", "bb"), "every string, shortest first");
            field(g, "min").setText("17");
            field(g, "max").setText("17");
            List<String> out = g.generate();
            Expect.equal(out.size(), PayloadGenerator.CAP, "capped at the payload limit");
            Expect.equal(out.get(1), "a".repeat(16) + "b", "rightmost character turns fastest");
        });

        Harness.test("the reported count is the number of payloads the transforming generators make", () -> {
            // Case substitution: lower-case and Propername collapse onto other
            // modes for an already-lowercase item, and generate() dedups.
            CaseSubstitutionGenerator cs = new CaseSubstitutionGenerator();
            for (String name : new String[]{"lower", "upper", "proper1", "proper2"}) {
                check(cs, name).setSelected(true);
            }
            cs.setBase(List.of("abc"));
            Expect.equal(cs.generate().size(), 3, "abc, ABC and Abc are the distinct variants");
            Expect.equal(cs.count(), cs.generate().size(), "case substitution count matches generate");

            // Character substitution: a duplicated base item makes no new variants.
            CharacterSubstitutionGenerator ch = new CharacterSubstitutionGenerator();
            ch.setBase(List.of("abc", "abc"));
            Expect.equal(ch.count(), ch.generate().size(), "character substitution count matches generate for a duplicated base");

            // Bit flipper: a literal that is not hex makes nothing in hex format,
            // however many bits are selected.
            BitFlipperGenerator bf = new BitFlipperGenerator();
            source(bf).use("xyz", true);
            Expect.equal(bf.count(), 0, "invalid hex counts nothing");
            Expect.isTrue(bf.generate().isEmpty(), "…and generates nothing, so the attack can say so");
            source(bf).use("abcd", true);
            Expect.equal(bf.count(), bf.generate().size(), "valid hex counts match generate");
        });
    }

    private static ValueSource source(Object owner) {
        try {
            java.lang.reflect.Field f = owner.getClass().getDeclaredField("source");
            f.setAccessible(true);
            return (ValueSource) f.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static javax.swing.JCheckBox check(Object owner, String name) {
        try {
            java.lang.reflect.Field f = owner.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (javax.swing.JCheckBox) f.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static javax.swing.JRadioButton radio(Object owner, String name) {
        try {
            java.lang.reflect.Field f = owner.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (javax.swing.JRadioButton) f.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static javax.swing.JTextField field(Object owner, String name) {
        try {
            java.lang.reflect.Field f = owner.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (javax.swing.JTextField) f.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
