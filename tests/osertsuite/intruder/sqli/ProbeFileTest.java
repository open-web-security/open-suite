package osertsuite.intruder.sqli;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** Reading a database's probe file. */
public final class ProbeFileTest {

    private static String line(String... fields) { return String.join("\t", fields); }

    private static final String TITLE = line("title", "Test database");

    private static Dbms parse(String... lines) { return ProbeFile.parse("test", List.of(lines)); }

    private static String refused(String... lines) {
        try { parse(lines); }
        catch (IllegalArgumentException e) { return e.getMessage(); }
        return null;
    }

    public void run() {
        Harness.suite("sql injection probe file");

        Harness.test("a file gives its title, its error signatures and its probes", () -> {
            Dbms d = parse("# a comment", "", TITLE,
                    line("error", "Test syntax error", "You have an error|syntax"),
                    line("probe", "ERROR", "single", "", "", "", "2", "a lone quote ends the string", "'"),
                    line("probe", "BOOLEAN", "single", "q1", "TRUE", "", "2", "true variant", "' AND '1'='1"),
                    line("probe", "BOOLEAN", "single", "q1", "FALSE", "", "2", "false variant", "' AND '1'='2"),
                    line("probe", "TIME", "single", "", "", "3", "2", "waits", "' AND SLEEP(3) AND '1'='1"));
            Expect.equal(d.id(), "test", "id");
            Expect.equal(d.title(), "Test database", "title");
            Expect.equal(d.signatures().size(), 1, "one signature");
            Expect.isTrue(d.signatures().get(0).pattern().matcher("You have an error here").find(), "the regex keeps its bar");
            Expect.equal(d.probes().size(), 4, "four probes");
            Probe t = d.probes().get(3);
            Expect.equal(t.technique(), Technique.TIME, "technique");
            Expect.equal(t.delaySeconds(), 3, "delay");
            Expect.equal(d.probes().get(1).role(), Probe.Role.TRUE, "role");
            Expect.equal(d.probes().get(1).pair(), "q1", "pair");
            Expect.equal(d.probes().get(0).priority(), 2, "priority");
        });

        Harness.test("a priority is 1 (most likely to show something) to 9, and both variants of a pair share one", () -> {
            Expect.isTrue(refused(TITLE, line("probe", "ERROR", "single", "", "", "", "0", "n", "x")) != null, "0 is too low");
            Expect.isTrue(refused(TITLE, line("probe", "ERROR", "single", "", "", "", "10", "n", "x")) != null, "10 is too high");
            Expect.isTrue(refused(TITLE, line("probe", "ERROR", "single", "", "", "", "", "n", "x")) != null, "missing");
            Expect.isTrue(refused(TITLE, line("probe", "ERROR", "single", "", "", "", "1", "n", "x")) == null, "1 is allowed");
            Expect.isTrue(refused(TITLE, line("probe", "ERROR", "single", "", "", "", "9", "n", "x")) == null, "9 is allowed");
            String m = refused(TITLE, line("probe", "BOOLEAN", "single", "p", "TRUE", "", "1", "n", "a"),
                    line("probe", "BOOLEAN", "single", "p", "FALSE", "", "3", "n", "b"));
            Expect.isTrue(m != null && m.contains("priority"), "pair priorities differ: " + m);
        });

        Harness.test("a payload keeps its bars and its leading and trailing spaces exactly", () -> {
            Dbms d = parse(TITLE, line("probe", "ERROR", "number", "", "", "", "2", "concatenation", " ||x|| "));
            Expect.equal(d.probes().get(0).text(), " ||x|| ", "payload");
        });

        Harness.test("a file without a title is refused, naming the line", () -> {
            String m = refused(line("probe", "ERROR", "single", "", "", "", "2", "n", "'"));
            Expect.isTrue(m != null && m.contains("title"), "got " + m);
        });

        Harness.test("a bad line is refused with its number and a reason", () -> {
            String m = refused(TITLE, line("probe", "NOPE", "single", "", "", "", "2", "n", "'"));
            Expect.isTrue(m != null && m.contains("line 2") && m.contains("technique"), "got " + m);
            m = refused(TITLE, line("probe", "ERROR", "single"));
            Expect.isTrue(m != null && m.contains("line 2"), "too few fields: " + m);
            m = refused(TITLE, line("error", "label", "([unclosed"));
            Expect.isTrue(m != null && m.contains("line 2") && m.contains("expression"), "bad regex: " + m);
        });

        Harness.test("delays: a TIME probe needs one, at most 5 seconds, and no other probe has one", () -> {
            Expect.isTrue(refused(TITLE, line("probe", "TIME", "single", "", "", "", "2", "n", "x")) != null, "missing delay");
            Expect.isTrue(refused(TITLE, line("probe", "TIME", "single", "", "", "6", "2", "n", "x")) != null, "over 5");
            Expect.isTrue(refused(TITLE, line("probe", "TIME", "single", "", "", "5", "2", "n", "x")) == null, "5 is allowed");
            Expect.isTrue(refused(TITLE, line("probe", "ERROR", "single", "", "", "3", "2", "n", "x")) != null, "delay on an error probe");
        });

        Harness.test("a boolean pair needs one true and one false variant", () -> {
            Expect.isTrue(refused(TITLE, line("probe", "BOOLEAN", "single", "p", "TRUE", "", "2", "n", "a")) != null, "a lone variant");
            Expect.isTrue(refused(TITLE, line("probe", "BOOLEAN", "single", "p", "TRUE", "", "2", "n", "a"),
                    line("probe", "BOOLEAN", "single", "p", "TRUE", "", "2", "n", "b")) != null, "two true variants");
            Expect.isTrue(refused(TITLE, line("probe", "BOOLEAN", "single", "", "", "", "2", "n", "a")) != null, "a boolean probe with no pair");
        });

        Harness.test("a payload may appear once in a file", () -> {
            Expect.isTrue(refused(TITLE, line("probe", "ERROR", "single", "", "", "", "2", "n", "'"),
                    line("probe", "ERROR", "double", "", "", "", "2", "n", "'")) != null, "duplicate payload");
        });
    }
}
