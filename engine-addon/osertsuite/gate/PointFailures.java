package osertsuite.gate;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Which insertion points keep failing: how many probes of a point in a row were sent and got no answer.
 *
 * <p>An audit rule puts a payload in a point, sends the request, and goes on to the next payload whether or not an answer
 * came. The engine tells its listeners when a request goes out and when its answer is in, and says nothing when there is
 * none. A rule sends its requests one at a time, so when the thread that sent a probe starts the next one and the first
 * was sent and never answered, the first failed. Each thread keeps its last probe, and judges it when the next begins: a
 * probe that was set up and never sent counts for nothing, either way.
 *
 * <p>Like {@link PointPolicy} this knows nothing of the engine: a point is a string (see {@link #key}), a probe's request a
 * plain object that is compared by identity. Points are told by name: the elements of an array that share a name share a run.
 *
 * <p>A point that has been left out is not probed again, so its run could never end by an answer. It ends by itself instead,
 * {@link #FORGIVE_AFTER_NANOS} after the point's last failure: a short outage of the site, or of the network, does not leave
 * healthy points out for the rest of the scan.
 */
public final class PointFailures {

    /** The most points whose runs are remembered; the least recently met are forgotten, and counted as new if met again. */
    public static final int MOST_TRACKED = 50_000;

    /** How long after its last failure a point's run of failures is forgotten: two minutes. */
    public static final long FORGIVE_AFTER_NANOS = 120_000_000_000L;

    /** The probe a thread made last, and what has happened to it since. The request is held weakly: a thread that has gone quiet keeps no message alive. */
    private static final class Probe {
        final String point;
        final WeakReference<Object> request;
        final int generation;
        boolean sent, answered;
        Probe(String point, Object request, int generation) { this.point = point; this.request = new WeakReference<>(request); this.generation = generation; }
    }

    /** The failures in a row of one point, and when the last was. */
    private static final class Run {
        int count;
        long lastNanos;
    }

    private final ThreadLocal<Probe> last = new ThreadLocal<>();
    private final Map<String, Run> streaks = new LinkedHashMap<>(16, 0.75f, true);
    /** Counts the times the runs were cleared, so a probe made before is told from one made after. */
    private final AtomicInteger generation = new AtomicInteger();
    private final LongSupplier clock;

    public PointFailures() { this(System::nanoTime); }

    /** With the time in nanoseconds taken from {@code clock}, for a caller that wants to say what time it is. */
    public PointFailures(LongSupplier clock) { this.clock = clock; }

    /** What names a point: the request it is in, its kind (one of the bits of {@link PointPolicy}) and its name. */
    public static String key(String request, int kind, String name) { return request + "\n" + kind + ":" + name; }

    /** This thread is about to probe a point with this request; the probe before it, if there was one, is judged now. */
    public void probe(String point, Object request) {
        settle();
        last.set(new Probe(point, request, generation.get()));
    }

    /** The request is going out. */
    public void sent(Object request) {
        Probe p = last.get();
        if (p != null && p.request.get() == request) p.sent = true;
    }

    /** The answer to the request is in. */
    public void answered(Object request) {
        Probe p = last.get();
        if (p != null && p.request.get() == request) p.answered = true;
    }

    /** Judge this thread's last probe now, as when it starts another: for a thread that has finished its probes. */
    public void settle() {
        Probe p = last.get();
        last.remove();
        if (p == null || !p.sent || p.generation != generation.get()) return;   // an older scan's probe is not this one's
        if (p.answered) ended(p.point); else failed(p.point);
    }

    private synchronized void failed(String point) {
        long now = clock.getAsLong();
        Run r = streaks.computeIfAbsent(point, k -> new Run());
        if (r.count > 0 && now - r.lastNanos > FORGIVE_AFTER_NANOS) r.count = 0;
        r.count++;
        r.lastNanos = now;
        while (streaks.size() > MOST_TRACKED) {
            var oldest = streaks.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    private synchronized void ended(String point) { streaks.remove(point); }

    /** How many probes of the point in a row have failed, as far as they have been judged, and not forgiven. */
    public synchronized int streak(String point) {
        Run r = streaks.get(point);
        if (r == null) return 0;
        if (clock.getAsLong() - r.lastNanos > FORGIVE_AFTER_NANOS) { streaks.remove(point); return 0; }
        return r.count;
    }

    /** Whether the point has failed {@code limit} probes in a row or more; never, for a limit of 0 or less. */
    public synchronized boolean blocked(String point, int limit) { return limit > 0 && streak(point) >= limit; }

    /** How many points are remembered, for a caller that wants to see the memory is bounded. */
    public synchronized int tracked() { return streaks.size(); }

    /** Forget every run: a new scan starts afresh. A probe any thread made before is dropped when it comes to be judged. */
    public synchronized void clear() {
        generation.incrementAndGet();
        streaks.clear();
    }
}
