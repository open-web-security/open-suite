package osertsuite.sequencer;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * The character transition analysis reports, for each position, the entropy of
 * the character at p+1 given the character at p: the entropy of the joint
 * distribution of the pair, less the entropy of the character at p. A
 * transition that is fully determined by the preceding character therefore
 * contributes nothing, which is what the test exists to detect.
 */
public final class CharacterTransitionTest {

    private static double[] transitions(List<String> tokens, int maxLen) {
        try {
            Method m = SequencerTool.class.getDeclaredMethod("transitionEntropies", List.class, int.class);
            m.setAccessible(true);
            return (double[]) m.invoke(null, tokens, maxLen);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void check(double actual, double expected, String what) {
        Expect.isTrue(Math.abs(actual - expected) < 1e-9,
                what + ": expected " + expected + " bits but was " + actual);
    }

    public void run() {
        Harness.suite("sequencer character transitions");

        Harness.test("a determined transition contributes no entropy", () -> {
            // "ab" and "ba" are equally likely, so the pair is 1 bit and the
            // character at position 0 is 1 bit: H(pair) - H(p) = 0.
            double[] t = transitions(List.of("ab", "ba"), 2);
            check(t[0], 0.0, "position 0");
        });

        Harness.test("independent characters contribute their full entropy", () -> {
            // All four pairs are equally likely (2 bits) and the character at
            // position 0 is one of two (1 bit): 2 - 1 = 1.
            double[] t = transitions(List.of("aa", "ab", "ba", "bb"), 2);
            check(t[0], 1.0, "position 0");
        });

        Harness.test("each later position is measured the same way", () -> {
            // "abc" and "bca": "ab"/"bc" and "bc"/"ca" are each 1 bit, and the
            // character before each transition is one of two, also 1 bit.
            double[] t = transitions(List.of("abc", "bca"), 3);
            check(t[0], 0.0, "position 0");
            check(t[1], 0.0, "position 1");
        });

        Harness.test("a large sample of determined transitions stays at zero", () -> {
            List<String> tokens = new ArrayList<>();
            for (int i = 0; i < 200; i++) tokens.add(i % 2 == 0 ? "ab" : "ba");
            double[] t = transitions(tokens, 2);
            check(t[0], 0.0, "position 0 over 200 tokens");
        });
    }
}
