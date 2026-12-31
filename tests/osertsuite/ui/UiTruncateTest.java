package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** {@link Ui#truncate} honours the max it is given, at every size. */
public final class UiTruncateTest {

    public void run() {
        Harness.suite("ui truncate");

        Harness.test("a string within max is kept whole", () -> {
            Expect.equal(Ui.truncate("short", 60), "short", "short string");
            Expect.equal(Ui.truncate("12345", 5), "12345", "exactly max");
            Expect.equal(Ui.truncate(null, 10), "", "null");
        });

        Harness.test("a string past a small max comes back no longer than max, not throwing", () -> {
            String s = "abcdefghijklmnopqrstuvwxyz0123456789";   // 36 chars
            for (int max : new int[]{4, 10, 20, 24}) {
                String t = Ui.truncate(s, max);
                Expect.isTrue(t.length() <= max, "max " + max + " gives length " + t.length() + " (" + t + ")");
                Expect.isTrue(t.contains("..."), "max " + max + " keeps the ellipsis mark");
            }
            Expect.equal(Ui.truncate(s, 10).length(), 10, "length is exactly max when there is room for the mark");
        });

        Harness.test("the wide form keeps its head-and-tail shape", () -> {
            String s = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJ".repeat(2);
            String t = Ui.truncate(s, 60);
            Expect.equal(t.length(), 58, "the established 58-character form");
            Expect.isTrue(t.startsWith("abcdefghijklmnopqrstuvwxy..."), "the head is kept");
            Expect.isTrue(t.endsWith("uvwxyz0123456789ABCDEFGHIJ") || t.endsWith(s.substring(s.length() - 30)), "the tail is kept");
        });
    }
}
