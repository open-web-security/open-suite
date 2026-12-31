package osertsuite.script;

import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Utilities;

/**
 * Runs a custom-column script on one row within a time limit, so a script that
 * never ends cannot hold the thread painting the table.
 */
public final class ColumnRun {

    /** What became of one run. */
    public enum Outcome { DONE, TIMEOUT }

    private static final long LIMIT_MILLIS = 1000;
    private static final ScriptRunner RUNNER = new ScriptRunner(LIMIT_MILLIS, 100);

    private ColumnRun() { }

    /** The time limit in whole seconds, for a message. */
    public static long limitSeconds() { return RUNNER.timeoutSeconds(); }

    /** What a script computed, or how it failed. */
    public record Result(Outcome outcome, Object value, Throwable thrown) { }

    /** Run the script. One that runs past the limit is TIMEOUT; one that throws reports it in its cell. */
    public static Result value(TableColumnFn fn, HttpRequestResponse rr, Utilities utilities) {
        return value(() -> fn.column(rr, utilities));
    }

    /** The same for a WebSockets history column. */
    public static Result value(WsColumnFn fn, osertsuite.script.api.WebSocketMessage m, Utilities utilities) {
        return value(() -> fn.column(m, utilities));
    }

    private static Result value(java.util.concurrent.Callable<Object> body) {
        ScriptRunner.Result<Object> ran = RUNNER.call(body, () -> false);
        if (ran.outcome() != ScriptRunner.Outcome.DONE) return new Result(Outcome.TIMEOUT, null, null);
        return new Result(Outcome.DONE, ran.value(), ran.thrown());
    }
}
