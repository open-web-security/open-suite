package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** Tests the request count shown for an attack's payload sets. */
public final class AttackTypeCountTest {

    public void run() {
        Harness.suite("intruder request count");

        Harness.test("a cluster bomb too big for a long does not wrap round to a small or negative count", () -> {
            // Four positions, each with a full payload set (PayloadGenerator.CAP = 100,000): 10^20 requests.
            int cap = PayloadGenerator.CAP;
            long n = AttackType.CLUSTER_BOMB.requestCount(4, new int[]{cap, cap, cap, cap});
            // The true count (10^20) is beyond a long, so the only honest answer is to saturate.
            Expect.isTrue(n == Long.MAX_VALUE, "4 x 100,000 payloads: got " + n);
            long m = AttackType.CLUSTER_BOMB.requestCount(8, new int[]{cap, cap, cap, cap, cap, cap, cap, cap});
            Expect.isTrue(m == Long.MAX_VALUE, "8 x 100,000 payloads: got " + m);
        });
    }
}
