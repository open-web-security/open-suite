package osertsuite.dashboard;

import osertsuite.core.Issue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/**
 * What a report from the Issues tab covers.
 *
 * <p>The tab can be narrowed by its filter and reordered by a column, and a
 * report of a narrowed list has to be a report of that list, in the order on
 * screen. The method that gathers it was written against the model, which
 * ignores both, so a filtered tab exported everything. It now reads the rows
 * the table shows, and this holds that: the shown rows in shown order, and a
 * model row that answers with nothing skipped rather than reported blank.
 */
public final class IssuesReportTest {

    public void run() {
        Harness.suite("issues report");

        Harness.test("a report lists the rows the tab shows, in its order", () -> {
            // Four model rows; the filter hides the second, so three show.
            List<String> model = List.of("10", "20", "30", "40");
            int[] shownToModel = { 0, 2, 3 };

            List<String> got = titles(DashboardTool.listedIssues(
                    shownToModel.length, i -> shownToModel[i], row -> issueOf(model, row)));
            Expect.equal(got.toString(), "[10, 30, 40]", "the visible rows, in view order");

            // Newest first: the same three rows, reversed by the sort.
            int[] reversed = { 3, 2, 0 };
            got = titles(DashboardTool.listedIssues(
                    reversed.length, i -> reversed[i], row -> issueOf(model, row)));
            Expect.equal(got.toString(), "[40, 30, 10]", "the sort order, not the model order");

            // A row the model no longer holds is skipped rather than reported as a blank.
            got = titles(DashboardTool.listedIssues(3, i -> i, row -> null));
            Expect.equal(got.toString(), "[]", "nothing listed when the model answers with nothing");
        });
    }

    private static List<String> titles(List<Issue> issues) {
        List<String> out = new ArrayList<>();
        for (Issue i : issues) out.add(i.title());
        return out;
    }

    /** A throwaway issue whose title is the model row's id, so a failure reads as the order. */
    private static Issue issueOf(List<String> model, int row) {
        if (row < 0 || row >= model.size()) return null;
        return new Issue(model.get(row), Issue.Severity.LOW, Issue.Confidence.CERTAIN,
                null, "/", null, "", "", "", null, null);
    }
}
