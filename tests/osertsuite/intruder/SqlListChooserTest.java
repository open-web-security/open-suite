package osertsuite.intruder;

import osertsuite.intruder.sqli.SqlCatalogue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** The "Add from list" chooser offers the SQL injection lists, with or without a folder of the user's own. */
public final class SqlListChooserTest {

    private static List<ListChoices.Choice> choices(java.io.File customDir) {
        return ListChoices.offered(customDir, SqlCatalogue.standard());
    }

    private static List<String> names(List<ListChoices.Choice> cs) {
        return cs.stream().map(ListChoices.Choice::name).toList();
    }

    private static ListChoices.Choice named(List<ListChoices.Choice> cs, String start) {
        return cs.stream().filter(c -> c.name().startsWith(start)).findFirst().orElseThrow();
    }

    public void run() {
        Harness.suite("sql injection list chooser");

        Harness.test("the built-in lists come first, then a header, then the SQL injection lists", () -> {
            List<ListChoices.Choice> cs = choices(null);
            List<String> n = names(cs);
            Expect.equal(n.get(0), "Add from list...", "the first row");
            Expect.isTrue(n.contains("HTTP methods"), "a built-in list");
            int header = n.indexOf(ListChoices.SQL_HEADER);
            Expect.isTrue(header > n.indexOf("User agents"), "the header follows the built-in lists");
            Expect.equal(n.size() - header - 1, 7, "seven SQL injection lists follow");
            Expect.isTrue(n.get(header + 1).startsWith("SQL injection for any database"), "the first of them: " + n.get(header + 1));
            Expect.isTrue(!cs.get(0).adds(), "the first row adds nothing");
            Expect.isTrue(!cs.get(header).adds() && !cs.get(header).warns(), "the header adds nothing");
        });

        Harness.test("with a folder of the user's own lists, the SQL injection lists are still offered", () -> {
            try {
                File dir = Files.createTempDirectory("osertsuite-lists").toFile();
                dir.deleteOnExit();
                File f = new File(dir, "mine.txt");
                Files.writeString(f.toPath(), "one\ntwo\n");
                f.deleteOnExit();
                List<ListChoices.Choice> cs = choices(dir);
                List<String> n = names(cs);
                Expect.equal(n.subList(0, 2), List.of("Add from list...", "mine"), "the first row and the user's file");
                Expect.isTrue(n.contains(ListChoices.SQL_HEADER), "the header");
                Expect.isTrue(!n.contains("HTTP methods"), "the built-ins give way to the folder, as before");
                Expect.equal(named(cs, "mine").items().apply(Integer.MAX_VALUE).length, 2, "the file's lines");
                Expect.equal(n.size(), 2 + 1 + 7, "first row, one file, header, seven lists");
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("choosing a SQL injection list fills the table, and choosing it again adds nothing", () -> {
            List<ListChoices.Choice> cs = choices(null);
            ListChoices.Choice any = named(cs, "SQL injection for any database");
            SimpleListGenerator g = new SimpleListGenerator();
            g.choose(any, Integer.MAX_VALUE);
            int first = g.count();
            Expect.equal(first, any.items().apply(Integer.MAX_VALUE).length, "every payload of the list");
            Expect.equal(g.generate().get(0), any.items().apply(Integer.MAX_VALUE)[0], "in the list's order");
            g.choose(any, Integer.MAX_VALUE);
            Expect.equal(g.count(), first, "no payload twice");
            g.choose(named(cs, "SQL injection for all databases"), Integer.MAX_VALUE);
            Expect.isTrue(g.count() > first, "a larger list adds what is new");
        });

        Harness.test("a limit adds only the first payloads of a list, the most likely of a SQL injection list", () -> {
            List<ListChoices.Choice> cs = choices(null);
            SimpleListGenerator g = new SimpleListGenerator();
            g.choose(named(cs, "SQL injection for all databases"), 10);
            Expect.isTrue(g.count() >= 10 && g.count() <= 11, "ten, or eleven to keep a pair whole: " + g.count());
            Expect.equal(g.generate().get(0), named(cs, "SQL injection for all databases").items().apply(Integer.MAX_VALUE)[0], "the best first");
            SimpleListGenerator n = new SimpleListGenerator();
            n.choose(named(cs, "Numbers 0-99"), 10);
            Expect.equal(n.count(), 10, "a built-in list is cut at the limit");
            Expect.equal(n.generate().get(9), "9", "its first ten");
        });

        Harness.test("only the SQL injection lists ask for the detection note", () -> {
            for (ListChoices.Choice c : choices(null))
                Expect.equal(c.warns(), c.name().startsWith("SQL injection for"), c.name());
        });

        Harness.test("a built-in list still adds its items", () -> {
            SimpleListGenerator g = new SimpleListGenerator();
            g.choose(named(choices(null), "HTTP methods"), Integer.MAX_VALUE);
            Expect.equal(g.count(), 9, "nine methods");
        });
    }
}
