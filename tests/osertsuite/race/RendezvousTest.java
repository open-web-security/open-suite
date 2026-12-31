package osertsuite.race;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** The rendezvous: parties wait for each other, one thread releases them, and nobody waits for ever. */
public final class RendezvousTest {

    public void run() {
        Harness.suite("Rendezvous");

        Harness.test("every party parks, the actions run once each in index order, and all return", () -> {
            Rendezvous r = new Rendezvous(3, 5000);
            List<Integer> order = Collections.synchronizedList(new ArrayList<>());
            Thread[] ts = new Thread[3];
            AtomicInteger returned = new AtomicInteger();
            for (int i = 2; i >= 0; i--) {
                final int idx = i;
                ts[i] = new Thread(() -> {
                    try { r.park(idx, () -> order.add(idx)); returned.incrementAndGet(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                });
                ts[i].start();
            }
            join(ts);
            Expect.equal(order, List.of(0, 1, 2), "actions run in index order, once each");
            Expect.equal(returned.get(), 3, "every party returned");
        });

        Harness.test("nothing is released until the last party has arrived", () -> {
            Rendezvous r = new Rendezvous(2, 5000);
            AtomicInteger ran = new AtomicInteger();
            Thread a = new Thread(() -> { try { r.park(0, ran::incrementAndGet); } catch (InterruptedException ignored) { } });
            a.start();
            sleep(150);
            Expect.equal(ran.get(), 0, "one party alone releases nothing");
            Thread b = new Thread(() -> { try { r.park(1, ran::incrementAndGet); } catch (InterruptedException ignored) { } });
            b.start();
            join(a, b);
            Expect.equal(ran.get(), 2, "both actions ran after the second arrival");
        });

        Harness.test("a withdrawal lets the others go; withdrawing twice or after parking changes nothing", () -> {
            Rendezvous r = new Rendezvous(3, 5000);
            AtomicInteger ran = new AtomicInteger();
            Thread a = new Thread(() -> { try { r.park(0, ran::incrementAndGet); } catch (InterruptedException ignored) { } });
            Thread b = new Thread(() -> { try { r.park(1, ran::incrementAndGet); } catch (InterruptedException ignored) { } });
            a.start(); b.start();
            sleep(100);
            r.withdraw(2);
            r.withdraw(2);
            join(a, b);
            Expect.equal(ran.get(), 2, "the two parked parties were released");
            r.withdraw(0);
            Expect.equal(ran.get(), 2, "withdrawing after parking is ignored");
        });

        Harness.test("all parties withdrawn releases nothing and waits for nobody", () -> {
            Rendezvous r = new Rendezvous(2, 5000);
            r.withdraw(0);
            r.withdraw(1);
            Expect.isFalse(r.timedOut(), "no timeout");
        });

        Harness.test("abort wakes parked parties with Aborted and runs nothing", () -> {
            Rendezvous r = new Rendezvous(3, 5000);
            AtomicInteger ran = new AtomicInteger(), aborted = new AtomicInteger();
            CountDownLatch parked = new CountDownLatch(2);
            Thread[] ts = new Thread[2];
            for (int i = 0; i < 2; i++) {
                final int idx = i;
                ts[i] = new Thread(() -> {
                    try { parked.countDown(); r.park(idx, ran::incrementAndGet); }
                    catch (Rendezvous.Aborted e) { aborted.incrementAndGet(); }
                    catch (InterruptedException ignored) { }
                });
                ts[i].start();
            }
            try { parked.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            sleep(100);
            r.abort();
            join(ts);
            Expect.equal(aborted.get(), 2, "both parked parties were told");
            Expect.equal(ran.get(), 0, "nothing was released");
            boolean late = false;
            try { r.park(2, ran::incrementAndGet); } catch (Rendezvous.Aborted e) { late = true; } catch (InterruptedException ignored) { }
            Expect.isTrue(late, "a party arriving after the abort is refused at once");
        });

        Harness.test("on timeout those parked are released and a late party is refused", () -> {
            Rendezvous r = new Rendezvous(2, 200);
            AtomicInteger ran = new AtomicInteger();
            Thread a = new Thread(() -> { try { r.park(0, ran::incrementAndGet); } catch (InterruptedException ignored) { } });
            a.start();
            join(a);
            Expect.equal(ran.get(), 1, "the parked party was released at the limit");
            Expect.isTrue(r.timedOut(), "the timeout is reported");
            boolean refused = false;
            try { r.park(1, ran::incrementAndGet); } catch (Rendezvous.Aborted e) { refused = true; } catch (InterruptedException ignored) { }
            Expect.isTrue(refused, "the late party is refused");
            Expect.equal(ran.get(), 1, "the late action never ran");
        });

        Harness.test("the release time of each released party is recorded", () -> {
            Rendezvous r = new Rendezvous(2, 5000);
            Thread a = new Thread(() -> { try { r.park(0, () -> { }); } catch (InterruptedException ignored) { } });
            Thread b = new Thread(() -> { try { r.park(1, () -> { }); } catch (InterruptedException ignored) { } });
            a.start(); b.start();
            join(a, b);
            long[] at = r.releasedAt();
            Expect.isTrue(at[0] != 0 && at[1] != 0 && at[0] <= at[1], "both stamped, in index order");
        });
    }

    private static void join(Thread... ts) {
        for (Thread t : ts) {
            try { t.join(5000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            Expect.isFalse(t.isAlive(), "thread finished");
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
