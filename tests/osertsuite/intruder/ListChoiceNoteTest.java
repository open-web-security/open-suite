package osertsuite.intruder;

import osertsuite.intruder.sqli.SqlCatalogue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** A list that holds {base} or {domain} tells what to add before its payloads are used. */
public final class ListChoiceNoteTest {

    private static ListChoices.Choice named(String name) {
        return ListChoices.offered(null, SqlCatalogue.standard()).stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    public void run() {
        Harness.suite("list placeholder notes");

        Harness.test("a list with {domain} names the collaborator rule, one with {base} the base rule, one with neither says nothing", () -> {
            String oob = named("Fuzzing - out of band").note();
            Expect.isTrue(oob != null && oob.contains("{domain}") && oob.contains("collaborator payload") && !oob.contains("base value"), "out of band: " + oob);
            String quick = named("Fuzzing - quick").note();
            Expect.isTrue(quick != null && quick.contains("{base}") && quick.contains("base value"), "quick: " + quick);
            Expect.isNull(named("Fuzzing - XSS").note(), "XSS has no placeholder");
            Expect.isNull(named("Months").note(), "months has none");
        });

        Harness.test("both placeholders are named together", () -> {
            String note = ListChoices.placeholderNote(List.of("{base}'", "http://{domain}/"));
            Expect.isTrue(note.contains("{base} and {domain}") && note.contains("base value") && note.contains("collaborator payload"), note);
            Expect.isNull(ListChoices.placeholderNote(List.of("a", "b")), "none");
        });

        Harness.test("a list of twenty thousand is added whole, in order, and added again it adds nothing", () -> {
            ListChoices.Choice big = named("Directories - long");
            SimpleListGenerator g = new SimpleListGenerator();
            long t0 = System.nanoTime();
            g.choose(big, Integer.MAX_VALUE);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Expect.isTrue(g.count() > 20_000, "all of it: " + g.count());
            Expect.equal(g.generate().get(0), big.items().apply(Integer.MAX_VALUE)[0], "in the list's order");
            Expect.isTrue(ms < 5_000, "added in one go, not row by row: " + ms + " ms");
            int first = g.count();
            g.choose(big, Integer.MAX_VALUE);
            Expect.equal(g.count(), first, "nothing twice");
        });

        Harness.test("choosing a list with a note still adds its payloads", () -> {
            SimpleListGenerator g = new SimpleListGenerator();
            g.choose(named("Fuzzing - out of band"), Integer.MAX_VALUE);
            Expect.isTrue(g.count() > 20, "its payloads are in the table: " + g.count());
        });
    }
}
