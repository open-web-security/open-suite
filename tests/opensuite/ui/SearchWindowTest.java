package opensuite.ui;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
            java.util.regex.Pattern p = java.util.regex.Pattern.compile("(.|\\n)*z");
            Expect.isFalse(SearchWindow.found(p, "a".repeat(200_000)), "no match, no throw");
            Expect.isTrue(SearchWindow.found(p, "aaz"), "an ordinary match still found");
        });
    }
}
