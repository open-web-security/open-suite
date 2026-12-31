package osertsuite.coverage;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What the coverage job says of a change, from a small JaCoCo report and a small diff. */
public final class CoverageReportTest {

    private static final String XML = """
            <?xml version="1.0" encoding="UTF-8"?><!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "report.dtd">
            <report name="t"><package name="osertsuite/proxy">
              <sourcefile name="A.java">
                <line nr="3" mi="0" ci="1" mb="0" cb="0"/>
                <line nr="10" mi="0" ci="4" mb="0" cb="0"/>
                <line nr="11" mi="0" ci="4" mb="1" cb="1"/>
                <line nr="12" mi="0" ci="4" mb="0" cb="0"/>
                <line nr="20" mi="0" ci="4" mb="0" cb="0"/>
                <line nr="21" mi="3" ci="0" mb="0" cb="0"/>
                <line nr="22" mi="3" ci="0" mb="0" cb="0"/>
                <line nr="25" mi="3" ci="0" mb="0" cb="0"/>
                <line nr="26" mi="3" ci="0" mb="0" cb="0"/>
                <counter type="LINE" missed="4" covered="5"/>
              </sourcefile>
              <counter type="LINE" missed="4" covered="5"/>
            </package><counter type="LINE" missed="4" covered="5"/></report>
            """;

    private static CoverageReport report() {
        try { return CoverageReport.read(new ByteArrayInputStream(XML.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    /** read is lines 10 to 19, one write 20 to 25 and another from 26 on. */
    private static final CoverageReport.Methods METHODS = (file, line) -> line < 10 ? new CoverageReport.Method("", 0)
            : line < 20 ? new CoverageReport.Method("read", 10) : new CoverageReport.Method("write", line < 26 ? 20 : 26);

    private static final String FILE = "src/osertsuite/proxy/A.java";

    public void run() {
        Harness.suite("coverage report");

        Harness.test("a diff gives the lines it adds, by file, and not the ones it takes away", () -> {
            Map<String, Set<Integer>> lines = CoverageReport.addedLines(List.of(
                    "diff --git a/src/A.java b/src/A.java", "--- a/src/A.java", "+++ b/src/A.java",
                    "@@ -5 +5,2 @@ class A", "-old", "+one", "+two",
                    "@@ -9,2 +10,0 @@", "-gone", "-gone too",
                    "@@ -20,0 +20 @@", "+++ b/src/Fake.java",   // an added line of code that reads "++ b/src/Fake.java"
                    "\\ No newline at end of file",
                    "diff --git a/src/B.java b/src/B.java", "--- a/src/B.java", "+++ /dev/null", "@@ -1 +0,0 @@", "-x"));
            Expect.equal(lines.toString(), "{src/A.java=[5, 6, 20]}", "the lines added");
        });

        Harness.test("a changed method the tests run is marked well covered, at its first changed line", () -> {
            List<CoverageReport.Mark> marks = report().marks(Map.of(FILE, Set.of(10, 11, 12, 13)), METHODS);
            Expect.equal(marks.size(), 1, "one mark for the method: " + marks);
            CoverageReport.Mark m = marks.get(0);
            Expect.equal(m.method() + " " + m.line() + " " + m.covered() + "/" + m.total(), "read 10 3/3", "the mark");
            Expect.isTrue(m.wellCovered(), "well covered");
            Expect.isTrue(m.annotation().startsWith("::notice file=" + FILE + ",line=10,"), "a notice on the line: " + m.annotation());
            Expect.isTrue(m.annotation().contains("a branch not taken on line 11"), "says which line was only half tried: " + m.annotation());
        });

        Harness.test("a changed method the tests do not run is a warning that names the lines", () -> {
            CoverageReport.Mark m = report().marks(Map.of(FILE, Set.of(20, 21, 22, 23, 24, 25)), METHODS).get(0);
            Expect.equal(m.method() + " " + m.covered() + "/" + m.total(), "write 1/4", "lines with no code are not counted");
            Expect.isFalse(m.wellCovered(), "not well covered");
            Expect.isTrue(m.annotation().startsWith("::warning file=" + FILE + ",line=21,"), "on the first line no test runs: " + m.annotation());
            Expect.isTrue(m.annotation().contains("21-22, 25"), "the lines: " + m.annotation());
        });

        Harness.test("two methods of one name are marked apart", () -> {
            List<CoverageReport.Mark> marks = report().marks(Map.of(FILE, Set.of(20, 26)), METHODS);
            Expect.equal(marks.stream().map(m -> m.line() + " " + m.covered() + "/" + m.total()).toList().toString(), "[26 0/1, 20 1/1]", "a mark for each");
        });

        Harness.test("only what the change touches is judged", () -> {
            Expect.equal(report().marks(Map.of(FILE, Set.of(20)), METHODS).get(0).covered(), 1, "the untouched lines of write do not count against it");
            Expect.isTrue(report().marks(Map.of(FILE, Set.of(1, 2, 13)), METHODS).isEmpty(), "a change with no code in it has no marks");
            Expect.isTrue(report().marks(Map.of("tests/A.java", Set.of(10)), METHODS).isEmpty(), "nor has a file the report does not have");
        });

        Harness.test("the least covered come first, and the marks stop where GitHub stops showing them", () -> {
            List<CoverageReport.Mark> marks = report().marks(Map.of(FILE, Set.of(10, 11, 12, 20, 21, 22, 25, 26)), METHODS);
            Expect.equal(marks.get(0).method(), "write", "the least covered first");
            java.util.ArrayList<CoverageReport.Mark> many = new java.util.ArrayList<>();
            for (int i = 0; i < 15; i++) many.addAll(marks);
            List<String> shown = CoverageReport.annotations(many);
            Expect.equal(shown.stream().filter(s -> s.startsWith("::warning")).count(), 10L, "warnings");
            Expect.equal(shown.stream().filter(s -> s.startsWith("::notice")).count(), 10L, "notices");
        });

        Harness.test("a file name cannot add a command or a field of its own to an annotation", () -> {
            String a = new CoverageReport.Mark("src/a,line=1::x\n::error::%.java", "m", 1, 1, 1, List.of(), List.of()).annotation();
            Expect.equal(a.lines().count(), 1L, "one line");
            Expect.isTrue(a.startsWith("::notice file=src/a%2Cline=1%3A%3Ax%0A%3A%3Aerror%3A%3A%25.java,line=1,"), a);
        });

        Harness.test("the summary has the total, each package and each changed method", () -> {
            CoverageReport r = report();
            String s = r.summary(r.marks(Map.of(FILE, Set.of(10, 20, 21)), METHODS), true);
            Expect.isTrue(s.contains("55.6%"), "the total, 5 of 9 lines: " + s);
            Expect.isTrue(s.contains("| proxy | 55.6% | 5 of 9 |"), "the package: " + s);
            Expect.isTrue(s.contains("`A.write`") && s.contains("`A.read`"), "the methods: " + s);
            Expect.isTrue(r.summary(List.of(), true).contains("no code"), "a change with no code says so");
            Expect.isFalse(r.summary(List.of(), false).contains("change"), "a run that is not for a change does not speak of one");
        });
    }
}
