package osertsuite.race;

import osertsuite.core.Bytes;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpMode;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** The runner, with a fake sender: rounds, failures, cancel, limits, and the fallback for a request a strategy cannot serve. */
public final class RaceRunnerTest {

    private static final HttpService SVC = new HttpService("example.test", 80, false);

    private static HttpClient.Result answer(String body) {
        HttpClient.Result r = new HttpClient.Result();
        r.response = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
        return r;
    }

    /** What the client does with the hooks it is given, minus the network. */
    private static HttpClient.Result act(HttpMessage req, HttpClient.Options opt, String body) throws Exception {
        if (opt.gate != null) opt.gate.await();
        if (opt.writer != null) opt.writer.write(new ByteArrayOutputStream(), req.raw());
        return answer(body);
    }

    private static List<RaceRequest> requests(int n) {
        List<RaceRequest> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            HttpMessage m = new HttpMessage(Bytes.bytes("GET /" + i + " HTTP/1.1\r\nHost: x\r\n\r\n"));
            list.add(new RaceRequest("tab " + (i + 1), SVC, m, new HttpClient.Options()));
        }
        return list;
    }

    public void run() {
        Harness.suite("race runner");

        Harness.test("rounds run in order and each request is sent once per round", () -> {
            List<String> sent = new CopyOnWriteArrayList<>();
            Sender s = (svc, req, opt) -> {
                sent.add(req.path());
                try { return act(req, opt, "ok"); } catch (Exception e) { throw new RuntimeException(e); }
            };
            List<Integer> seen = new ArrayList<>();
            RaceReport rep = new RaceRunner(s, new LastByteRelease(), 5000, 5000).run(requests(3), 2, r -> seen.add(r.number()));
            Expect.equal(seen, List.of(1, 2), "onRound saw the rounds in order");
            Expect.equal(sent.size(), 6, "three requests in each of two rounds");
            Expect.equal(rep.rounds().size(), 2, "two rounds reported");
            Expect.isFalse(rep.cancelled(), "not cancelled");
            Expect.isTrue(rep.rounds().get(0).outcomes().stream().allMatch(Outcome::answered), "all answered");
            Expect.isTrue(rep.rounds().get(0).spreadNanos() >= 0, "the release spread was measured");
        });

        Harness.test("a sender that throws is one failed outcome and does not hold the others", () -> {
            Sender s = (svc, req, opt) -> {
                if (req.path().equals("/1")) throw new IllegalStateException("boom");
                try { return act(req, opt, "ok"); } catch (Exception e) { throw new RuntimeException(e); }
            };
            RaceReport rep = new RaceRunner(s, new LastByteRelease(), 5000, 5000).run(requests(3), 1, null);
            Round r = rep.rounds().get(0);
            Expect.isFalse(r.timedOut(), "the others were not left waiting for the limit");
            Expect.equal(r.outcomes().get(1).error(), "boom", "the failure is that request's outcome");
            Expect.isFalse(r.outcomes().get(1).answered(), "it has no answer");
            Expect.isTrue(r.outcomes().get(0).answered() && r.outcomes().get(2).answered(), "the others answered");
        });

        Harness.test("answers are ranked in the order they finished", () -> {
            Sender s = (svc, req, opt) -> {
                try {
                    HttpClient.Result r = act(req, opt, "ok");
                    if (req.path().equals("/0")) Thread.sleep(150);   // slow to answer, after the release
                    return r;
                } catch (Exception e) { throw new RuntimeException(e); }
            };
            Round r = new RaceRunner(s, new StartTogether(), 5000, 5000).run(requests(3), 1, null).rounds().get(0);
            Expect.equal(r.outcomes().get(0).order(), 3, "the slow one arrived last");
        });

        Harness.test("the release spread is reported for last byte and left unmeasured for start together", () -> {
            Sender s = (svc, req, opt) -> {
                try { return act(req, opt, "ok"); } catch (Exception e) { throw new RuntimeException(e); }
            };
            Expect.isTrue(new RaceRunner(s, new LastByteRelease(), 5000, 5000).run(requests(2), 1, null).rounds().get(0).spreadNanos() >= 0, "last byte is measured");
            Expect.equal(new RaceRunner(s, new StartTogether(), 5000, 5000).run(requests(2), 1, null).rounds().get(0).spreadNanos(), -1L, "start together is not");
        });

        Harness.test("a request the strategy cannot serve starts together with the rest instead", () -> {
            AtomicInteger withWriter = new AtomicInteger(), withGate = new AtomicInteger();
            Sender s = (svc, req, opt) -> {
                if (opt.writer != null) withWriter.incrementAndGet();
                if (opt.gate != null) withGate.incrementAndGet();
                try { return act(req, opt, "ok"); } catch (Exception e) { throw new RuntimeException(e); }
            };
            List<RaceRequest> rs = requests(3);
            rs.get(1).options().mode = HttpMode.HTTP_2;
            RaceReport rep = new RaceRunner(s, new LastByteRelease(), 5000, 5000).run(rs, 1, null);
            Expect.equal(withWriter.get(), 2, "two got a last-byte writer");
            Expect.equal(withGate.get(), 1, "the HTTP/2 one got a start gate");
            Expect.isTrue(rep.rounds().get(0).outcomes().stream().allMatch(Outcome::answered), "all answered");
        });

        Harness.test("cancel ends a run whose requests are held, and reports it", () -> {
            Sender s = (svc, req, opt) -> {
                try {
                    if (req.path().equals("/1")) Thread.sleep(10_000);   // never gets to the meeting
                    return act(req, opt, "ok");
                } catch (Exception e) { throw new RuntimeException(e); }
            };
            RaceRunner runner = new RaceRunner(s, new LastByteRelease(), 30_000, 30_000);
            Thread stopper = new Thread(() -> {
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                runner.cancel();
            });
            stopper.start();
            long t0 = System.nanoTime();
            RaceReport rep = runner.run(requests(2), 5, null);
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            Expect.isTrue(rep.cancelled(), "reported as cancelled");
            Expect.isTrue(rep.rounds().size() <= 1, "no later round began");
            Expect.isTrue(ms < 8000, "it ended long before the limits (" + ms + " ms)");
        });

        Harness.test("a sender that never returns is given up on at the limit", () -> {
            Sender s = (svc, req, opt) -> {
                long until = System.nanoTime() + 20_000_000_000L;
                while (System.nanoTime() < until) {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) { }   // ignores interrupts
                }
                return answer("late");
            };
            long t0 = System.nanoTime();
            Round r = new RaceRunner(s, new StartTogether(), 200, 300).run(requests(2), 1, null).rounds().get(0);
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            Expect.equal(r.outcomes().get(0).error(), "no answer in time", "reported");
            Expect.isTrue(ms < 5000, "after about the limit, not the sender's time (" + ms + " ms)");
        });

        Harness.test("a batch sender that takes the group is used, and the per-request one is not", () -> {
            AtomicInteger single = new AtomicInteger();
            Sender s = (svc, req, opt) -> {
                single.incrementAndGet();
                try { return act(req, opt, "ok"); } catch (Exception e) { throw new RuntimeException(e); }
            };
            AtomicInteger took = new AtomicInteger();
            BatchSender b = (number, rs, answerMillis) -> {
                took.set(rs.size());
                List<Outcome> out = new ArrayList<>();
                for (int i = 0; i < rs.size(); i++) {
                    out.add(new Outcome(number, i, rs.get(i).label(), answer("ok"), null, i + 1, 1));
                }
                return new Round(number, out, false, 0);
            };
            Round r = new RaceRunner(s, b, new LastByteRelease(), 5000, 5000).run(requests(3), 1, null).rounds().get(0);
            Expect.equal(took.get(), 3, "the batch took all three");
            Expect.equal(single.get(), 0, "no request went on its own");
            Expect.equal(r.outcomes().size(), 3, "three outcomes");
            Expect.equal(r.spreadNanos(), 0L, "the batch measured no spread");
        });

        Harness.test("a batch that declines leaves the group to its own strategy, and the fallback says why", () -> {
            AtomicInteger single = new AtomicInteger();
            Sender s = (svc, req, opt) -> {
                single.incrementAndGet();
                try { return act(req, opt, "ok"); } catch (Exception e) { throw new RuntimeException(e); }
            };
            BatchSender b = new BatchSender() {
                @Override public Round send(int number, List<RaceRequest> rs, long answerMillis) { return null; }
                @Override public String refusal() { return "the server allows only 2 streams"; }
            };
            List<RaceRequest> rs = requests(2);
            for (RaceRequest rq : rs) rq.options().mode = HttpMode.HTTP_2;
            Round r = new RaceRunner(s, b, new LastByteRelease(), 5000, 5000).run(rs, 1, null).rounds().get(0);
            Expect.equal(single.get(), 2, "both went the ordinary way");
            for (Outcome o : r.outcomes()) {
                Expect.isTrue(o.result() != null && o.result().note.contains("not a single packet")
                        && o.result().note.contains("only 2 streams"), "the note: "
                        + (o.result() == null ? "none" : o.result().note));
            }
        });

        Harness.test("a mixed group uses each request's strategy, and the HTTP/2 tabs say they did not get one packet", () -> {
            AtomicInteger writers = new AtomicInteger(), gates = new AtomicInteger();
            Sender s = (svc, req, opt) -> {
                if (opt.writer != null) writers.incrementAndGet();
                if (opt.gate != null) gates.incrementAndGet();
                try { return act(req, opt, "ok"); } catch (Exception e) { throw new RuntimeException(e); }
            };
            BatchSender b = new BatchSender() {
                @Override public Round send(int number, List<RaceRequest> rs, long answerMillis) { return null; }
                @Override public String refusal() { return "not every tab is set to HTTP/2"; }
            };
            List<RaceRequest> rs = requests(3);
            rs.get(2).options().mode = HttpMode.HTTP_2;
            Round r = new RaceRunner(s, b, new LastByteRelease(), 5000, 5000).run(rs, 1, null).rounds().get(0);
            Expect.equal(writers.get(), 2, "the HTTP/1 tabs kept last-byte sync");
            Expect.equal(gates.get(), 1, "the HTTP/2 tab started together");
            Expect.isTrue(r.outcomes().get(2).result().note.contains("not a single packet")
                    && r.outcomes().get(2).result().note.contains("not every tab"), "the HTTP/2 tab says why: "
                    + r.outcomes().get(2).result().note);
            Expect.isTrue(r.outcomes().get(0).result().note.isEmpty(), "the HTTP/1 tab makes no such claim");
        });

        Harness.test("cancel reaches a batch sender", () -> {
            AtomicInteger cancelled = new AtomicInteger();
            BatchSender b = new BatchSender() {
                @Override public Round send(int number, List<RaceRequest> rs, long answerMillis) { return null; }
                @Override public void cancel() { cancelled.incrementAndGet(); }
            };
            RaceRunner runner = new RaceRunner((a, c, d) -> answer(""), b, new StartTogether(), 100, 100);
            runner.cancel();
            Expect.equal(cancelled.get(), 1, "told once");
        });

        Harness.test("too many requests or rounds are refused before anything is sent", () -> {
            AtomicInteger calls = new AtomicInteger();
            RaceRunner runner = new RaceRunner((a, b, c) -> { calls.incrementAndGet(); return answer(""); }, new StartTogether(), 100, 100);
            boolean tooMany = false, tooManyRounds = false, none = false;
            try { runner.run(requests(RaceRunner.MAX_REQUESTS + 1), 1, null); } catch (IllegalArgumentException e) { tooMany = true; }
            try { runner.run(requests(2), RaceRunner.MAX_ROUNDS + 1, null); } catch (IllegalArgumentException e) { tooManyRounds = true; }
            try { runner.run(List.of(), 1, null); } catch (IllegalArgumentException e) { none = true; }
            Expect.isTrue(tooMany && tooManyRounds && none, "all three refused");
            Expect.equal(calls.get(), 0, "nothing was sent");
        });
    }
}
