package osertsuite.comparer;

import osertsuite.fuzz.SeedsAccess;
import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** The comparison of two messages, one of which a server wrote. */
public final class DiffFuzzTest {

    public void run() {
        Harness.suite("fuzz: the comparison of two messages");

        final byte[] page = SeedsAccess.pages().get(0), response = SeedsAccess.responses().get(0), request = SeedsAccess.requests().get(0);

        Harness.test("two texts are compared by line and by word without a throw, a hang or an over-large allocation", () ->
            Fuzz.target("diff", SeedsAccess.pages(), Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                Diff.compare(input, page, false);
                Diff.compare(page, input, true);
            }));

        Harness.test("two messages are compared part by part as safely", () -> {
            List<byte[]> seeds = new ArrayList<>(SeedsAccess.responses());
            seeds.addAll(SeedsAccess.requests());
            seeds.addAll(SeedsAccess.pages());
            Fuzz.target("semantic-diff", seeds, Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                SemanticDiff.compare(input, response);
                SemanticDiff.compare(request, input);
            });
        });
    }
}
