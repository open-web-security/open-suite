package osertsuite.engine;

import osertsuite.gate.PointFailures;
import osertsuite.gate.PointPolicy;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * An insertion point that keeps failing: how the engine's add-on counts the probes of each point that were sent and got no
 * answer, and leaves a point out of the checks that follow once it has failed too many times in a row.
 */
public final class PointFailuresTest {

    private static final int QUERY = PointPolicy.QUERY;

    private static String key(String name) { return PointFailures.key("GET http://a/x", QUERY, name); }

    /** One probe of a point: set up, sent, and answered or not; the next probe on the thread settles it. */
    private static void probe(PointFailures f, String point, boolean answered) {
        Object msg = new Object();
        f.probe(point, msg);
        f.sent(msg);
        if (answered) f.answered(msg);
    }

    public void run() {
        Harness.suite("insertion points that keep failing");

        Harness.test("a point is blocked once it has failed as many probes in a row as asked, and not before", () -> {
            PointFailures f = new PointFailures();
            String id = key("id");
            for (int i = 0; i < 3; i++) probe(f, id, false);
            probe(f, key("other"), true);                       // settles the third probe of id
            Expect.isFalse(f.blocked(id, 4), "three failures are not four");
            Expect.isTrue(f.blocked(id, 3), "but they are three");
            Expect.isFalse(f.blocked(id, 0), "a limit of 0 blocks nothing");
        });

        Harness.test("an answer ends the run: the failures count again from none", () -> {
            PointFailures f = new PointFailures();
            String id = key("id");
            probe(f, id, false); probe(f, id, false); probe(f, id, true); probe(f, id, false);
            probe(f, key("other"), true);
            Expect.isFalse(f.blocked(id, 2), "one failure since the answer");
            Expect.equal(f.streak(id), 1, "a run of one");
        });

        Harness.test("a probe that was never sent counts for nothing, either way", () -> {
            PointFailures f = new PointFailures();
            String id = key("id");
            for (int i = 0; i < 5; i++) f.probe(id, new Object());   // set up, never sent
            probe(f, key("other"), true);
            Expect.equal(f.streak(id), 0, "no failures");
            probe(f, id, false); probe(f, id, false);
            f.probe(id, new Object());                                // one more set up and dropped
            probe(f, key("other"), true);
            Expect.equal(f.streak(id), 2, "only the two that were sent and unanswered");
        });

        Harness.test("a probe is judged when the same thread starts the next one, not before", () -> {
            PointFailures f = new PointFailures();
            String id = key("id");
            Object m = new Object();
            f.probe(id, m); f.sent(m);
            Expect.equal(f.streak(id), 0, "the request may still be answered");
            f.answered(m);
            f.probe(key("next"), new Object());
            Expect.equal(f.streak(id), 0, "it was answered");
        });

        Harness.test("what one thread sends does not settle another's probes", () -> {
            PointFailures f = new PointFailures();
            String id = key("id");
            Object m = new Object();
            f.probe(id, m); f.sent(m);
            Thread t = new Thread(() -> { probe(f, key("elsewhere"), true); probe(f, key("elsewhere"), true); });
            t.start();
            try { t.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            Expect.equal(f.streak(id), 0, "the other thread's probes did not end this one's");
            probe(f, key("same-thread"), true);
            Expect.equal(f.streak(id), 1, "its own thread's next probe did");
        });

        Harness.test("an answer to a message that is not the thread's last probe changes nothing", () -> {
            PointFailures f = new PointFailures();
            String id = key("id");
            Object m = new Object();
            f.probe(id, m); f.sent(m);
            f.answered(new Object());
            probe(f, key("x"), true);
            Expect.equal(f.streak(id), 1, "still a failure");
        });

        Harness.test("the points remembered are bounded, the least recently met forgotten first", () -> {
            PointFailures f = new PointFailures();
            for (int i = 0; i < PointFailures.MOST_TRACKED + 500; i++) probe(f, key("p" + i), false);
            probe(f, key("end"), true);
            Expect.isTrue(f.tracked() <= PointFailures.MOST_TRACKED, "no more than the most: " + f.tracked());
        });

        Harness.test("a rule that begins judges the thread's last probe first: failed probes are not one more than asked", () -> {
            PointPolicy p = new PointPolicy();
            p.set(PointPolicy.Setting.checked(0, 0, 0, false, 2));
            String request = "GET http://a/x";
            String only = PointFailures.key(request, QUERY, "only");
            for (int i = 0; i < 2; i++) {
                Expect.equal(p.begin(request).keep(QUERY, List.of("only")), List.of(0), "probe " + (i + 1) + " is still allowed");
                p.failures().settle();                       // what the rule's beginning does before it asks for its points
                Object m = new Object();
                p.failures().probe(only, m); p.failures().sent(m);
            }
            p.failures().settle();
            Expect.equal(p.begin(request).keep(QUERY, List.of("only")), List.of(), "after two failures the next rule leaves it out");
        });

        Harness.test("a probe left over from before a new scan is not counted into it, and not judged by another thread's work", () -> {
            PointPolicy p = new PointPolicy();
            p.set(PointPolicy.Setting.checked(0, 0, 0, false, 1));
            String id = PointFailures.key("GET /a", QUERY, "id");
            Object m = new Object();
            p.failures().probe(id, m); p.failures().sent(m);       // sent, never answered: the scan was stopped
            p.set(PointPolicy.Setting.checked(0, 0, 0, false, 1)); // the next scan asks again
            p.failures().settle();
            Expect.equal(p.failures().streak(id), 0, "the old probe is dropped");
            Expect.equal(p.begin("GET /a").keep(QUERY, List.of("id")), List.of(0), "the point is used");
        });

        Harness.test("a run of failures ends when the point has not failed for a while, so a short outage does not leave a point out for the rest of the scan", () -> {
            long[] now = { 1_000_000_000L };
            PointFailures f = new PointFailures(() -> now[0]);
            String id = key("id");
            probe(f, id, false); probe(f, id, false);
            probe(f, key("x"), true);
            Expect.isTrue(f.blocked(id, 2), "blocked at once");
            now[0] += PointFailures.FORGIVE_AFTER_NANOS - 1;
            Expect.isTrue(f.blocked(id, 2), "still, just before");
            now[0] += 2;
            Expect.isFalse(f.blocked(id, 2), "forgiven after a while");
            Expect.equal(f.streak(id), 0, "from none");
            probe(f, id, false);
            probe(f, key("x"), true);
            Expect.equal(f.streak(id), 1, "and counting again from one");
        });

        Harness.test("the last message of a probe is not kept alive by the thread that made it", () -> {
            PointFailures f = new PointFailures();
            Object m = new Object();
            java.lang.ref.WeakReference<Object> ref = new java.lang.ref.WeakReference<>(m);
            f.probe(key("id"), m);
            m = null;
            for (int i = 0; i < 20 && ref.get() != null; i++) { System.gc(); try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
            Expect.isNull(ref.get(), "it can be collected");
        });

        Harness.test("the setting for failing checks is checked, and is a limit by itself", () -> {
            Expect.isTrue(PointPolicy.Setting.checked(0, 0, 0, false, 2).limits(), "failChecks alone limits");
            Expect.isFalse(PointPolicy.Setting.checked(0, 0, 0, false, 0).limits(), "0 does not");
            boolean refused = false;
            try { PointPolicy.Setting.checked(0, 0, 0, false, -1); } catch (IllegalArgumentException e) { refused = true; }
            Expect.isTrue(refused, "a negative number");
            refused = false;
            try { PointPolicy.Setting.checked(0, 0, 0, false, PointPolicy.Setting.MOST + 1); } catch (IllegalArgumentException e) { refused = true; }
            Expect.isTrue(refused, "a number past the most");
        });

        Harness.test("a point that has failed too often is left out of the next request's points, only that one", () -> {
            PointPolicy p = new PointPolicy();
            p.set(PointPolicy.Setting.checked(0, 0, 0, false, 2));
            String request = "GET http://a/x";
            probe(p.failures(), PointFailures.key(request, QUERY, "slow"), false);
            probe(p.failures(), PointFailures.key(request, QUERY, "slow"), false);
            probe(p.failures(), PointFailures.key(request, QUERY, "fine"), true);
            Expect.equal(p.begin(request).keep(QUERY, List.of("fine", "slow", "other")), List.of(0, 2), "slow is left out");
            Expect.equal(p.begin("GET http://a/y").keep(QUERY, List.of("fine", "slow")), List.of(0, 1), "in another request it is not");
            Expect.equal(p.begin(request).keep(PointPolicy.COOKIE, List.of("slow")), List.of(0), "nor as another kind of point");
        });

        Harness.test("asking for the setting again starts the counts afresh, and a setting without the limit counts nothing", () -> {
            PointPolicy p = new PointPolicy();
            p.set(PointPolicy.Setting.checked(0, 0, 0, false, 1));
            String id = PointFailures.key("GET /a", QUERY, "id");
            probe(p.failures(), id, false);
            probe(p.failures(), key("z"), true);
            Expect.isTrue(p.failures().blocked(id, 1), "blocked");
            p.set(PointPolicy.Setting.checked(0, 0, 0, false, 1));
            Expect.equal(p.begin("GET /a").keep(QUERY, List.of("id")), List.of(0), "a new scan starts without it");
            p.set(PointPolicy.Setting.OFF);
            Expect.equal(p.begin("GET /a").keep(QUERY, List.of("id")), List.of(0), "and with no limit, none is left out");
        });
    }
}
