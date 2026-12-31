package osertsuite.engine;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The engine's request history as the scans driven on it read it. There is
 * one read position for the engine, and the records are read once: every
 * batch is offered to every scan running at the time, and each takes what
 * belongs to it. Without that, whichever scan read a batch kept its own
 * records and the others' were lost to them.
 */
final class EngineHistory {
    /** The number of the last record read, or a count of records with an add-on older than the history view. */
    final AtomicInteger cursor = new AtomicInteger();
    /** Held while a batch is read and offered round, so no batch is fetched twice. */
    final ReentrantLock reading = new ReentrantLock();
    /** The scans running now, each offered every record read. */
    final CopyOnWriteArrayList<ZapScanner> readers = new CopyOnWriteArrayList<>();
}
