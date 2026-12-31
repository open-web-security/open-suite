package osertsuite.gate;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeSet;

/**
 * How the requests a scan sends to each site have fared: how many were sent, how many were answered, how many failed,
 * and how many failed in a row.
 *
 * <p>The engine tells its listeners when a request is about to go out and when its answer is in. It says nothing when
 * a request fails: a timeout, a refused connection and a dropped one all end with no answer and no word. So each
 * request is given a time by which its answer is due, when it is sent, and one still open after that has failed. The
 * caller says how long a request may take; a time of zero or less means it may take for ever, and it never fails
 * (it is forgotten only when too many wait at once).
 *
 * <p>A request is matched to its answer by the message object the engine hands to both listeners. A request answered
 * after it was counted failed stays counted failed: it was too slow for the scan. A message sent again before its first
 * sending was answered counts the first as failed.
 *
 * <p>A request is counted under a key the caller chooses, which says what sent it and to which site. Failures are
 * found out when a request is sent or the counts are asked for, never by a clock of their own.
 */
public final class Outcomes {

    /** The counts for one key at one moment; {@code streak} is the failures since the most recent answer, in the order the requests were sent. */
    public record Count(long sent, long answered, long failed, long streak) {
        static final Count NONE = new Count(0, 0, 0, 0);
    }

    /** The most requests kept while they wait for an answer; the oldest beyond it are forgotten, neither answered nor failed. */
    public static final int MOST_OPEN = 20_000;

    /** The most addresses kept for each key of requests that failed and have not been taken (see {@link #takeFailed}); later ones are not kept. */
    public static final int MOST_FAILED_ADDRESSES = 1_000;

    private static final class Tally {
        long sent, answered, failed;
        long lastAnswered = -1;
        /** The send order of this key's failures that came after its latest answered request, sorted. */
        final TreeSet<Long> afterAnswer = new TreeSet<>();
        /** The addresses of the failed requests that were sent with one, in the order their answers were due, each once. */
        final LinkedHashSet<String> failedAddresses = new LinkedHashSet<>();
        Count snapshot() { return new Count(sent, answered, failed, afterAnswer.size()); }
    }

    private static final class Open {
        final String key;
        final long order, dueNanos;
        /** What the request asked for, when the caller said (see {@link #sent(String, Object, String, long, long)}); dropped when it is over. */
        String address;
        /** Held only while the request waits: an answered or failed one leaves no message behind. */
        Object request;
        boolean over;
        Open(String key, Object request, String address, long order, long dueNanos) {
            this.key = key; this.request = request; this.address = address; this.order = order; this.dueNanos = dueNanos;
        }
    }

    private final Map<String, Tally> tallies = new HashMap<>();
    private final Map<Object, Open> open = new IdentityHashMap<>();
    /** The requests by the time their answer is due, and by the order they were sent: both leave finished ones behind, swept out as they surface. */
    private final PriorityQueue<Open> byDue = new PriorityQueue<>((a, b) -> Long.compare(a.dueNanos, b.dueNanos));
    private final ArrayDeque<Open> bySent = new ArrayDeque<>();
    private long next;

    /**
     * A request is about to go out and may take {@code allowedNanos} to be answered.
     * Also finds out which requests sent before have failed by now.
     */
    public synchronized void sent(String key, Object request, long nowNanos, long allowedNanos) {
        sent(key, request, null, nowNanos, allowedNanos);
    }

    /**
     * As {@link #sent(String, Object, long, long)}, with the address the request asked for. The addresses of those that
     * fail are kept for {@link #takeFailed}, so that they can be asked for again.
     */
    public synchronized void sent(String key, Object request, String address, long nowNanos, long allowedNanos) {
        reap(nowNanos);
        boolean endless = allowedNanos <= 0;
        Open o = new Open(key, request, address, next++, endless ? 0 : nowNanos + allowedNanos);
        Open before = open.put(request, o);
        if (before != null && !before.over) fail(before);
        if (!endless) byDue.add(o);
        bySent.addLast(o);
        tally(key).sent++;
        if (byDue.size() > 2 * MOST_OPEN) byDue.removeIf(x -> x.over);
        if (bySent.size() > 2 * MOST_OPEN) bySent.removeIf(x -> x.over);
        while (open.size() > MOST_OPEN) forgetOldest();
    }

    /** The answer to a request is in. An answer to a request not known, or already counted failed, changes nothing. */
    public synchronized void answered(Object request) {
        Open o = open.remove(request);
        if (o == null) return;
        finish(o);
        Tally t = tally(o.key);
        t.answered++;
        if (o.order > t.lastAnswered) {
            t.lastAnswered = o.order;
            t.afterAnswer.headSet(o.order).clear();
        }
    }

    /** The counts so far for a key, after counting as failed every request, to any site, whose answer is overdue. */
    public synchronized Count of(String key, long nowNanos) {
        reap(nowNanos);
        Tally t = tallies.get(key);
        return t == null ? Count.NONE : t.snapshot();
    }

    /**
     * The addresses of the requests under a key that have failed and were sent with one, at most {@code most}, in the
     * order their answers were due, each once. They are given once: the next call names only those that failed since.
     */
    public synchronized List<String> takeFailed(String key, long nowNanos, int most) {
        reap(nowNanos);
        Tally t = tallies.get(key);
        List<String> out = new ArrayList<>();
        if (t == null) return out;
        for (Iterator<String> it = t.failedAddresses.iterator(); it.hasNext() && out.size() < most; ) {
            out.add(it.next());
            it.remove();
        }
        return out;
    }

    /** How many requests under a key are waiting for an answer, and so may yet fail. */
    public synchronized int waiting(String key) {
        int n = 0;
        for (Open o : open.values()) if (o.key.equals(key)) n++;
        return n;
    }

    /** How many requests are waiting for an answer. */
    public synchronized int waiting() { return open.size(); }

    /** How many records of requests, waiting or finished, are being kept: bounded, however many requests there are. */
    public synchronized int retained() { return byDue.size() + bySent.size(); }

    private void reap(long nowNanos) {
        for (Open o = byDue.peek(); o != null && (o.over || nowNanos - o.dueNanos > 0); o = byDue.peek()) {
            byDue.poll();
            if (!o.over) fail(o);
        }
    }

    private void fail(Open o) {
        open.remove(o.request, o);
        String address = o.address;
        finish(o);
        Tally t = tally(o.key);
        t.failed++;
        if (o.order > t.lastAnswered) t.afterAnswer.add(o.order);
        if (address != null && t.failedAddresses.size() < MOST_FAILED_ADDRESSES) t.failedAddresses.add(address);
    }

    private void forgetOldest() {
        Open oldest = bySent.pollFirst();
        while (oldest != null && oldest.over) oldest = bySent.pollFirst();
        if (oldest == null) return;
        open.remove(oldest.request, oldest);
        finish(oldest);
    }

    private static void finish(Open o) {
        o.over = true;
        o.request = null;
        o.address = null;
    }

    private Tally tally(String key) { return tallies.computeIfAbsent(key, k -> new Tally()); }
}
