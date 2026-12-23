package opensuite.core;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Listeners are told of entries in list order, and a slow listener holds up
 * nobody who only records, reads or counts the history.
 */
public final class MessageStoreListenerTest {

    private static final HttpService SVC = new HttpService("example.com", 80, false);

    private static LogEntry entry(String tool, String path) {
        return new LogEntry(tool, SVC, new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: example.com\r\n\r\n")));
    }

    private static MessageStore.Listener added(java.util.function.Consumer<LogEntry> onAdd) {
        return new MessageStore.Listener() {
            @Override public void entryAdded(LogEntry e) { onAdd.accept(e); }
            @Override public void entryUpdated(LogEntry e) {}
        };
    }

    public void run() {
        Harness.suite("message store listeners");

        Harness.test("a single thread's add has been heard when add returns", () -> {
            MessageStore store = new MessageStore();
            List<LogEntry> heard = new ArrayList<>();
            store.addListener(added(heard::add));
            LogEntry a = entry("proxy", "/a"), b = entry("proxy", "/b");
            store.add(a);
            Expect.equal(heard.size(), 1, "heard before add returned");
            store.add(b);
            Expect.isTrue(heard.get(0) == a && heard.get(1) == b, "in order");
        });

        Harness.test("a slow listener does not stop another thread from reading or counting", () -> {
            MessageStore store = new MessageStore();
            CountDownLatch inListener = new CountDownLatch(1), release = new CountDownLatch(1);
            store.addListener(added(e -> {
                inListener.countDown();
                try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}
            }));
            Thread adder = new Thread(() -> store.add(entry("proxy", "/slow")));
            adder.start();
            try {
                Expect.isTrue(inListener.await(5, TimeUnit.SECONDS), "the listener was reached");
                long t0 = System.nanoTime();
                int size = store.size();
                store.all();
                long ms = (System.nanoTime() - t0) / 1_000_000;
                Expect.equal(size, 1, "the entry is already in the list");
                Expect.isTrue(ms < 1000, "reading the store waited " + ms + " ms behind a listener");
            } catch (InterruptedException ex) { throw new RuntimeException(ex); }
            finally { release.countDown(); join(adder); }
        });

        Harness.test("a slow listener does not hold up the adds of other threads", () -> {
            MessageStore store = new MessageStore();
            CountDownLatch inListener = new CountDownLatch(1), release = new CountDownLatch(1);
            AtomicInteger heard = new AtomicInteger();
            store.addListener(added(e -> {
                heard.incrementAndGet();
                inListener.countDown();
                try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}
            }));
            Thread first = new Thread(() -> store.add(entry("proxy", "/first")));
            first.start();
            try {
                Expect.isTrue(inListener.await(5, TimeUnit.SECONDS), "the listener was reached");
                long t0 = System.nanoTime();
                Thread[] others = new Thread[4];
                for (int i = 0; i < others.length; i++) {
                    int n = i;
                    others[i] = new Thread(() -> store.add(entry("proxy", "/o" + n)));
                    others[i].start();
                }
                for (Thread t : others) t.join(3000);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                for (Thread t : others) Expect.isFalse(t.isAlive(), "an add was still waiting after " + ms + " ms");
                Expect.equal(store.size(), 5, "every entry recorded");
            } catch (InterruptedException ex) { throw new RuntimeException(ex); }
            finally { release.countDown(); join(first); }
            Expect.equal(heard.get(), 5, "and every entry still reaches the listener");
        });

        Harness.test("many threads: every listener hears every entry once, in list order", () -> {
            MessageStore store = new MessageStore();
            List<LogEntry> one = Collections.synchronizedList(new ArrayList<>());
            List<LogEntry> two = Collections.synchronizedList(new ArrayList<>());
            store.addListener(added(one::add));
            store.addListener(added(two::add));
            int threads = 8, each = 300;
            Thread[] ts = new Thread[threads];
            for (int t = 0; t < threads; t++) {
                int n = t;
                ts[t] = new Thread(() -> { for (int i = 0; i < each; i++) store.add(entry("proxy", "/t" + n + "/" + i)); });
                ts[t].start();
            }
            for (Thread t : ts) join(t);
            waitFor(() -> one.size() == threads * each && two.size() == threads * each);
            List<LogEntry> list = store.all();
            Expect.equal(list.size(), threads * each, "all recorded");
            Expect.isTrue(list.equals(new ArrayList<>(one)), "listener one heard the list order");
            Expect.isTrue(list.equals(new ArrayList<>(two)), "listener two heard the list order");
        });

