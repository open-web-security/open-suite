package osertsuite.ui;

import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * Custom-column definitions travel with a project: they keep their name and
 * source, and a script only runs on restore when this installation pinned it.
 * A project from elsewhere keeps the column but not the ability to run it.
 */
public final class CustomColumnStateTest {

    private static final String SRC = "return requestResponse.response() == null ? \"\" : requestResponse.response().statusCode();\n";
    private static final String OTHER = "return 42;\n";

    public void run() {
        Harness.suite("custom column state");

        Harness.test("keeps each definition's name and source in order", () -> {
            CustomColumnState s = new CustomColumnState(List.of(
                    new CustomColumnState.Def("Status", SRC),
                    new CustomColumnState.Def("Answer", OTHER)));
            List<CustomColumnState.Def> back = s.columns();
            Expect.equal(back.size(), 2, "two columns");
            Expect.equal(back.get(0).name(), "Status", "first name");
            Expect.equal(back.get(0).source(), SRC, "first source");
            Expect.equal(back.get(1).name(), "Answer", "second name");
            Expect.equal(back.get(1).source(), OTHER, "second source");
            Expect.isFalse(s.isEmpty(), "not empty");
        });

        Harness.test("an empty state says so and keeps nothing", () -> {
            CustomColumnState s = new CustomColumnState(List.of());
            Expect.isTrue(s.isEmpty(), "empty");
            Expect.equal(s.columns().size(), 0, "no columns");
        });

        Harness.test("the saved list cannot be changed from outside", () -> {
            CustomColumnState s = new CustomColumnState(List.of(new CustomColumnState.Def("Status", SRC)));
            try {
                s.columns().add(new CustomColumnState.Def("Extra", OTHER));
                Expect.isTrue(false, "the list should be read-only");
            } catch (UnsupportedOperationException expected) { /* immutable */ }
            Expect.equal(s.columns().size(), 1, "still one column");
        });

        Harness.test("the caller's list is copied, not held by reference", () -> {
            List<CustomColumnState.Def> made = new java.util.ArrayList<>();
            made.add(new CustomColumnState.Def("Status", SRC));
            CustomColumnState s = new CustomColumnState(made);
            made.add(new CustomColumnState.Def("Extra", OTHER));
            Expect.equal(s.columns().size(), 1, "still one column");
        });

        Harness.test("a script saved here may run; a changed one may not", () -> {
            Settings settings = new Settings();
            CustomColumnState s = new CustomColumnState(List.of(new CustomColumnState.Def("Status", SRC)));
            Expect.isFalse(s.mayRun(SRC, settings), "not pinned yet");
            s.pin(settings);
            Expect.isTrue(s.mayRun(SRC, settings), "pinned here");
            Expect.isFalse(s.mayRun(OTHER, settings), "an edited script is not the pinned one");
        });

        Harness.test("pinning one column does not pin another", () -> {
            Settings settings = new Settings();
            CustomColumnState s = new CustomColumnState(List.of(new CustomColumnState.Def("Status", SRC)));
            s.pin(settings);
            CustomColumnState other = new CustomColumnState(List.of(new CustomColumnState.Def("Answer", OTHER)));
            Expect.isFalse(other.mayRun(OTHER, settings), "only the saved script is pinned");
        });

        Harness.test("pinning is idempotent", () -> {
            Settings settings = new Settings();
            CustomColumnState s = new CustomColumnState(List.of(new CustomColumnState.Def("Status", SRC)));
            s.pin(settings);
            s.pin(settings);
            Expect.isTrue(s.mayRun(SRC, settings), "still pinned");
        });
    }
}
