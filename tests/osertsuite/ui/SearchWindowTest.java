package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** The Search window's negative search. */
public final class SearchWindowTest {

    public void run() {
        Harness.suite("search window");

        Harness.test("a negative search keeps what the term is not in", () -> {
            Expect.isTrue(SearchWindow.wanted(true, false), "found, ordinary search");
            Expect.isFalse(SearchWindow.wanted(false, false), "not found, ordinary search");
            Expect.isFalse(SearchWindow.wanted(true, true), "found, negative search");
            Expect.isTrue(SearchWindow.wanted(false, true), "not found, negative search");
        });

        Harness.test("a regex that recurses too deep counts as not found instead of throwing", () -> {
            // (.|\n)* recurses once per character in java.util.regex; the
            // search runs on the event thread over every history item.
            osertsuite.core.GuardedPattern p = osertsuite.core.GuardedPattern.compile("(.|\\n)*z", 0);
            Expect.isFalse(p.find("a".repeat(200_000)), "no match, no throw");
            Expect.isTrue(p.find("aaz"), "an ordinary match still found, one text that overflowed does not end the pattern");
        });

        Harness.test("a backtracking regex is cut off instead of holding the search", () -> {
            osertsuite.core.GuardedPattern p = osertsuite.core.GuardedPattern.compile("(.*)*b", 0, 200);
            boolean[] finished = new boolean[1];
            boolean[] result = new boolean[1];
            Thread t = new Thread(() -> {
                result[0] = p.find("a".repeat(50_000));
                finished[0] = true;
            });
            t.setDaemon(true);
            t.start();
            try { t.join(5000); } catch (InterruptedException e) { throw new RuntimeException(e); }
            Expect.isTrue(finished[0], "find() returned within 5 s");
            Expect.isFalse(result[0], "a timed-out match counts as not found");
        });
    }
}
