package osertsuite.race;

import osertsuite.core.HttpMode;
import osertsuite.core.StartGate;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Any protocol: every send waits before it begins and all begin together. Connections are made after the
 * release, so the spread is wider than for {@link LastByteRelease}; it is the way for HTTP/2, whose
 * framing the Java client owns.
 */
public final class StartTogether implements ReleaseStrategy {

    @Override public String id() { return "start-together"; }
    @Override public String title() { return "Start together"; }
    @Override public String help() {
        return "Starts all requests at the same moment, then each connects and sends. Works for HTTP/1 and HTTP/2, but is not a single packet.";
    }
    @Override public boolean supports(HttpMode mode) { return true; }
    @Override public boolean measuresRelease() { return false; }

    @Override public Hold hold(Rendezvous rendezvous, int index) {
        AtomicBoolean used = new AtomicBoolean();
        StartGate gate = () -> {
            if (!used.compareAndSet(false, true)) return;
            try { rendezvous.park(index, () -> { }); }
            catch (Rendezvous.Aborted e) { throw new InterruptedException("cancelled"); }
        };
        return new Hold(null, gate);
    }
}
