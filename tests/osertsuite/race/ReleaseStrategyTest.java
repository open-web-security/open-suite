package osertsuite.race;

import osertsuite.core.HttpMode;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The release strategies: the contract every one keeps, and what the last-byte one does on the wire. */
public final class ReleaseStrategyTest {

    /** Records what is written and flushed, in order. */
    private static final class Wire extends OutputStream {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final List<String> events = new ArrayList<>();
        @Override public synchronized void write(int b) { bytes.write(b); events.add("w1"); }
        @Override public synchronized void write(byte[] b, int off, int len) { bytes.write(b, off, len); events.add("w" + len); }
        @Override public synchronized void flush() { events.add("flush"); }
        synchronized byte[] sent() { return bytes.toByteArray(); }
    }

    /** One request's thread: what the client does with a hold (gate first, then the writer). */
    private static Thread party(ReleaseStrategy s, Rendezvous r, int index, byte[] request, Wire wire, Throwable[] failure) {
        Hold h = s.hold(r, index);
        Thread t = new Thread(() -> {
            try {
                if (h.gate() != null) h.gate().await();
                if (h.writer() != null) h.writer().write(wire, request);
                else wire.write(request);
            } catch (Throwable e) { failure[0] = e; }
        }, "party-" + index);
        t.setDaemon(true);
        return t;
    }

