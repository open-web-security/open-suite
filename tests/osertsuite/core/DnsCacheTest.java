package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import java.awt.Component;
import java.awt.Container;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** The DNS cache: how long it keeps what it was told, the failures, forgetting, and its bounds. A clock is passed in, so nothing waits. */
public final class DnsCacheTest {

    private static final InetAddress A = address(1), B = address(2);

    private static InetAddress address(int last) {
        try { return InetAddress.getByAddress(new byte[]{ 10, 0, 0, (byte) last }); } catch (UnknownHostException e) { throw new AssertionError(e); }
    }

    public void run() {
        Harness.suite("dns cache");

        Harness.test("an address is kept for the time given and asked for again after it", () -> {
            AtomicLong now = new AtomicLong(1_000);
            AtomicInteger asked = new AtomicInteger();
            DnsCache cache = new DnsCache(now::get);
            DnsCache.Lookup lookup = h -> { asked.incrementAndGet(); return new InetAddress[]{ asked.get() == 1 ? A : B }; };
            Expect.equal(look(cache, "app.test", 30, 60, lookup)[0], A, "the first lookup asks");
            now.addAndGet(29_999);
            Expect.equal(look(cache, "app.test", 30, 60, lookup)[0], A, "just inside the time it is remembered");
            Expect.equal(asked.get(), 1, "…without asking");
            now.addAndGet(1);
            Expect.equal(look(cache, "app.test", 30, 60, lookup)[0], B, "at the time, it asks again and takes the new answer");
            Expect.equal(asked.get(), 2, "asked twice in all");
        });

        Harness.test("a failed lookup is kept for its own time, and the name is then tried again", () -> {
            AtomicLong now = new AtomicLong(0);
            AtomicInteger asked = new AtomicInteger();
            DnsCache cache = new DnsCache(now::get);
            DnsCache.Lookup failing = h -> { asked.incrementAndGet(); throw new UnknownHostException(h + ": no such host"); };
            for (int i = 0; i < 3; i++) {
                try { cache.lookup("gone.test", 30, 5, failing); throw new AssertionError("should fail"); }
                catch (UnknownHostException e) { Expect.equal(e.getMessage(), "gone.test: no such host", "the same reason every time"); }
            }
            Expect.equal(asked.get(), 1, "three requests, one lookup");
            now.addAndGet(5_000);
            try { cache.lookup("gone.test", 30, 5, failing); } catch (UnknownHostException e) { /* expected */ }
            Expect.equal(asked.get(), 2, "after the failure's time it asks again");
            now.addAndGet(5_000);
            Expect.equal(look(cache, "gone.test", 30, 5, h -> new InetAddress[]{ A })[0], A, "…and a name that now exists is found, not refused from memory");
        });

        Harness.test("a time of 0 keeps nothing, for answers and for failures", () -> {
            AtomicInteger asked = new AtomicInteger();
            DnsCache cache = new DnsCache(() -> 0);
            for (int i = 0; i < 3; i++) unchecked(() -> cache.lookup("x.test", 0, 0, h -> { asked.incrementAndGet(); return new InetAddress[]{ A }; }));
            Expect.equal(asked.get(), 3, "asked every time");
            Expect.equal(cache.size(), 0, "nothing held");
            for (int i = 0; i < 2; i++) {
                try { cache.lookup("y.test", 0, 0, h -> { asked.incrementAndGet(); throw new UnknownHostException("no"); }); } catch (UnknownHostException e) { /* expected */ }
            }
            Expect.equal(asked.get(), 5, "a failure is asked again too");
            Expect.equal(cache.size(), 0, "nothing held");
            look(cache, "z.test", 30, 0, h -> new InetAddress[]{ A });
            Expect.equal(cache.size(), 1, "an answer is held when only failures are not");
        });

        Harness.test("clearing forgets every name, and the next lookup asks again", () -> {
            AtomicInteger asked = new AtomicInteger();
            DnsCache cache = new DnsCache(() -> 0);
            DnsCache.Lookup lookup = h -> { asked.incrementAndGet(); return new InetAddress[]{ A }; };
            unchecked(() -> cache.lookup("a.test", 30, 5, lookup));
            unchecked(() -> cache.lookup("b.test", 30, 5, lookup));
            try { cache.lookup("c.test", 30, 5, h -> { throw new UnknownHostException("no"); }); } catch (UnknownHostException e) { /* expected */ }
            Expect.equal(cache.size(), 3, "two answers and a failure");
            Expect.equal(cache.clear(), 3, "clear says how many it forgot");
            Expect.equal(cache.size(), 0, "none left");
            Expect.equal(cache.clear(), 0, "clearing an empty cache");
            unchecked(() -> cache.lookup("a.test", 30, 5, lookup));
            Expect.equal(asked.get(), 3, "a.test was asked again");
            Expect.isTrue(unchecked(() -> { try { cache.lookup("c.test", 30, 5, h -> new InetAddress[]{ B }); return true; } catch (UnknownHostException e) { return false; } }),
                    "a failure that was forgotten no longer refuses the name");
        });

        Harness.test("names are the same whatever the case, and a caller cannot change what is kept", () -> {
            AtomicInteger asked = new AtomicInteger();
            DnsCache cache = new DnsCache(() -> 0);
            DnsCache.Lookup lookup = h -> { asked.incrementAndGet(); return new InetAddress[]{ A, B }; };
            InetAddress[] first = unchecked(() -> cache.lookup("App.TEST", 30, 5, lookup));
            first[0] = null;
            InetAddress[] second = unchecked(() -> cache.lookup("app.test", 30, 5, lookup));
            Expect.equal(asked.get(), 1, "App.TEST and app.test are one name");
            Expect.equal(second[0], A, "what was kept was not changed through what was returned");
            Expect.equal(second.length, 2, "all the addresses are kept");
        });

        Harness.test("a lookup cut short by an interrupt is not remembered as a failure", () -> {
            DnsCache cache = new DnsCache(() -> 0);
            Thread.currentThread().interrupt();
            try { cache.lookup("slow.test", 30, 60, h -> { throw new UnknownHostException("interrupted"); }); } catch (UnknownHostException e) { /* expected */ }
            finally { Thread.interrupted(); }
            Expect.equal(cache.size(), 0, "nothing held");
            Expect.equal(unchecked(() -> cache.lookup("slow.test", 30, 60, h -> new InetAddress[]{ A }))[0], A, "the next request looks again");
        });

        Harness.test("the cache cannot grow without limit", () -> {
            AtomicLong now = new AtomicLong(0);
            DnsCache cache = new DnsCache(now::get);
            DnsCache.Lookup lookup = h -> new InetAddress[]{ A };
            for (int i = 0; i < DnsCache.MAX_ENTRIES; i++) { int n = i; unchecked(() -> cache.lookup("h" + n + ".test", 1, 1, lookup)); }
            Expect.equal(cache.size(), DnsCache.MAX_ENTRIES, "full");
            now.addAndGet(2_000);
            unchecked(() -> cache.lookup("one-more.test", 30, 5, lookup));
            Expect.equal(cache.size(), 1, "the names that had expired went to make room");
            for (int i = 0; i < DnsCache.MAX_ENTRIES + 5; i++) { int n = i; unchecked(() -> cache.lookup("long" + n + ".test", 3_000, 5, lookup)); }
            Expect.isTrue(cache.size() <= DnsCache.MAX_ENTRIES, "names that have not expired are dropped when that is not enough: " + cache.size());
        });

        Harness.test("threads looking up one name get the same answer", () -> {
            DnsCache cache = new DnsCache(System::nanoTime);
            int threads = 16;
            CountDownLatch start = new CountDownLatch(1), done = new CountDownLatch(threads);
            List<InetAddress> got = java.util.Collections.synchronizedList(new ArrayList<>());
            for (int i = 0; i < threads; i++) {
                Thread t = new Thread(() -> {
                    try { start.await(); got.add(cache.lookup("shared.test", 30, 5, h -> new InetAddress[]{ A })[0]); }
                    catch (Exception e) { got.add(null); }
                    finally { done.countDown(); }
                });
                t.setDaemon(true);
                t.start();
            }
            start.countDown();
            unchecked(() -> { Expect.isTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS), "all finished"); return null; });
            Expect.equal(got.size(), threads, "every thread answered");
            for (InetAddress a : got) Expect.equal(a, A, "the same address");
            Expect.equal(cache.size(), 1, "held once");
        });

        Harness.test("the suite's name resolution goes through the cache, and Settings can clear it", () -> {
            Settings s = new Settings();
            try {
                NetworkConfig.bind(s);
                NetworkConfig.clearDnsCache();
                unchecked(() -> NetworkConfig.resolve("localhost"));
                Expect.equal(NetworkConfig.dnsCacheSize(), 1, "a lookup is kept");
                Expect.equal(NetworkConfig.clearDnsCache(), 1, "clearing says what it forgot");
                Expect.equal(NetworkConfig.dnsCacheSize(), 0, "and it is empty");
                s.set(NetworkConfig.DNS_OVERRIDES, "true\tpinned.test\t10.1.2.3\n");
                unchecked(() -> NetworkConfig.resolve("pinned.test"));
                Expect.equal(NetworkConfig.dnsCacheSize(), 0, "an override is not a lookup and is not kept");
            } finally { s.remove(NetworkConfig.DNS_OVERRIDES); NetworkConfig.clearDnsCache(); NetworkConfig.bind(null); }
        });

        Harness.test("Settings > Network > DNS has a button that clears the cache and says how many names went", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            Settings s = new Settings();
            try {
                NetworkConfig.bind(s);
                NetworkConfig.clearDnsCache();
                unchecked(() -> NetworkConfig.resolve("localhost"));
                javax.swing.JComponent[] page = new javax.swing.JComponent[1];
                javax.swing.SwingUtilities.invokeAndWait(() -> page[0] = osertsuite.ui.settings.NetworkPages.dns(new SuiteContext()));
                AbstractButton button = find(page[0], AbstractButton.class, b -> "Clear DNS cache".equals(b.getText()));
                Expect.notNull(button, "the button is on the page");
                // In the DNS resolution block, under the IP version choices, not in a block of its own.
                Expect.notNull(find(page[0], JLabel.class, l -> "DNS resolution".equals(l.getText())), "the block is called DNS resolution");
                Expect.equal(find(page[0], JLabel.class, l -> "DNS cache".equals(l.getText())), null, "there is no DNS cache block");
                AbstractButton ipv6 = find(page[0], AbstractButton.class, b -> "Prefer IPv6".equals(b.getText()));
                Container block = common(button, ipv6);
                Expect.isTrue(block != null && block != page[0], "the button shares a block with the IP version choices");
                Expect.equal(find(block, JLabel.class, l -> "Hostname resolution overrides".equals(l.getText())), null, "and that block is not the whole page");
                javax.swing.SwingUtilities.invokeAndWait(button::doClick);
                Expect.equal(NetworkConfig.dnsCacheSize(), 0, "the cache is empty after the click");
                Expect.notNull(find(page[0], JLabel.class, l -> "Cleared 1 name.".equals(l.getText())), "the page says what it did");
                javax.swing.SwingUtilities.invokeAndWait(button::doClick);
                Expect.notNull(find(page[0], JLabel.class, l -> "Cleared 0 names.".equals(l.getText())), "…and says so when there was nothing");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { NetworkConfig.clearDnsCache(); NetworkConfig.bind(null); }
        });
    }

    /** The nearest container holding both. */
    private static Container common(Component a, Component b) {
        for (Container c = a == null ? null : a.getParent(); c != null; c = c.getParent())
            if (b != null && javax.swing.SwingUtilities.isDescendingFrom(b, c)) return c;
        return null;
    }

    private static <T extends Component> T find(Container c, Class<T> type, java.util.function.Predicate<T> test) {
        for (Component k : c.getComponents()) {
            if (type.isInstance(k) && test.test(type.cast(k))) return type.cast(k);
            if (k instanceof Container kc) { T in = find(kc, type, test); if (in != null) return in; }
        }
        return null;
    }

    /** A lookup whose failure is not expected: it is thrown as an unchecked error. */
    private static InetAddress[] look(DnsCache cache, String host, int keep, int keepFailed, DnsCache.Lookup lookup) {
        return unchecked(() -> cache.lookup(host, keep, keepFailed, lookup));
    }

    private interface Throwing<T> { T get() throws Exception; }

    private static <T> T unchecked(Throwing<T> f) {
        try { return f.get(); } catch (RuntimeException e) { throw e; } catch (Exception e) { throw new RuntimeException(e); }
    }
}
