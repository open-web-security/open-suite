package osertsuite.script;

import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Utilities;

/**
 * Runs a filter script on one item within a time limit, so that a script that
 * never ends cannot hold the thread that filters the history table.
 */
public final class FilterRun {

    /** What became of one run. */
    public enum Outcome { SHOWN, HIDDEN, TIMEOUT }

    private static final long LIMIT_MILLIS = 1000;
    // A short grace: the caller is usually the UI thread, and a script that ignores the interrupt is left running.
    private static final ScriptRunner RUNNER = new ScriptRunner(LIMIT_MILLIS, 100);

    private FilterRun() { }

    /** The time limit in whole seconds, for a message. */
    public static long limitSeconds() { return RUNNER.timeoutSeconds(); }

    /** Run the script. One that throws counts as hiding the item; one that runs past the limit is TIMEOUT. */
    public static Outcome matches(FilterFn fn, HttpRequestResponse rr, Utilities utilities) {
        ScriptRunner.Result<Boolean> ran = RUNNER.call(() -> fn.matches(rr, utilities), () -> false);
        if (ran.outcome() != ScriptRunner.Outcome.DONE) return Outcome.TIMEOUT;
        return ran.thrown() == null && Boolean.TRUE.equals(ran.value()) ? Outcome.SHOWN : Outcome.HIDDEN;
    }
}
