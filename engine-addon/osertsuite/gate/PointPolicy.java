package osertsuite.gate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which insertion points of a request an audit uses, when OSERT Suite has asked for fewer than all of them.
 *
 * <p>Two limits can be set. The first is the most points used in one request: the points beyond it are left out, in the
 * order the engine lists them. The second is for the kinds of point that keep coming back: a point (a cookie, a header, a
 * parameter) that is found in many requests is audited in the first few of them only, and left out of the ones after.
 * Both are asked for in {@link Setting}; with neither, every point is used, as the engine would use it.
 *
 * <p>This class knows nothing of the engine: a request is a string that names it, a point is a kind (one of the bits
 * {@link #QUERY} to {@link #PATH}, or 0 for a kind that is never called frequent) and a name. The engine's rules each
 * ask for the points of a request again, so the answer for one request is the same each time it is asked.
 */
public final class PointPolicy {

    /** The kinds of point, as bits; the same values as the engine's own (OSERT Suite names its cookies and its URL path with the other's bit). */
    public static final int QUERY = 1, BODY = 2, COOKIE = 4, HEADERS = 8, PATH = 16;

    /** The most distinct points whose requests are remembered; the least recently met are forgotten, and counted as new if met again. */
    public static final int MOST_POINTS_TRACKED = 50_000;

    /**
     * What is asked for.
     *
     * @param maxPerRequest the most points used in one request; 0 or less for no limit
     * @param frequentKinds the kinds of point that are treated as frequent, as a sum of the bits above; 0 for none
     * @param frequentAfter a frequent point is audited in this many requests; the requests after are left without it
     * @param firstArrayElementOnly only the first element of each array is used (see {@link ArrayPoints})
     * @param failChecks a point that has failed this many probes in a row is left out of the checks that follow (see {@link PointFailures}); 0 for never
     */
    public record Setting(int maxPerRequest, int frequentKinds, int frequentAfter, boolean firstArrayElementOnly, int failChecks) {
        public static final Setting OFF = new Setting(0, 0, 0, false, 0);

        /** A setting that does not leave out a point for failing (for callers and tests that do not set it). */
        public Setting(int maxPerRequest, int frequentKinds, int frequentAfter, boolean firstArrayElementOnly) {
            this(maxPerRequest, frequentKinds, frequentAfter, firstArrayElementOnly, 0);
        }

        /** A setting that uses every element of an array (for callers and tests that do not set it). */
        public Setting(int maxPerRequest, int frequentKinds, int frequentAfter) { this(maxPerRequest, frequentKinds, frequentAfter, false); }

        /** The largest number accepted for a limit; more would only make the memory kept for frequent points unbounded in practice. */
        public static final int MOST = 10_000;
        public static final int ALL_KINDS = QUERY | BODY | COOKIE | HEADERS | PATH;

        /**
         * A setting from values asked for, or an {@link IllegalArgumentException} naming the one that is not acceptable: a number
         * from 0 to {@link #MOST}, kinds that are some of the known ones, and a number of requests whenever there are kinds, and none
         * when there are not.
         */
        public static Setting checked(int max, int kinds, int after) { return checked(max, kinds, after, false); }

        /** As {@link #checked(int, int, int)}, with whether only the first element of an array is used. */
        public static Setting checked(int max, int kinds, int after, boolean firstArrayElementOnly) { return checked(max, kinds, after, firstArrayElementOnly, 0); }

        /** As the one before, with how many failed probes in a row leave a point out of the checks that follow: 0 to {@link #MOST}. */
        public static Setting checked(int max, int kinds, int after, boolean firstArrayElementOnly, int failChecks) {
            if (failChecks < 0 || failChecks > MOST) throw new IllegalArgumentException("failChecks");
            if (max < 0 || max > MOST) throw new IllegalArgumentException("max");
            if (kinds < 0 || (kinds & ~ALL_KINDS) != 0) throw new IllegalArgumentException("frequentKinds");
            if (after < 0 || after > MOST || (kinds != 0) != (after != 0)) throw new IllegalArgumentException("frequentAfter");
            return new Setting(max, kinds, after, firstArrayElementOnly, failChecks);
        }

        /** Whether this setting leaves out anything at all. */
        public boolean limits() { return maxPerRequest > 0 || (frequentKinds != 0 && frequentAfter > 0) || firstArrayElementOnly || failChecks > 0; }
    }

    private volatile Setting setting = Setting.OFF;
    private final PointFailures failures = new PointFailures();
    /** For each frequent point, the requests it has been used in, up to the number allowed; the points least recently met go first. */
    private final Map<String, Set<String>> admitted = new LinkedHashMap<>(16, 0.75f, true);

    /** Ask for the setting from now on. What was learnt of the points met so far is forgotten: a new scan starts afresh. */
    public synchronized void set(Setting s) {
        setting = s;
        admitted.clear();
        failures.clear();
    }

    /** What is known of the points that failed. */
    public PointFailures failures() { return failures; }

    public Setting setting() { return setting; }

    /** How many distinct points are remembered, for a caller that wants to see the memory is bounded. */
    public synchronized int tracked() { return admitted.size(); }

    /** The points of one request, to be asked kind by kind; see {@link Budget#keep}. */
    public Budget begin(String request) { return new Budget(request, setting); }

    /** The points one request has left to use, across all its kinds of point. */
    public final class Budget {
        private final String request;
        private final Setting s;
        private int left;
        private final PointFailures failed = PointPolicy.this.failures;

        private Budget(String request, Setting s) {
            this.request = request;
            this.s = s;
            this.left = s.maxPerRequest() > 0 ? s.maxPerRequest() : Integer.MAX_VALUE;
        }

        /**
         * Which of the points of one kind are used, as their positions in the list given, in order.
         *
         * @param kind  the kind of the points, or 0 for one that is never called frequent
         * @param names the points' names, in the order the engine lists them
         */
        public synchronized List<Integer> keep(int kind, List<String> names) {
            List<Integer> kept = new ArrayList<>();
            for (int i = 0; i < names.size(); i++) {
                if (left <= 0) break;
                if (s.failChecks() > 0 && failed.blocked(PointFailures.key(request, kind, names.get(i)), s.failChecks())) continue;
                if (frequent(kind) && !PointPolicy.this.admit(kind + ":" + names.get(i), request, s.frequentAfter())) continue;
                kept.add(i);
                left--;
            }
            return kept;
        }

        /** The request these points are of, as the policy was told to name it. */
        public String request() { return request; }

        /** Whether a point that fails is to be remembered, so as to be left out later. */
        public boolean tracksFailures() { return s.failChecks() > 0; }

        /** Whether only the first element of each array is used. */
        public boolean firstArrayElementOnly() { return s.firstArrayElementOnly(); }

        /** The points were asked for again, as one request's points are when the engine starts over: give back what was taken for them. */
        public synchronized void giveBack(int count) {
            if (s.maxPerRequest() > 0) left += count;
        }

        private boolean frequent(int kind) { return kind != 0 && (s.frequentKinds() & kind) != 0 && s.frequentAfter() > 0; }
    }

    /** Whether a frequent point is used in this request: it is in the first few that had it, or in one of those. */
    private synchronized boolean admit(String point, String request, int allowed) {
        Set<String> in = admitted.computeIfAbsent(point, k -> new LinkedHashSet<>());
        if (in.contains(request)) return true;
        if (in.size() >= allowed) return false;
        in.add(request);
        while (admitted.size() > MOST_POINTS_TRACKED) {
            var oldest = admitted.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
        return true;
    }
}
