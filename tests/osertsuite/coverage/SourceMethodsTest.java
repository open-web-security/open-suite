package osertsuite.coverage;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.file.Path;

/** The method each line of {@link SampleSource} is found to be in. */
public final class SourceMethodsTest {

    public void run() {
        Harness.suite("source methods");

        Harness.test("each line is in the method a reader sees it in", () -> {
            SourceMethods methods;
            try {
                methods = new SourceMethods(Path.of(SampleSource.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                        .resolve("osertsuite/coverage"));
            } catch (Exception e) { throw new RuntimeException(e); }
            is(methods, 6, "", "a field's lambda is the class's");
            is(methods, 9, "read", "a method");
            is(methods, 11, "read", "a class with no name is part of the method it is in");
            is(methods, 15, "read", "and so is a lambda");
            is(methods, 17, "read", "and what follows them");
            is(methods, 22, "read", "the lambda of a second method of that name");
            is(methods, 29, "Inner.one", "a class inside has its name said");
            is(methods, 33, "", "a field after everything is the class's");
            is(methods, 7, "", "a line with no code");
            CoverageReport.Method first = at(methods, 9), second = at(methods, 21);
            for (int l : new int[] { 11, 15, 16, 17 }) Expect.equal(at(methods, l), first, "line " + l + " is in the first read");
            for (int l : new int[] { 22, 23, 24 }) Expect.equal(at(methods, l), second, "line " + l + " is in the second read");
            Expect.isFalse(first.equals(second), "the two are told apart");
        });
    }

    private static CoverageReport.Method at(SourceMethods m, int line) { return m.at("src/osertsuite/coverage/SampleSource.java", line); }

    private static void is(SourceMethods m, int line, String name, String what) { Expect.equal(at(m, line).name(), name, "line " + line + ", " + what); }
}
