package osertsuite.core;

/** Called once before a send begins; it may wait, for example so that several sends start together. */
@FunctionalInterface
public interface StartGate {
    void await() throws InterruptedException;
}
