package osertsuite.locator;

import osertsuite.core.LogEntry;
import osertsuite.locator.LocatorSearch.Hit;
import osertsuite.locator.LocatorSearch.Options;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;

/**
 * A search that keeps looking at the traffic as it arrives and keeps what it finds, so the user can come back to it. It is
 * handed each item that is added or changed (a response arrives after its request) and says what it found in it. Safe to use from
 * the thread that feeds it and the one that shows it. The items it is given were published to its thread by the queue they were put
 * in, and the scope it asks about is read from that thread, as the other tools read it.
 */
public final class Watch {

    private final String name;
    private final Options options;
    private final boolean suiteScope;
    private boolean enabled = true;
    private boolean full;
    private final boolean remember;
    private final java.util.Set<LogEntry> unread = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private long slowMillis = SLOW_MS;
    private int slowInARow;
    private boolean pausedForSpeed;
    private final Map<LogEntry, Hit> hits = new LinkedHashMap<>();
    private final Object matching = new Object();                     // a matcher is for one thread at a time
    private final Matcher text;


    /** How long one item may take, in milliseconds, before it counts as slow. */
    static final long SLOW_MS = 1_000;

    /** After this many slow items in a row a watch pauses itself: a pattern that is that slow holds up every other watch. */
    static final int PAUSE_AFTER_SLOW = 3;

    /** @param suiteScope whether only the items in the suite's scope are looked at */
    public Watch(String name, Options options, boolean suiteScope) { this(name, options, suiteScope, true); }

    /**
     * @param remember whether it keeps what it finds. A watch that only reports each hit, as the live search does for a table that
     *                 holds them already, keeps nothing and so cannot hold the memory of items the history has let go.
     */
    Watch(String name, Options options, boolean suiteScope, boolean remember) {
        this.name = name;
        this.options = options;
        this.remember = remember;
        this.suiteScope = suiteScope;
        this.text = LocatorSearch.matcher(options);              // made once: a pattern is not built again for each item
    }

    public String name() { return name; }
    Options options() { return options; }
    boolean suiteScope() { return suiteScope; }
    public synchronized boolean enabled() { return enabled; }

    /** Pause it or let it look again; looking again forgives the slow items that paused it. */
    public synchronized void setEnabled(boolean on) {
        enabled = on;
        if (on) { pausedForSpeed = false; slowInARow = 0; }
    }

    /** For tests: how long an item may take before it counts as slow. */
    synchronized void slowAfter(long millis) { slowMillis = millis; }

    /** Whether it paused itself because its search was too slow on item after item. */
    public synchronized boolean pausedForSpeed() { return pausedForSpeed; }

    /**
     * Look at one item. Returns what was found in it, now: a new hit, or the new state of one found before; null when it holds
     * nothing, in which case a hit found before (a response changed what the item holds) is dropped. A paused watch looks at nothing.
     * Once {@link LocatorSearch#MAX_HITS} are kept it keeps no more, and {@link #full} says so.
     */
    public Hit consider(LogEntry e, Predicate<LogEntry> inScope) {
        synchronized (this) {
            if (!enabled) return null;
        }
        boolean wanted = !suiteScope || inScope.test(e);
        Hit hit;
        long began = System.nanoTime();
        synchronized (matching) { hit = wanted ? LocatorSearch.hit(e, options, text) : null; }
        boolean slow = (System.nanoTime() - began) / 1_000_000L >= slowMillis;
        synchronized (this) {
            slowInARow = slow ? slowInARow + 1 : 0;
            if (slowInARow >= PAUSE_AFTER_SLOW) { enabled = false; pausedForSpeed = true; }
            if (hit == null) {
                if (hits.remove(e) != null) unread.remove(e);
                return null;
            }
            if (!remember) return hit;
            if (hits.containsKey(e)) { hits.put(e, hit); return hit; }
            if (hits.size() >= LocatorSearch.MAX_HITS) { full = true; return null; }
            hits.put(e, hit);
            unread.add(e);
            return hit;
        }
    }

    /** What was found, in the order it was found. */
    public synchronized List<Hit> hits() { return new ArrayList<>(hits.values()); }

    public synchronized int count() { return hits.size(); }

    /** How many hits have come since they were last looked at. */
    public synchronized int unread() { return unread.size(); }

    public synchronized void markRead() { unread.clear(); }

    /** Drop an item the history has let go, so the watch does not keep it in memory; true when it held a hit for it. */
    public synchronized boolean forget(LogEntry e) {
        unread.remove(e);
        return hits.remove(e) != null;
    }

    /** Whether it stopped keeping hits because it had {@link LocatorSearch#MAX_HITS}. */
    public synchronized boolean full() { return full; }

    /** Forget what was found, as when the project it was found in is replaced. */
    public synchronized void clear() { hits.clear(); unread.clear(); full = false; slowInARow = 0; }
}
