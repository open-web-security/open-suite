package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.File;
import java.util.List;

/**
 * A change of text size, scale or theme starts the application again. It asks first and says
 * what that costs, and a project in a file is opened again afterwards.
 */
public final class RestartTest {
    public void run() {
        Harness.suite("restart");

        Harness.test("the question says what the restart costs", () -> {
            String temp = Restart.cost("the new text size", true, true, false);
            Expect.isTrue(temp.contains("the new text size") && temp.contains("will be lost"), "a temporary project with work in it is lost: " + temp);
            Expect.isTrue(!Restart.cost("x", true, false, false).contains("lost"), "an empty temporary project loses nothing");
            String disk = Restart.cost("the dark theme", false, true, false);
            Expect.isTrue(disk.contains("saved first and opened again") && !disk.contains("lost"), "a project in a file: " + disk);
            Expect.isTrue(Restart.cost("x", false, true, true).contains("scan is running"), "a running scan is named");
            String plain = Restart.cost(null, false, true, false);
            Expect.isTrue(plain.startsWith("OSERT Suite closes and starts again.") && plain.contains("saved first and opened again"),
                    "Restart from the menu, with no change to apply: " + plain);
            Expect.isTrue(Restart.cost(null, true, true, false).contains("will be lost"), "and the same warning for a temporary project");
        });

        Harness.test("the project in a file is handed to the next start", () -> {
            File p = new File("work.osertsuite").getAbsoluteFile();
            Expect.equal(List.of(Restart.arguments(new String[]{"--debug"}, p)), List.of("--debug", p.getPath()), "flags kept, the project added");
            Expect.equal(List.of(Restart.arguments(new String[]{"old.osertsuite", "--debug"}, p)), List.of("--debug", p.getPath()), "the project it was started with gives way to the open one");
            Expect.equal(List.of(Restart.arguments(new String[]{"old.osertsuite"}, null)), List.<String>of(), "a temporary project: none is named");
        });

        Harness.test("only the application's own arguments are replaced", () -> {
            Expect.equal(UiScale.argumentsFor(new String[]{"-Xmx1g", "-cp", "a:b", "osertsuite.ui.Main", "--debug"}, new String[]{"--debug"}, new String[]{"--debug", "/p.osertsuite"}),
                    List.of("-Xmx1g", "-cp", "a:b", "osertsuite.ui.Main", "--debug", "/p.osertsuite"), "a copy started by hand keeps Java's options");
            Expect.equal(UiScale.argumentsFor(new String[0], new String[0], new String[]{"/p.osertsuite"}), List.of("/p.osertsuite"), "a packaged launcher gets just the project");
            Expect.equal(UiScale.argumentsFor(new String[0], new String[]{"old.osertsuite"}, new String[]{"/p.osertsuite"}), List.of("/p.osertsuite"), "Windows shows a process none of its arguments: the new ones are all it gets");
            Expect.equal(UiScale.argumentsFor(new String[]{"--strange"}, new String[]{"old.osertsuite"}, new String[]{"/p.osertsuite"}), List.of("--strange"), "a command line it does not know is started as it was");
        });
    }
}
