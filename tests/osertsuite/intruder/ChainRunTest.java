package osertsuite.intruder;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Tests the loop that sends a chain of payloads, each taken from the answer to the one before. */
public final class ChainRunTest {

    private static HttpMessage answer(String body) {
        return new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
    }

    /** A chain over a fixed list of payloads: the next one is the next in the list, whatever the answer says. */
    private static PayloadChain over(int limit, String... payloads) {
        int[] at = {0};
        return new PayloadChain() {
            @Override public String first() { return payloads.length == 0 ? null : payloads[at[0]]; }
            @Override public String next(HttpMessage a) { return ++at[0] < payloads.length ? payloads[at[0]] : null; }
            @Override public int limit() { return limit; }
            @Override public PayloadChain again() { return over(limit, payloads); }
        };
    }

    public void run() {
        Harness.suite("payload chain run");

        Harness.test("the chain ends when no next payload is found, having sent each one", () -> {
            List<String> sent = new ArrayList<>();
            ChainRun.Ran r = ChainRun.run(over(10, "a", "b", "c"), p -> { sent.add(p); return answer("x"); }, () -> false);
            Expect.equal(sent, List.of("a", "b", "c"), "sent in order");
            Expect.equal(r.end(), ChainRun.End.NOTHING_FOUND, "end");
            Expect.equal(r.sent(), 3, "count");
        });

        Harness.test("the chain ends at the limit", () -> {
            List<String> sent = new ArrayList<>();
            ChainRun.Ran r = ChainRun.run(over(2, "a", "b", "c"), p -> { sent.add(p); return answer("x"); }, () -> false);
            Expect.equal(sent, List.of("a", "b"), "two sent");
            Expect.equal(r.end(), ChainRun.End.LIMIT, "end");
        });

        Harness.test("a stop is honoured before the next request", () -> {
            AtomicBoolean stop = new AtomicBoolean();
            List<String> sent = new ArrayList<>();
            ChainRun.Ran r = ChainRun.run(over(10, "a", "b", "c"), p -> { sent.add(p); stop.set(true); return answer("x"); }, stop::get);
            Expect.equal(sent, List.of("a"), "no request after the stop");
            Expect.equal(r.end(), ChainRun.End.STOPPED, "end");
        });

        Harness.test("a stop pressed during the last request is a stop, not a chain that found nothing", () -> {
            AtomicBoolean stop = new AtomicBoolean();
            ChainRun.Ran r = ChainRun.run(over(10, "a"), p -> { stop.set(true); return answer("x"); }, stop::get);
            Expect.equal(r.end(), ChainRun.End.STOPPED, "end");
        });

        Harness.test("a request that brings no answer ends the chain as failed", () -> {
            ChainRun.Ran r = ChainRun.run(over(10, "a", "b"), p -> null, () -> false);
            Expect.equal(r.end(), ChainRun.End.FAILED, "end");
            Expect.equal(r.sent(), 1, "one tried");
        });

        Harness.test("a chain with no first payload sends nothing", () -> {
            ChainRun.Ran r = ChainRun.run(over(10), p -> { throw new AssertionError("sent"); }, () -> false);
            Expect.equal(r.end(), ChainRun.End.NOTHING_FOUND, "end");
            Expect.equal(r.sent(), 0, "none sent");
        });

        Harness.test("chains and lists advance together, one payload each per request, until one has no next", () -> {
            List<String> sent = new ArrayList<>();
            ChainRun.Ran r = ChainRun.run(List.of(over(10, "a", "b", "c"), ChainRun.over(List.of("1", "2"))),
                    v -> { sent.add(String.join("+", v)); return answer("x"); }, () -> false);
            Expect.equal(sent, List.of("a+1", "b+2"), "stops when the shorter list runs out");
            Expect.equal(r.end(), ChainRun.End.NOTHING_FOUND, "end");
            Expect.equal(r.sent(), 2, "count");
        });

        Harness.test("together, the smallest limit applies", () -> {
            ChainRun.Ran r = ChainRun.run(List.of(over(10, "a", "b", "c"), over(2, "x", "y", "z")), v -> answer("x"), () -> false);
            Expect.equal(r.end(), ChainRun.End.LIMIT, "end");
            Expect.equal(r.sent(), 2, "count");
        });

        Harness.test("a list starts again when asked, and a Cluster bomb takes one chain at most", () -> {
            PayloadChain l = ChainRun.over(List.of("a", "b"));
            Expect.equal(l.next(answer("x")), "b", "advanced");
            Expect.equal(l.again().first(), "a", "again from the start");
            Expect.isNull(ChainRun.problem(AttackType.CLUSTER_BOMB, 1), "one is fine");
            Expect.isTrue(ChainRun.problem(AttackType.CLUSTER_BOMB, 2) != null, "two are not");
            Expect.isNull(ChainRun.problem(AttackType.PITCHFORK, 2), "Pitchfork takes several");
        });
    }
}
