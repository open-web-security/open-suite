package osertsuite.race;

/**
 * A meeting point for a fixed number of parties. Each party parks with an action; when every party has
 * either parked or withdrawn, one thread runs all the parked actions in index order and the parked
 * parties return. The wait has a limit and a way out ({@link #abort}), so nothing waits for ever.
 *
 * <p>The thread that completes the count runs the actions, not each party for itself: the actions then
 * run back to back on one thread, which keeps the spread between them to a few microseconds instead of
 * the wake-up jitter of many threads.
 */
public final class Rendezvous {

    /** Thrown to a party that parks after the release, or whose wait was cancelled. */
    public static final class Aborted extends RuntimeException {
        public Aborted() { super("the rendezvous is over", null, false, false); }
    }

    private enum State { OPEN, RELEASING, DONE, ABORTED }

    private final Object lock = new Object();
    private final long deadline;
    private final Runnable[] actions;
    private final boolean[] parked;
    private final boolean[] withdrawn;
    private final long[] releasedAt;
    private int pending;
    private int parkedCount;
    private boolean timedOut;
    private State state = State.OPEN;

    public Rendezvous(int parties, long timeoutMillis) {
        if (parties < 1) throw new IllegalArgumentException("parties");
        this.deadline = System.nanoTime() + Math.max(0, timeoutMillis) * 1_000_000L;
        this.actions = new Runnable[parties];
        this.parked = new boolean[parties];
        this.withdrawn = new boolean[parties];
        this.releasedAt = new long[parties];
        this.pending = parties;
    }

    /** Wait here until everyone has arrived (or the limit passes), then return once the actions have run. */
    public void park(int index, Runnable action) throws InterruptedException {
        Runnable[] toRun = null;
        synchronized (lock) {
            if (state != State.OPEN) throw new Aborted();
            if (parked[index] || withdrawn[index]) throw new IllegalStateException("party " + index + " already took part");
            actions[index] = action;
            parked[index] = true;
            parkedCount++;
            pending--;
            if (pending == 0) {
                toRun = claim(false);
            } else {
                try {
                    while (state == State.OPEN) {
                        long left = deadline - System.nanoTime();
                        if (left <= 0) { toRun = claim(true); break; }
                        lock.wait(left / 1_000_000L, (int) (left % 1_000_000L));
                    }
                } catch (InterruptedException e) {
                    if (state == State.OPEN) {   // leave as if never here, so the others do not wait for this party
                        actions[index] = null;
                        parked[index] = false;
                        parkedCount--;
                        withdrawn[index] = true;
                        lock.notifyAll();
                    }
                    throw e;
                }
                while (toRun == null && state == State.RELEASING) lock.wait();
                if (toRun == null && state == State.ABORTED) throw new Aborted();
            }
        }
        if (toRun != null) runAndFinish(toRun);
    }

    /** This party will not arrive (its connection failed). Ignored after it parked or withdrew. */
    public void withdraw(int index) {
        Runnable[] toRun = null;
        synchronized (lock) {
            if (state != State.OPEN || parked[index] || withdrawn[index]) return;
            withdrawn[index] = true;
            pending--;
            if (pending == 0 && parkedCount > 0) toRun = claim(false);
        }
        if (toRun != null) runAndFinish(toRun);
    }

    /** End the wait now: parked parties get {@link Aborted}, nothing is released. No effect once released. */
    public void abort() {
        synchronized (lock) {
            if (state != State.OPEN) return;
            state = State.ABORTED;
            lock.notifyAll();
        }
    }

    /** Whether the limit passed before everyone arrived. */
    public boolean timedOut() {
        synchronized (lock) { return timedOut; }
    }

    /** {@code System.nanoTime()} at which each action finished, 0 for a party that was not released. */
    public long[] releasedAt() {
        synchronized (lock) { return releasedAt.clone(); }
    }

    /** Take the release for the calling thread. Call with the lock held. */
    private Runnable[] claim(boolean byTimeout) {
        state = State.RELEASING;
        timedOut = byTimeout;
        return actions.clone();
    }

    private void runAndFinish(Runnable[] toRun) {
        for (int i = 0; i < toRun.length; i++) {
            if (toRun[i] == null) continue;
            try { toRun[i].run(); }
            catch (RuntimeException e) { /* that party's own read reports it; the others still go */ }
            long now = System.nanoTime();
            synchronized (lock) { releasedAt[i] = now; }
        }
        synchronized (lock) {
            state = State.DONE;
            lock.notifyAll();
        }
    }
}
