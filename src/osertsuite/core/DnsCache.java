package osertsuite.core;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * The addresses the suite has looked up, kept for a while so that each request does not ask the name server again, and
 * so that they can all be forgotten at once (Settings > Network > DNS > Clear DNS cache). A lookup that failed is kept
 * too, for its own, usually shorter time. Safe to use from any thread.
 */
public final class DnsCache {

    /** Looks a name up for real. */
    public interface Lookup { InetAddress[] resolve(String host) throws UnknownHostException; }

    /** Most names kept: a scan of many hosts must not fill the memory. When it is passed, the names that have expired go, and if that is not enough all of them. */
    static final int MAX_ENTRIES = 10_000;

    private record Entry(InetAddress[] addresses, UnknownHostException failure, long expiresAtMillis) {}

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final LongSupplier clockMillis;

    /** @param clockMillis a clock that only goes forward, in milliseconds */
    public DnsCache(LongSupplier clockMillis) { this.clockMillis = clockMillis; }

    /**
     * The addresses of {@code host}: those found within the last {@code keepSeconds} seconds, or the failure within the last
     * {@code keepFailedSeconds}, or else what {@code lookup} gives, which is then kept. A time of 0 or less keeps nothing.
     * A lookup cut short by an interrupt is not kept.
     */
    public InetAddress[] lookup(String host, int keepSeconds, int keepFailedSeconds, Lookup lookup) throws UnknownHostException {
        String key = host.toLowerCase(Locale.ROOT);
        long now = clockMillis.getAsLong();
        Entry known = entries.get(key);
        if (known != null && known.expiresAtMillis() > now) {
            if (known.failure() != null) throw new UnknownHostException(known.failure().getMessage());
            return known.addresses().clone();
        }
        try {
            InetAddress[] found = lookup.resolve(host);
            keep(key, new Entry(found.clone(), null, now + keepSeconds * 1000L), keepSeconds);
            return found;
        } catch (UnknownHostException e) {
            if (!Thread.currentThread().isInterrupted()) keep(key, new Entry(null, e, now + keepFailedSeconds * 1000L), keepFailedSeconds);
            throw e;
        }
    }

    private void keep(String key, Entry entry, int seconds) {
        if (seconds <= 0) { entries.remove(key); return; }
        if (entries.size() >= MAX_ENTRIES) {
            long now = clockMillis.getAsLong();
            entries.values().removeIf(e -> e.expiresAtMillis() <= now);
            if (entries.size() >= MAX_ENTRIES) entries.clear();
        }
        entries.put(key, entry);
    }

    /** Forget everything; the next lookup of each name asks the name server again. Returns how many names were forgotten. */
    public int clear() {
        int n = entries.size();
        entries.clear();
        return n;
    }

    /** How many names are kept, including any that have expired and not yet been replaced. */
    public int size() { return entries.size(); }
}
