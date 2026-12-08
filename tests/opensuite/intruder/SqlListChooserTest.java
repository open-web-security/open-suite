package opensuite.intruder;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/** The "Add from list" chooser offers the SQL injection lists, with or without a folder of the user's own. */
public final class SqlListChooserTest {

    private static List<String> names(List<SimpleListGenerator.Choice> cs) {
        return cs.stream().map(SimpleListGenerator.Choice::name).toList();
    }

    private static SimpleListGenerator.Choice named(List<SimpleListGenerator.Choice> cs, String start) {
        return cs.stream().filter(c -> c.name().startsWith(start)).findFirst().orElseThrow();
    }

    public void run() {
        Harness.suite("sql injection list chooser");

        Harness.test("the built-in lists come first, then a header, then the SQL injection lists", () -> {
            List<SimpleListGenerator.Choice> cs = SimpleListGenerator.choices(null);
            List<String> n = names(cs);
            Expect.equal(n.get(0), "Add from list...", "the first row");
            Expect.isTrue(n.contains("HTTP methods"), "a built-in list");
            int header = n.indexOf(SimpleListGenerator.SQL_HEADER);
            Expect.isTrue(header > n.indexOf("User agents"), "the header follows the built-in lists");
            Expect.equal(n.size() - header - 1, 7, "seven SQL injection lists follow");
            Expect.isTrue(n.get(header + 1).startsWith("SQL injection for any database"), "the first of them: " + n.get(header + 1));
            Expect.isNull(cs.get(0).items(), "the first row adds nothing");
            Expect.isNull(cs.get(header).items(), "the header adds nothing");
        });

        Harness.test("with a folder of the user's own lists, the SQL injection lists are still offered", () -> {
            try {
                File dir = Files.createTempDirectory("opensuite-lists").toFile();
                dir.deleteOnExit();
                File f = new File(dir, "mine.txt");
                Files.writeString(f.toPath(), "one\ntwo\n");
                f.deleteOnExit();
                List<SimpleListGenerator.Choice> cs = SimpleListGenerator.choices(dir);
                List<String> n = names(cs);
                Expect.equal(n.subList(0, 2), List.of("Add from list...", "mine"), "the first row and the user's file");
                Expect.isTrue(n.contains(SimpleListGenerator.SQL_HEADER), "the header");
                Expect.isTrue(!n.contains("HTTP methods"), "the built-ins give way to the folder, as before");
                Expect.equal(named(cs, "mine").items().get().length, 2, "the file's lines");
                Expect.equal(n.size(), 2 + 1 + 7, "first row, one file, header, seven lists");
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("choosing a SQL injection list fills the table, and choosing it again adds nothing", () -> {
            List<SimpleListGenerator.Choice> cs = SimpleListGenerator.choices(null);
            SimpleListGenerator.Choice any = named(cs, "SQL injection for any database");
            SimpleListGenerator g = new SimpleListGenerator();
            g.choose(any);
            int first = g.count();
            Expect.equal(first, any.items().get().length, "every payload of the list");
            Expect.equal(g.generate().get(0), any.items().get()[0], "in the list's order");
            g.choose(any);
            Expect.equal(g.count(), first, "no payload twice");
            g.choose(named(cs, "SQL injection for all databases"));
            Expect.isTrue(g.count() > first, "a larger list adds what is new");
        });

        Harness.test("a built-in list still adds its items", () -> {
            SimpleListGenerator g = new SimpleListGenerator();
            g.choose(named(SimpleListGenerator.choices(null), "HTTP methods"));
            Expect.equal(g.count(), 9, "nine methods");
        });
    }
}
