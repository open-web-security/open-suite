package osertsuite.script;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Runs a script on a thread of its own within a time limit. At the limit, or
 * on a stop, the thread is interrupted; one that ignores that cannot be
 * ended, so it is left running and counted, and no longer counted when it ends.
 *
 * <p>This is the one place that knows how to run a script and say what became
 * of it; custom actions and scan checks (and kinds to come) each hold a runner
 * of their own, so that a runaway script of one kind uses up only that kind's
 * allowance of {@link #MAX_ABANDONED} threads.
 */
final class ScriptRunner {

    static final int MAX_ABANDONED = 3;
    private static final long DEFAULT_GRACE_MILLIS = 1000;
    private static final int RUNNING = 0, FINISHED = 1, ABANDONED = 2;

    enum Outcome { DONE, TIMEOUT, STOPPED }

    /** How a run ended, and whether this run left a thread behind that would not stop. */
    record Ran(Outcome outcome, boolean abandoned) {}

    /** What a script returned or threw, and how its run ended. */
    record Result<R>(Outcome outcome, R value, Throwable thrown, boolean abandoned, long millis) {}

    private final long timeoutMillis, graceMillis;
    private final AtomicInteger abandoned = new AtomicInteger();

    ScriptRunner(long timeoutMillis) { this(timeoutMillis, DEFAULT_GRACE_MILLIS); }

    /** @param graceMillis how long a script is given to end after it is interrupted */
    ScriptRunner(long timeoutMillis, long graceMillis) {
        this.timeoutMillis = timeoutMillis;
        this.graceMillis = graceMillis;
    }

    /** The time limit in whole seconds, at least one, for a message. */
    long timeoutSeconds() { return seconds(timeoutMillis); }

    long timeoutMillis() { return timeoutMillis; }

    static long seconds(long millis) { return Math.max(1, (millis + 999) / 1000); }

    /** Scripts that were stopped, would not end, and are still running. */
    int abandoned() { return abandoned.get(); }

    /** Run {@code body} and wait for it, until the limit or until {@code stopped} is true. */
    Outcome run(Runnable body, BooleanSupplier stopped) { return execute(body, stopped, () -> 0).outcome(); }

    /** Run {@code body}, which may throw, and give what it returned or threw with the outcome. Never throws. */
    <R> Result<R> call(Callable<R> body, BooleanSupplier stopped) { return call(body, stopped, () -> 0); }

    /**
     * As {@link #call(Callable, BooleanSupplier)}, for a script that waits on servers: {@code waitedMillis} says
     * how long it has waited so far, and that time is not counted against the limit. The caller bounds it.
     */
    <R> Result<R> call(Callable<R> body, BooleanSupplier stopped, LongSupplier waitedMillis) {
        Object[] box = new Object[2];
        long start = System.nanoTime();
        Ran ran = execute(() -> {
            try { box[0] = body.call(); } catch (Throwable t) { box[1] = t; }
        }, stopped, waitedMillis);
        @SuppressWarnings("unchecked") R value = (R) box[0];
        return new Result<>(ran.outcome(), value, (Throwable) box[1], ran.abandoned(), (System.nanoTime() - start) / 1_000_000);
    }

    private Ran execute(Runnable body, BooleanSupplier stopped, LongSupplier waitedMillis) {
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger state = new AtomicInteger(RUNNING);
        Thread t = new Thread(() -> {
            try {
                body.run();
            } finally {
                done.countDown();
                // Given up on earlier: it is not running on without anyone's knowledge any more.
                if (!state.compareAndSet(RUNNING, FINISHED)) abandoned.decrementAndGet();
            }
        }, "osertsuite-script");
        t.setDaemon(true);
        t.start();

        long start = System.nanoTime();
        try {
            while (!done.await(25, TimeUnit.MILLISECONDS)) {
                boolean stop = stopped.getAsBoolean();
                if (stop || System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(timeoutMillis + waitedMillis.getAsLong())) {
                    t.interrupt();
                    boolean left = false;
                    if (!done.await(graceMillis, TimeUnit.MILLISECONDS)) {
                        // Counted first, so that a script ending at this moment cannot leave the count below zero for good.
                        abandoned.incrementAndGet();
                        left = state.compareAndSet(RUNNING, ABANDONED);
                        if (!left) abandoned.decrementAndGet();
                    }
                    return new Ran(stop ? Outcome.STOPPED : Outcome.TIMEOUT, left);
                }
            }
        } catch (InterruptedException e) {
            t.interrupt();
            Thread.currentThread().interrupt();
            return new Ran(Outcome.STOPPED, false);
        }
        return new Ran(Outcome.DONE, false);
    }
}
