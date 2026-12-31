package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

/**
 * A finding raised by a custom scan check carries the check's name, which is
 * part of what makes two findings the same: a check never merges into a
 * built-in alert or into another check that happens to use the same title.
 */
public final class IssueCheckTest {

    private static final HttpService SVC = new HttpService("example.com", 443, true);

    private static Issue finding(String title, String check) {
        Issue i = Issue.builder(title).medium().firm().service(SVC).path("/a").detail("detail").check(check).build();
        i.setSource("Scan 1");
        return i;
    }

    public void run() {
        Harness.suite("issue check");

        Harness.test("a finding without a check keeps the key it always had", () -> {
            Expect.isNull(finding("T", null).check(), "no check");
            Expect.equal(finding("T", null).dedupeKey(), "T https://example.com:443 /a", "the key as before");
        });

        Harness.test("two checks, or a check and a built-in alert, with one title are different findings", () -> {
            SuiteContext ctx = new SuiteContext();
            Expect.isTrue(ctx.addIssue(finding("Debug header", null)), "built-in");
            Expect.isTrue(ctx.addIssue(finding("Debug header", "check A")), "check A is its own issue");
            Expect.isTrue(ctx.addIssue(finding("Debug header", "check B")), "check B is its own issue");
            Expect.equal(ctx.issues().size(), 3, "three issues");
        });

        Harness.test("the same check finding the same thing again keeps one issue and records the place", () -> {
            SuiteContext ctx = new SuiteContext();
            Issue first = Issue.builder("Debug header").medium().firm().service(SVC).path("/a").detail("detail").dedupe(Issue.Dedupe.SITE).check("check A").build();
            first.setSource("Scan 1");
            Issue again = Issue.builder("Debug header").medium().firm().service(SVC).path("/b").detail("newer detail").dedupe(Issue.Dedupe.SITE).check("check A").build();
            again.setSource("Scan 2");
            Expect.isTrue(ctx.addIssue(first), "new");
            Expect.isFalse(ctx.addIssue(again), "the same finding");
            Expect.equal(ctx.issues().size(), 1, "one issue");
            Expect.equal(ctx.issues().get(0).locationCount(), 2, "both places");
            Expect.equal(ctx.issues().get(0).detail(), "detail", "the first one is kept");
        });

        Harness.test("the check name survives saving and loading", () -> {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (ObjectOutputStream o = new ObjectOutputStream(out)) { o.writeObject(finding("T", "Leaked key")); }
                try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(out.toByteArray()))) {
                    Expect.equal(((Issue) in.readObject()).check(), "Leaked key", "check");
                }
            } catch (java.io.IOException | ClassNotFoundException e) { throw new AssertionError(e); }
        });

        Harness.test("the advisory says which check raised a finding, and only then", () -> {
            Expect.isTrue(osertsuite.ui.Advisory.render(finding("T", "Leaked <key>")).contains("Raised by"), "a row");
            Expect.isTrue(osertsuite.ui.Advisory.render(finding("T", "Leaked <key>")).contains("custom check Leaked &lt;key&gt;"), "escaped name");
            Expect.isFalse(osertsuite.ui.Advisory.render(finding("T", null)).contains("Raised by"), "no row for a built-in finding");
        });
    }
}
