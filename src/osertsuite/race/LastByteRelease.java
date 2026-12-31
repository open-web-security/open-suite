package osertsuite.race;

import osertsuite.core.HttpMode;
import osertsuite.core.RequestWriter;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HTTP/1: every request is written except its last byte, then it waits; when all are ready the last
 * bytes are written one after another in a tight loop. The server cannot begin on a request before its
 * last byte, so all begin within microseconds of each other.
 */
public final class LastByteRelease implements ReleaseStrategy {

    /** How many bytes are held back: one. */
    private static final int HELD = 1;

    @Override public String id() { return "last-byte"; }
    @Override public String title() { return "Last byte"; }
    @Override public String help() {
        return "Opens every connection first, sends all but the last byte of each request, then sends the last bytes together. HTTP/1 only.";
    }
    @Override public boolean supports(HttpMode mode) { return mode == HttpMode.HTTP_1; }

    @Override public Hold hold(Rendezvous rendezvous, int index) {
        AtomicBoolean used = new AtomicBoolean();
        RequestWriter writer = (out, request) -> {
            // A hold serves one exchange; a resend, a redirect or a request too short to split is written at once.
            if (request.length <= HELD || !used.compareAndSet(false, true)) {
                rendezvous.withdraw(index);
                out.write(request);
                return;
            }
            int cut = request.length - HELD;
            out.write(request, 0, cut);
            out.flush();
            IOException[] failed = new IOException[1];
            try {
                rendezvous.park(index, () -> {
                    try { out.write(request, cut, HELD); out.flush(); }
                    catch (IOException e) { failed[0] = e; }
                });
            } catch (Rendezvous.Aborted e) {
                throw new IOException("the group was not sent: the others did not get ready in time, or it was cancelled");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("cancelled");
            }
            if (failed[0] != null) throw failed[0];
        };
        return new Hold(writer, null);
    }
}
