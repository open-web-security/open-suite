package osertsuite.locator;

import osertsuite.core.HttpMessage;
import osertsuite.fuzz.SeedsAccess;
import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

/** The comments, scripts and parameters the locator lists, taken out of what a server sends. */
public final class LocatorFuzzTest {

    public void run() {
        Harness.suite("fuzz: what the locator lists");

        Harness.test("the comments and scripts of a response are listed without a throw, a hang or an over-large allocation", () ->
            Fuzz.target("locator-lists", SeedsAccess.pages(), Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                HttpMessage m = new HttpMessage(input);
                LocatorSearch.comments(m);
                LocatorSearch.scripts(m);
                LocatorSearch.parameters(m);
            }));
    }
}
