package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * Tests the numbers payload generator's count for a range wider than an int can
 * hold. The count is what the payloads tab shows and what the generator makes
 * its payloads from, so a count that wraps short leaves the attack with nothing
 * to send. Also that a decimal step lands on the numbers as typed.
 */
public final class NumbersGeneratorRangeTest {

    public void run() {
        Harness.suite("intruder numbers payload range");

        Harness.test("a range wider than an int is capped, not reported as empty", () -> {
            // 0 to 4294967295 is 4,294,967,296 payloads: the count is past
            // Integer.MAX_VALUE, and counting it in an int wrapped to a negative
            // and then to zero. The attack then refused to start with
            // "Payload position 1: The payload list is empty."
            NumbersGenerator g = numbers("0", "4294967295", "1");
            Expect.equal(g.count(), PayloadGenerator.CAP, "payload count is the generator's limit");
            // Materialised once: the suite has timing-sensitive cases, and three
            // 100,000-string lists here made them flaky on a slow runner.
            java.util.List<String> all = g.generate();
            Expect.equal(all.size(), PayloadGenerator.CAP, "the payloads are materialised");
            Expect.equal(all.get(0), "0", "the first payload");
            Expect.equal(all.get(PayloadGenerator.CAP - 1), "99999", "the last one kept");
        });

        Harness.test("a fractional step giving more than an int of payloads is capped", () -> {
            // 1,000,000 / 0.0000001 is 10,000,000,000,000 payloads.
            NumbersGenerator g = numbers("0", "1000000", "0.0000001");
            Expect.equal(g.count(), PayloadGenerator.CAP, "payload count is the generator's limit");
        });

        Harness.test("ordinary ranges count as they did", () -> {
            Expect.equal(numbers("1", "100", "1").count(), 100, "1 to 100");
            Expect.equal(numbers("0", "10", "3").count(), 4, "0, 3, 6, 9");
            Expect.equal(numbers("5", "5", "1").count(), 1, "one number");
            Expect.equal(numbers("10", "1", "1").generate().get(0), "10", "descending from the first");
            Expect.equal(numbers("1", "100", "0").count(), 0, "a step of zero has no payloads");
            Expect.equal(numbers("1", "100", "0").generate().size(), 0, "a step of zero makes none");
            Expect.equal(numbers("1", "100", "-1").count(), 100, "a negative step counts as its size");
        });

        Harness.test("a decimal step gives the decimal numbers, the last one included", () -> {
            // Stepped in doubles, 0.1 * 3 is 0.30000000000000004, and 0.3 / 0.1
            // is 2.9999999999999996 steps, so 0 to 0.3 lost the 0.3.
            Expect.equal(numbers("0", "1", "0.1").generate(), java.util.List.of(
                    "0.0", "0.1", "0.2", "0.3", "0.4", "0.5", "0.6", "0.7", "0.8", "0.9", "1.0"), "0 to 1 by 0.1");
            Expect.equal(numbers("0", "0.3", "0.1").count(), 4, "0 to 0.3 by 0.1 counts the 0.3");
            Expect.equal(numbers("0", "0.3", "0.1").generate(), java.util.List.of("0.0", "0.1", "0.2", "0.3"),
                    "0 to 0.3 by 0.1");
            Expect.equal(numbers("0.7", "0.1", "0.2").generate(), java.util.List.of("0.7", "0.5", "0.3", "0.1"),
                    "descending by 0.2");
            Expect.equal(numbers("0", "0.0003", "0.0001").generate(), java.util.List.of("0.0", "0.0001", "0.0002", "0.0003"),
                    "small steps are written out, not as 1.0E-4");
            Expect.equal(numbers("1", "2", "0.5").generate(), java.util.List.of("1.0", "1.5", "2.0"),
                    "a step a double holds exactly reads as before");
        });
    }

    private static NumbersGenerator numbers(String from, String to, String step) {
        NumbersGenerator g = new NumbersGenerator();
        field(g, "from").setText(from);
        field(g, "to").setText(to);
        field(g, "step").setText(step);
        return g;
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
