package osertsuite.intruder.sqli;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** The bundled databases and the lists made from them. */
public final class SqlCatalogueTest {

    /** Words that make a payload more than a detection: a second statement, reading data or changing it. */
    private static final Pattern FORBIDDEN = Pattern.compile(
            ";|\\bunion\\b|\\bdrop\\b|\\binsert\\b|\\bupdate\\b|\\bdelete\\b|\\bcreate\\b|\\balter\\b|\\bexec\\b|xp_|information_schema"
                    + "|load_file|outfile|@@version|\\bversion\\s*\\(|\\bsys\\.|pg_read|utl_http|\\bpassword\\b|\\buser\\s*\\(",
            Pattern.CASE_INSENSITIVE);

    public void run() {
        Harness.suite("sql injection catalogue");
        SqlCatalogue c = SqlCatalogue.standard();

        Harness.test("six databases load, with unique ids and titles", () -> {
            Expect.equal(c.databases().size(), 6, "generic and five databases");
            Set<String> ids = new HashSet<>(), titles = new HashSet<>();
            for (Dbms d : c.databases()) { ids.add(d.id()); titles.add(d.title()); }
            Expect.equal(ids.size(), 6, "ids");
            Expect.equal(titles.size(), 6, "titles");
        });

        Harness.test("every payload is a detection and nothing more", () -> {
            for (Dbms d : c.databases())
                for (Probe p : d.probes()) {
                    Expect.isTrue(!FORBIDDEN.matcher(p.text()).find(), d.id() + ": a payload goes past detection: " + p.text());
                    Expect.isTrue(p.delaySeconds() <= Probe.MAX_DELAY_SECONDS, d.id() + ": delay of " + p.text());
                    Expect.isTrue(p.text().chars().allMatch(ch -> ch < 128), d.id() + ": ASCII only: " + p.text());
                }
        });

        Harness.test("each database names itself in its errors, and has probes of its own", () -> {
            for (Dbms d : c.databases()) {
                Expect.isTrue(!d.signatures().isEmpty(), d.id() + " has error signatures");
                Expect.isTrue(!d.probes().isEmpty(), d.id() + " has probes");
            }
        });

        Harness.test("the lists run: any database, each database alphabetically, then all", () -> {
            List<SqlCatalogue.NamedList> lists = c.lists();
            Expect.equal(lists.size(), 7, "any, five, all");
            Expect.isTrue(lists.get(0).name().startsWith("SQL injection for any database"), "first: " + lists.get(0).name());
            Expect.isTrue(lists.get(6).name().startsWith("SQL injection for all databases"), "last: " + lists.get(6).name());
            List<String> middle = lists.subList(1, 6).stream().map(SqlCatalogue.NamedList::name).toList();
            Expect.equal(middle.stream().map(n -> n.toLowerCase(Locale.ROOT)).sorted().toList(),
                    middle.stream().map(n -> n.toLowerCase(Locale.ROOT)).toList(), "alphabetical");
        });

        Harness.test("the any-database list has no delays, and a database list holds the generic payloads and its own", () -> {
            SqlCatalogue.NamedList any = c.lists().get(0);
            for (String payload : any.items())
                for (Probe p : c.probesFor(payload)) Expect.isTrue(p.technique() != Technique.TIME, "a delay in the any list: " + payload);
            SqlCatalogue.NamedList mysql = c.lists().stream().filter(l -> l.name().contains("MySQL")).findFirst().orElseThrow();
            Expect.isTrue(mysql.items().containsAll(any.items()), "the generic payloads are in it");
            Expect.isTrue(mysql.items().size() > any.items().size(), "and its own besides");
        });

        Harness.test("a list runs from the most likely payload to the least", () -> {
            for (SqlCatalogue.NamedList l : c.lists()) {
                int last = 0;
                for (Probe p : l.probes()) {
                    Expect.isTrue(p.priority() >= last, l.name() + ": " + p.text() + " is out of order");
                    last = p.priority();
                }
                Expect.equal(l.probes().get(0).priority(), 1, l.name() + " starts with a priority 1 payload");
            }
        });

        Harness.test("a limit keeps the best payloads and never splits a true and false pair", () -> {
            for (SqlCatalogue.NamedList l : c.lists()) {
                List<String> all = l.items();
                Expect.equal(l.items(Integer.MAX_VALUE), all, l.name() + ": no limit gives everything");
                for (int n = 1; n <= all.size(); n++) {
                    List<String> top = l.items(n);
                    Expect.equal(top, all.subList(0, top.size()), l.name() + ": " + n + " is a prefix");
                    Expect.isTrue(top.size() >= n && top.size() <= n + 1, l.name() + ": " + n + " gave " + top.size());
                    for (Probe p : l.probes())
                        if (p.role() != null && top.contains(p.text()))
                            for (Probe q : l.probes())
                                if (q.pair().equals(p.pair()) && q.role() != p.role())
                                    Expect.isTrue(top.contains(q.text()), l.name() + ": " + n + " splits the pair " + p.pair());
                }
            }
        });

        Harness.test("all databases is the union, with no payload twice", () -> {
            List<String> all = c.lists().get(6).items();
            Expect.equal(new HashSet<>(all).size(), all.size(), "no repeats");
            for (SqlCatalogue.NamedList l : c.lists())
                Expect.isTrue(all.containsAll(l.items()), l.name() + " is inside all");
        });

        Harness.test("a label says how many payloads, and how many wait", () -> {
            SqlCatalogue.NamedList mysql = c.lists().stream().filter(l -> l.name().contains("MySQL")).findFirst().orElseThrow();
            Expect.isTrue(mysql.name().matches(".*\\(\\d+ payloads, \\d+ wait 3 s\\)"), "label: " + mysql.name());
            Expect.isTrue(c.lists().get(0).name().matches(".*\\(\\d+ payloads\\)"), "no delays to name: " + c.lists().get(0).name());
        });

        Harness.test("probesFor finds a payload's probes and nothing for an unknown one", () -> {
            String some = c.lists().get(0).items().get(0);
            Expect.isTrue(!c.probesFor(some).isEmpty(), "a catalogue payload");
            Expect.isTrue(c.probesFor("not a catalogue payload").isEmpty(), "an unknown one");
        });

        Harness.test("every boolean probe in a list has its partner in the same list", () -> {
            for (SqlCatalogue.NamedList l : c.lists()) {
                Set<String> inList = new HashSet<>(l.items());
                for (String payload : l.items())
                    for (Probe p : c.probesFor(payload))
                        if (p.role() != null)
                            Expect.isTrue(c.databases().stream().flatMap(d -> d.probes().stream())
                                    .anyMatch(q -> q.pair().equals(p.pair()) && q.role() != p.role() && inList.contains(q.text())),
                                    l.name() + ": no partner for " + payload);
            }
        });
    }
}
