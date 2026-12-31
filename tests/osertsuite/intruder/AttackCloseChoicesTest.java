package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** Closing a finished attack: saving with the project is offered only when the project has a file. */
public final class AttackCloseChoicesTest {
    public void run() {
        Harness.suite("intruder: closing a finished attack");
        Harness.test("a temporary project is offered Keep in memory and Discard; one with a file also Save to project file", () -> {
            Expect.equal(String.join("|", ResultsWindow.closeChoices(false)), "Keep in memory|Discard", "temporary project");
            Expect.equal(String.join("|", ResultsWindow.closeChoices(true)), "Save to project file|Keep in memory|Discard", "project with a file");
        });
    }
}
