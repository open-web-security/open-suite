package osertsuite.locator;

import osertsuite.core.LogEntry;
import osertsuite.core.MessageStore;
import osertsuite.locator.LocatorSearch.Hit;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Feeds the traffic to the {@link Watch}es. The store tells it of each item under its own lock, so all that is done there is to
 * put the item in a queue; a thread of its own takes them out and lets each watch look. When the watches cannot keep up,
 * items are skipped and counted, never held without limit.
 */
public final class LocatorWatcher implements MessageStore.Listener {

    /** Most items waiting to be looked at. */
    static final int QUEUE_SIZE = 10_000;

    private final BlockingQueue<LogEntry> queue = new ArrayBlockingQueue<>(QUEUE_SIZE);
    private final List<Watch> watches = new CopyOnWriteArrayList<>();
    private final Predicate<LogEntry> inScope;
    private final BiConsumer<Watch, Hit> found;
    private final Consumer<LogEntry> forgotten;
    private final AtomicLong skipped = new AtomicLong();
    private volatile Thread worker;

    /**
     * @param inScope whether an item is in the suite's scope, for the watches that look only at that
     * @param found   told, on the watcher's own thread, of every hit a watch makes or changes
     * @param forgotten told when the history lets an item go, so the watches have dropped it (the item), or was replaced whole and the
     *                  watches have dropped everything (null); on the thread that changed the history
     */
    public LocatorWatcher(Predicate<LogEntry> inScope, BiConsumer<Watch, Hit> found, Consumer<LogEntry> forgotten) {
        this.inScope = inScope;
        this.found = found;
        this.forgotten = forgotten;
    }

    /** Start looking at what is added from now on. */
    public synchronized void start(MessageStore store) {
        if (worker != null) return;                                  // already running
        store.addListener(this);
        Thread t = new Thread(this::run, "locator-watch");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    /** Stop the thread and drop what was waiting. */
    public synchronized void stop(MessageStore store) {
        store.removeListener(this);
        Thread t = worker;
        worker = null;
        if (t != null) t.interrupt();
        queue.clear();
    }

    public void add(Watch w) { watches.add(w); }
    public void remove(Watch w) { watches.remove(w); }
    List<Watch> watches() { return List.copyOf(watches); }

    /** How many items were not looked at because the watches were behind. */
    public long skipped() { return skipped.get(); }

    @Override public void entryAdded(LogEntry e) { enqueue(e); }
    @Override public void entryUpdated(LogEntry e) { enqueue(e); }

    @Override public void joined(List<LogEntry> more) { for (LogEntry e : more) enqueue(e); }

    @Override public void entryRemoved(LogEntry e) {
        for (Watch w : watches) w.forget(e);
        forgotten.accept(e);
    }

    @Override public void reloaded(List<LogEntry> all) {
        queue.clear();
        for (Watch w : watches) w.clear();
        forgotten.accept(null);
    }

    private void enqueue(LogEntry e) {
        if (!watches.isEmpty() && !queue.offer(e)) skipped.incrementAndGet();
    }

    private void run() {
        try {
            while (!Thread.currentThread().isInterrupted()) process(queue.take());
        } catch (InterruptedException stopped) { /* asked to stop */ }
    }

    /** Let every watch look at the item. Public to the package so a test can feed it without the thread. */
    void process(LogEntry e) {
        for (Watch w : watches) {
            Hit hit = w.consider(e, inScope);
            if (hit != null) found.accept(w, hit);
        }
    }

    /** How many items are waiting. */
    int waiting() { return queue.size(); }
}