        Harness.test("a listener that throws does not stop the others or the next add", () -> {
            MessageStore store = new MessageStore();
            List<LogEntry> heard = new ArrayList<>();
            store.addListener(added(e -> { throw new IllegalStateException("broken listener"); }));
            store.addListener(added(heard::add));
            try { store.add(entry("proxy", "/a")); } catch (RuntimeException ignore) {}
            try { store.add(entry("proxy", "/b")); } catch (RuntimeException ignore) {}
            Expect.equal(heard.size(), 2, "the second listener still hears both");
            Expect.equal(store.size(), 2, "both recorded");
        });

        Harness.test("a listener that adds from inside the callback is heard in order, once", () -> {
            MessageStore store = new MessageStore();
            List<String> heard = new ArrayList<>();
            boolean[] again = {true};
            store.addListener(added(e -> {
                heard.add(new String(e.request().raw()).split(" ")[1]);
                if (again[0]) { again[0] = false; store.add(entry("proxy", "/inner")); }
            }));
            store.add(entry("proxy", "/outer"));
            Expect.equal(heard.toString(), "[/outer, /inner]", "both heard, outer first");
        });

        Harness.test("an update or a reload is heard behind the adds that came before it", () -> {
            MessageStore store = new MessageStore();
            CountDownLatch inListener = new CountDownLatch(1), release = new CountDownLatch(1);
            List<String> events = Collections.synchronizedList(new ArrayList<>());
            store.addListener(new MessageStore.Listener() {
                @Override public void entryAdded(LogEntry e) {
                    events.add("add");
                    inListener.countDown();
                    try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignore) {}
                }
                @Override public void entryUpdated(LogEntry e) { events.add("update"); }
                @Override public void reloaded(List<LogEntry> all) { events.add("reload"); }
            });
            LogEntry first = entry("proxy", "/1"), second = entry("proxy", "/2");
            Thread slow = new Thread(() -> store.add(first));
            slow.start();
            try {
                Expect.isTrue(inListener.await(5, TimeUnit.SECONDS), "a thread is inside the listener");
                store.add(second);                       // queued behind the slow add
                store.updated(second);
                store.replaceAll(new ArrayList<>(List.of(first)));
                Expect.equal(events.toString(), "[add]", "nothing overtook the add being heard");
            } catch (InterruptedException ex) { throw new RuntimeException(ex); }
            finally { release.countDown(); join(slow); }
            waitFor(() -> events.size() == 4);
            Expect.equal(events.toString(), "[add, add, update, reload]", "in the order they happened");
        });

        Harness.test("a listener that fails with an Error does not skip the others", () -> {
            MessageStore store = new MessageStore();
            List<LogEntry> heard = new ArrayList<>();
            store.addListener(added(e -> { throw new NoClassDefFoundError("opensuite/Gone"); }));
            store.addListener(added(heard::add));
            store.add(entry("proxy", "/a"));
            Expect.equal(heard.size(), 1, "the second listener still hears it");
        });

        Harness.test("evicted audit probes are announced after the add that evicted them", () -> {
            MessageStore store = new MessageStore();
            List<String> events = new ArrayList<>();
            store.addListener(new MessageStore.Listener() {
                @Override public void entryAdded(LogEntry e) { events.add("add"); }
                @Override public void entryUpdated(LogEntry e) {}
                @Override public void entryRemoved(LogEntry e) { events.add("remove"); }
            });
            store.setAuditCapBytes(200);
            store.add(entry("audit", "/1"));
            store.add(entry("audit", "/2"));
            Expect.equal(events.toString(), "[add, add, remove]", "the second add pushed the first out");
        });
    }

    private static void join(Thread t) {
        try { t.join(15000); } catch (InterruptedException ex) { throw new RuntimeException(ex); }
    }

    private static void waitFor(java.util.function.BooleanSupplier done) {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!done.getAsBoolean() && System.nanoTime() < end) {
            try { Thread.sleep(5); } catch (InterruptedException ex) { throw new RuntimeException(ex); }
        }
    }
}
