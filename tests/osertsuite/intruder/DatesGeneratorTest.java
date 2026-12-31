package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JComboBox;
import javax.swing.JTextField;

/**
 * The dates generator is counted on the event thread as fields are typed,
 * so a step the calendar cannot hold must end the range, not throw.
 */
public final class DatesGeneratorTest {

    public void run() {
        Harness.suite("intruder dates payloads");

        Harness.test("a step of two billion years counts the one date in range instead of throwing", () -> {
            DatesGenerator g = dates("2020-01-01", "2020-12-31", "2000000000", 3);
            Expect.equal(g.count(), 1, "count with a step past the last representable year");
            Expect.equal(g.generate().size(), 1, "generate agrees");
            Expect.equal(g.generate().get(0), "2020-01-01", "the from date itself");
        });

        Harness.test("a huge month step ends the range the same way", () -> {
            DatesGenerator g = dates("2020-01-01", "2020-12-31", "2000000000", 2);
            Expect.equal(g.count(), 1, "count with a huge month step");
            Expect.equal(g.generate().size(), 1, "generate with a huge month step");
        });

        Harness.test("ordinary ranges count as they did", () -> {
            // 2020 is a leap year: Jan 1 + 7-day steps lands 53 times in the year.
            DatesGenerator g = dates("2020-01-01", "2020-12-31", "7", 0);
            Expect.equal(g.count(), g.generate().size(), "count matches generate for a weekly step");
            Expect.isTrue(g.generate().size() > 50, "a year of weeks is dozens of payloads");
        });
    }

    private static DatesGenerator dates(String from, String to, String step, int unitIndex) {
        DatesGenerator g = new DatesGenerator();
        field(g, "from").setText(from);
        field(g, "to").setText(to);
        field(g, "step").setText(step);
        combo(g, "unit").setSelectedIndex(unitIndex);
        return g;
    }

    private static JTextField field(Object owner, String name) {
        try {
            java.lang.reflect.Field f = owner.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (JTextField) f.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static JComboBox<String> combo(Object owner, String name) {
        try {
            java.lang.reflect.Field f = owner.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (JComboBox<String>) f.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