    private static byte[] request(int n) {
        return ("GET /" + n + " HTTP/1.1\r\nHost: x\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static void join(Thread... ts) {
        for (Thread t : ts) {
            try { t.join(5000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            Expect.isFalse(t.isAlive(), t.getName() + " finished");
        }
    }

    public void run() {
        Harness.suite("release strategies");

        for (ReleaseStrategy s : ReleaseStrategy.all()) {
            String name = s.title();

            Harness.test(name + ": every request is written whole, once and in order, and all return", () -> {
                Rendezvous r = new Rendezvous(3, 5000);
                Wire[] wires = {new Wire(), new Wire(), new Wire()};
                Thread[] ts = new Thread[3];
                for (int i = 0; i < 3; i++) { ts[i] = party(s, r, i, request(i), wires[i], new Throwable[1]); }
                for (Thread t : ts) t.start();
                join(ts);
                for (int i = 0; i < 3; i++) Expect.isTrue(Arrays.equals(wires[i].sent(), request(i)), "request " + i + " arrived whole and once");
                Expect.isFalse(r.timedOut(), "nobody waited for the limit");
            });

            Harness.test(name + ": a party that withdraws does not strand the others", () -> {
                Rendezvous r = new Rendezvous(3, 5000);
                Wire a = new Wire(), b = new Wire();
                Thread ta = party(s, r, 0, request(0), a, new Throwable[1]);
                Thread tb = party(s, r, 1, request(1), b, new Throwable[1]);
                ta.start(); tb.start();
                sleep(100);
                r.withdraw(2);
                join(ta, tb);
                Expect.isTrue(Arrays.equals(a.sent(), request(0)) && Arrays.equals(b.sent(), request(1)), "both were sent whole");
                Expect.isFalse(r.timedOut(), "no timeout");
            });

            Harness.test(name + ": a request is not held past the limit when the others never come", () -> {
                Rendezvous r = new Rendezvous(2, 300);
                Wire a = new Wire();
                Thread ta = party(s, r, 0, request(0), a, new Throwable[1]);
                ta.start();
                join(ta);
                Expect.isTrue(r.timedOut(), "the limit ended the wait");
                Expect.isTrue(Arrays.equals(a.sent(), request(0)), "the waiting request was still sent whole");
            });

            Harness.test(name + ": support is stated honestly", () -> {
                Expect.isTrue(s.supports(HttpMode.HTTP_1), "HTTP/1 is supported");
                Expect.isFalse(s.title().isBlank() || s.help().isBlank() || s.id().isBlank(), "it has a name and a help text");
            });
        }

        Harness.test("last byte: all but the last byte is written and flushed before waiting, the last after the release", () -> {
            ReleaseStrategy s = new LastByteRelease();
            Rendezvous r = new Rendezvous(2, 5000);
            byte[] req = request(0);
            Wire a = new Wire(), b = new Wire();
            Thread ta = party(s, r, 0, req, a, new Throwable[1]);
            ta.start();
            sleep(200);
            Expect.isTrue(Arrays.equals(a.sent(), Arrays.copyOf(req, req.length - 1)), "only the head was sent while waiting");
            Expect.equal(a.events.get(a.events.size() - 1), "flush", "and it was flushed");
            Thread tb = party(s, r, 1, request(1), b, new Throwable[1]);
            tb.start();
            join(ta, tb);
            Expect.isTrue(Arrays.equals(a.sent(), req), "the last byte followed after the release");
            Expect.isTrue(Arrays.equals(b.sent(), request(1)), "and the other request was whole");
        });

        Harness.test("last byte: a one-byte or empty request is written at once and does not hold the others", () -> {
            ReleaseStrategy s = new LastByteRelease();
            Rendezvous r = new Rendezvous(3, 5000);
            Wire a = new Wire(), b = new Wire(), c = new Wire();
            Thread ta = party(s, r, 0, new byte[]{'x'}, a, new Throwable[1]);
            Thread tb = party(s, r, 1, new byte[0], b, new Throwable[1]);
            Thread tc = party(s, r, 2, request(2), c, new Throwable[1]);
            ta.start(); tb.start(); tc.start();
            join(ta, tb, tc);
            Expect.equal(a.sent().length, 1, "the one-byte request went");
            Expect.equal(b.sent().length, 0, "the empty one wrote nothing");
            Expect.isTrue(Arrays.equals(c.sent(), request(2)), "the normal one went whole");
            Expect.isFalse(r.timedOut(), "nobody waited for the limit");
        });

        Harness.test("last byte: a hold serves one exchange; a second write goes straight out", () -> {
            ReleaseStrategy s = new LastByteRelease();
            Rendezvous r = new Rendezvous(1, 5000);
            Hold h = s.hold(r, 0);
            Wire w = new Wire();
            byte[] req = request(0);
            try {
                h.writer().write(w, req);
                h.writer().write(w, req);
            } catch (IOException e) { throw new RuntimeException(e); }
            Expect.equal(w.sent().length, req.length * 2, "both writes completed, the second without waiting");
        });

        Harness.test("last byte: a write failing at the release is reported to its own request", () -> {
            ReleaseStrategy s = new LastByteRelease();
            Rendezvous r = new Rendezvous(1, 5000);
            byte[] req = request(0);
            OutputStream broken = new OutputStream() {
                int calls;
                @Override public void write(int b) throws IOException { throw new IOException("reset"); }
                @Override public void write(byte[] b, int off, int len) throws IOException { if (++calls > 1) throw new IOException("reset"); }
            };
            Throwable[] got = new Throwable[1];
            try { s.hold(r, 0).writer().write(broken, req); } catch (Throwable e) { got[0] = e; }
            Expect.isTrue(got[0] instanceof IOException && "reset".equals(got[0].getMessage()), "the failure reaches the caller: " + got[0]);
        });

        Harness.test("start together: the gate waits for the others and the writer is left alone", () -> {
            ReleaseStrategy s = new StartTogether();
            Rendezvous r = new Rendezvous(2, 5000);
            Hold h = s.hold(r, 0);
            Expect.isNull(h.writer(), "no writer");
            Expect.notNull(h.gate(), "a gate");
            Expect.isTrue(s.supports(HttpMode.HTTP_2) && s.supports(HttpMode.AUTO), "every protocol is supported");
            Expect.isFalse(new LastByteRelease().supports(HttpMode.HTTP_2), "last byte is HTTP/1 only");
        });
    }
}
