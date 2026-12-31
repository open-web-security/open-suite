package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpService;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.gate.Outcomes;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The pause of a crawl whose site has stopped answering: how the engine's add-on counts requests that were not
 * answered, how the watch judges the counts, and a crawl against a stand-in engine that must pause on them.
 */
public final class FailureWatchTest {

    private static final long SECOND = 1_000_000_000L;

    private static ZapApi.Outcome out(long sent, long answered, long failed, long streak) { return new ZapApi.Outcome(sent, answered, failed, streak); }

    public void run() {
        Harness.suite("requests that go unanswered");

        // ---- the add-on's count
        Harness.test("a request answered in time is answered and never failed, however long the clock runs after", () -> {
            Outcomes o = new Outcomes();
            Object r = new Object();
            o.sent("crawl a:80", r, 0, 5 * SECOND);
            o.answered(r);
            Expect.equal(o.of("crawl a:80", 100 * SECOND), new Outcomes.Count(1, 1, 0, 0), "counts");
        });

        Harness.test("a request still waiting after the time allowed has failed, and one still within it has not", () -> {
            Outcomes o = new Outcomes();
            o.sent("crawl a:80", new Object(), 0, 5 * SECOND);
            o.sent("crawl a:80", new Object(), 4 * SECOND, 5 * SECOND);
            Expect.equal(o.of("crawl a:80", 6 * SECOND), new Outcomes.Count(2, 0, 1, 1), "the first has waited six seconds, the second two");
            Outcomes exact = new Outcomes();
            exact.sent("crawl a:80", new Object(), 0, 5 * SECOND);
            Expect.equal(exact.of("crawl a:80", 5 * SECOND).failed(), 0L, "waiting exactly the time allowed is not yet late");
        });

        Harness.test("with no time allowed nothing fails, and the waiting is bounded all the same", () -> {
            Outcomes o = new Outcomes();
            for (int i = 0; i < Outcomes.MOST_OPEN + 5; i++) o.sent("crawl a:80", new Object(), 0, 0);
            Expect.equal(o.of("crawl a:80", 1000 * SECOND).failed(), 0L, "failed");
            Expect.equal(o.waiting(), Outcomes.MOST_OPEN, "the oldest beyond the limit are forgotten");
        });

        Harness.test("each request keeps the time it was allowed when sent, whoever asks later", () -> {
            Outcomes o = new Outcomes();
            o.sent("crawl a:80", new Object(), 0, 5 * SECOND);
            o.sent("audit a:80", new Object(), 0, 120 * SECOND);
            Expect.equal(o.of("audit a:80", 10 * SECOND).failed(), 0L, "a slow audit request is not failed by the crawl's shorter time");
            Expect.equal(o.of("crawl a:80", 10 * SECOND).failed(), 1L, "the crawl's request is");
        });

        Harness.test("failures in a row are those since the latest answer, in the order the requests were sent", () -> {
            Outcomes o = new Outcomes();
            Object slow = new Object(), good = new Object(), late1 = new Object(), late2 = new Object();
            o.sent("crawl a:80", slow, 0, 5 * SECOND);                 // sent first, never answered
            o.sent("crawl a:80", good, SECOND, 5 * SECOND);            // sent second, answered
            o.answered(good);
            o.sent("crawl a:80", late1, 2 * SECOND, 5 * SECOND);       // sent after the answer, never answered
            o.sent("crawl a:80", late2, 3 * SECOND, 5 * SECOND);
            Outcomes.Count c = o.of("crawl a:80", 20 * SECOND);
            Expect.equal(c.failed(), 3L, "three failed");
            Expect.equal(c.streak(), 2L, "only the two sent after the answer are in a row: the first was sent before it");
        });

        Harness.test("a late answer is not counted, and an answer to a request sent after the failures ends their run", () -> {
            Outcomes o = new Outcomes();
            Object a = new Object();
            o.sent("crawl a:80", new Object(), 0, 5 * SECOND);
            o.sent("crawl a:80", a, SECOND, 5 * SECOND);
            o.sent("crawl a:80", new Object(), 2 * SECOND, 5 * SECOND);
            Expect.equal(o.of("crawl a:80", 30 * SECOND).streak(), 3L, "three in a row");
            o.answered(a);   // too slow: it stays failed, and changes nothing
            Expect.equal(o.of("crawl a:80", 30 * SECOND), new Outcomes.Count(3, 0, 3, 3), "a late answer is not counted");
            Object fresh = new Object();
            o.sent("crawl a:80", fresh, 31 * SECOND, 5 * SECOND);
            o.answered(fresh);
            Expect.equal(o.of("crawl a:80", 31 * SECOND), new Outcomes.Count(4, 1, 3, 0), "an answer to a request sent after them ends the run");
        });

        Harness.test("a message sent again before it was answered counts the first sending as failed, and the second is answered", () -> {
            Outcomes o = new Outcomes();
            Object message = new Object();
            o.sent("crawl a:80", message, 0, 5 * SECOND);
            o.sent("crawl a:80", message, SECOND, 5 * SECOND);   // a retry of the same message
            o.answered(message);
            Expect.equal(o.of("crawl a:80", 100 * SECOND), new Outcomes.Count(2, 1, 1, 0), "one failed, one answered, and the retry is not failed later");
        });

        Harness.test("the crawl's and the audit's requests, and each site's, are counted apart", () -> {
            Outcomes o = new Outcomes();
            o.sent("crawl a:80", new Object(), 0, 0);
            o.sent("audit a:80", new Object(), 0, 0);
            o.sent("crawl b:80", new Object(), 0, 0);
            Expect.equal(o.of("crawl a:80", 0).sent(), 1L, "crawl of a");
            Expect.equal(o.of("audit a:80", 0).sent(), 1L, "audit of a");
            Expect.equal(o.of("crawl c:80", 0), new Outcomes.Count(0, 0, 0, 0), "a site never asked of");
        });

        Harness.test("an answer to a request never seen changes nothing", () -> {
            Outcomes o = new Outcomes();
            o.answered(new Object());
            Expect.equal(o.of("crawl a:80", 0).answered(), 0L, "answered");
        });

        Harness.test("what is kept stays bounded however many requests come and are answered, with no one asking", () -> {
            Outcomes o = new Outcomes();
            for (int i = 0; i < 6 * Outcomes.MOST_OPEN; i++) {
                Object r = new Object();
                o.sent("crawl a:80", r, 0, 60 * SECOND);   // all still within their time: nothing reaps them
                o.answered(r);
            }
            Expect.equal(o.waiting(), 0, "none waiting");
            Expect.isTrue(o.retained() <= 4 * Outcomes.MOST_OPEN, "kept records " + o.retained());
        });

        // ---- the judgement
        Harness.test("a run of failures reaches the limit, and one short of it does not", () -> {
            FailureWatch w = new FailureWatch(new ScanConfig.PauseLimits(15, 0), "a:80", false, out(0, 0, 0, 0));
            Expect.isTrue(w.reason(out(30, 15, 14, 14)) == null, "fourteen");
            String why = w.reason(out(30, 15, 15, 15));
            Expect.isTrue(why != null && why.contains("15 requests in a row"), "fifteen: " + why);
        });

        Harness.test("what had failed before the crawl began is not held against it", () -> {
            FailureWatch w = new FailureWatch(new ScanConfig.PauseLimits(3, 0), "a:80", false, out(10, 0, 10, 10));
            Expect.isTrue(w.reason(out(12, 0, 12, 12)) == null, "two new failures after ten old ones");
            Expect.isTrue(w.reason(out(13, 0, 13, 13)) != null, "three new ones");
        });

        Harness.test("an answer since the crawl began ends the old run: only failures after it count", () -> {
            FailureWatch w = new FailureWatch(new ScanConfig.PauseLimits(3, 0), "a:80", false, out(10, 0, 10, 10));
            Expect.isTrue(w.reason(out(14, 1, 12, 2)) == null, "an answer, then two failures");
            Expect.isTrue(w.reason(out(15, 1, 13, 3)) != null, "then a third");
        });

        Harness.test("the share of failures is judged only once enough requests have been answered or failed", () -> {
            FailureWatch w = new FailureWatch(new ScanConfig.PauseLimits(0, 50), "a:80", false, out(0, 0, 0, 0));
            Expect.isTrue(w.reason(out(5, 0, 5, 0)) == null, "five of five is too few to say");
            Expect.isTrue(w.reason(out(40, 10, 9, 0)) == null, "19 judged");
            Expect.isTrue(w.reason(out(40, 10, 10, 0)) != null, "ten of twenty is half");
            Expect.isTrue(w.reason(out(40, 11, 9, 0)) == null, "nine of twenty is below half");
        });

        Harness.test("the percentage text names the share, and no limit set never pauses", () -> {
            Expect.isTrue(new FailureWatch(new ScanConfig.PauseLimits(0, 25), "a:80", false, out(0, 0, 0, 0)).reason(out(100, 60, 40, 0)).contains("40 of 100 requests (40%)"),
                    "the words");
            Expect.isTrue(new FailureWatch(ScanConfig.PauseLimits.OFF, "a:80", false, out(0, 0, 0, 0)).reason(out(100, 0, 100, 100)) == null, "none set");
        });

        Harness.test("after a restart the crawl is judged from the counts then", () -> {
            FailureWatch w = new FailureWatch(new ScanConfig.PauseLimits(3, 0), "a:80", false, out(0, 0, 0, 0));
            Expect.isTrue(w.reason(out(5, 0, 5, 5)) != null, "paused for it");
            w.restart(out(5, 0, 5, 5));
            Expect.isTrue(w.reason(out(5, 0, 5, 5)) == null, "the same counts do not pause again");
            Expect.isTrue(w.reason(out(8, 0, 8, 8)) != null, "three more do");
        });

        Harness.test("a site is named to the add-on by its host in lower case and its port, the one the scheme implies when none is written", () -> {
            Expect.equal(FailureWatch.hostPort("http://App.Test:3000"), "app.test:3000", "port written");
            Expect.equal(FailureWatch.hostPort("https://App.Test"), "app.test:443", "https");
            Expect.equal(FailureWatch.hostPort("http://app.test"), "app.test:80", "http");
        });

        Harness.test("counts that start again below where the watch began mean the engine restarted, and it is judged from nothing", () -> {
            FailureWatch w = new FailureWatch(new ScanConfig.PauseLimits(3, 0), "a:80", false, out(500, 400, 100, 0));
            Expect.isTrue(w.reason(out(4, 0, 4, 4)) != null, "four failures in the new engine");
        });

        Harness.test("the engine's answer about a site is read, and an answer without the counts is an error", () -> {
            try (Engine e = new Engine()) {
                e.crawl.set(out(9, 4, 3, 2));
                ZapApi.SiteOutcomes got = e.api().outcomes("a:80");
                Expect.equal(got.crawl(), out(9, 4, 3, 2), "crawl");
                Expect.equal(got.audit(), ZapApi.Outcome.NONE, "audit");
                Expect.equal(e.lastQuery.get(), "site=a%3A80", "the asking");
                e.answerWithoutCounts = true;
                try { e.api().outcomes("a:80"); throw new AssertionError("an answer without counts was taken"); }
                catch (java.io.IOException expected) { /* said so */ }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        // ---- a crawl
        Harness.test("a crawl whose site stops answering is paused with the reason, and judged afresh when it is resumed", () -> {
            try (Engine e = new Engine()) {
                SuiteContext ctx = new SuiteContext();
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "crawl", "");
                ScanConfig.Options o = new ScanConfig.Options(false, false, false, false, "", 5, -1, 0, 0, null, false, 0, false, false, false).withCrawlPause(new ScanConfig.PauseLimits(3, 0)).withAuditPause(ScanConfig.PauseLimits.OFF);
                ScanConfig cfg = ScanConfig.crawlDefault().with(o);
                Thread t = new Thread(() -> {
                    try {
                        new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", false, cfg, task);
                    } catch (Exception x) { /* the pause is what is looked at */ }
                }, "crawl-under-test");
                t.setDaemon(true);
                try {
                    e.crawl.set(out(5, 5, 0, 0));
                    t.start();
                    waitFor(() -> e.outcomeCalls.get() >= 2, "the crawl is watched");
                    Expect.equal(task.state(), ScanTask.State.RUNNING, "an answering site is not paused");
                    Expect.equal(e.firstQuery.get(), "site=app.test%3A3000", "the site as host and port");
                    e.crawl.set(out(9, 5, 4, 4));   // four in a row since the crawl began
                    waitFor(() -> task.state() == ScanTask.State.PAUSED, "the crawl pauses");
                    Expect.equal(task.note(), "Site not answering: http://app.test:3000", "why, and which site");
                    Expect.isTrue(String.join("\n", task.logLines()).contains("Crawl of http://app.test:3000 paused: 4 requests in a row got no answer in time"), "the log says so");
                    int calls = e.outcomeCalls.get();
                    task.setState(ScanTask.State.RUNNING);   // the user resumes
                    waitFor(() -> task.note().isEmpty(), "the note is cleared on resume");
                    // The same counts are not held against the crawl again: it is looked at more than once and stays running.
                    waitFor(() -> e.outcomeCalls.get() >= calls + 3, "the crawl is watched again");
                    Expect.equal(task.state(), ScanTask.State.RUNNING, "still running");
                    e.crawl.set(out(13, 5, 8, 8));   // four more
                    waitFor(() -> task.state() == ScanTask.State.PAUSED, "it pauses again for four new ones");
                } finally {
                    task.cancel();
                    try { t.join(15_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    ctx.scanChecks().close();
                }
                Expect.isFalse(t.isAlive(), "the crawl ends when the task is deleted");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an audit whose site stops answering is paused on the audit's counts alone, and judged afresh when it is resumed", () -> {
            try (Engine e = new Engine()) {
                e.crawlStatus = 100;   // the crawl is over at once: the audit is what runs
                SuiteContext ctx = new SuiteContext();
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "");
                ScanConfig.Options o = new ScanConfig.Options(false, false, false, false, "", -1, 5, 0, 0, null, false, 0, false, false, false).withCrawlPause(ScanConfig.PauseLimits.OFF).withAuditPause(new ScanConfig.PauseLimits(3, 0));
                ScanConfig cfg = new ScanConfig("t", 2, 1, false, false, 0, 0, 0, "LOW", "MEDIUM", ScanConfig.INJECT_ALL, ScanConfig.RPC_ALL, 0, 0, o);
                Thread t = new Thread(() -> {
                    try { new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", true, cfg, task); }
                    catch (Exception x) { /* the pause is what is looked at */ }
                }, "audit-under-test");
                t.setDaemon(true);
                try {
                    e.crawl.set(out(50, 0, 50, 50));   // the crawl's own failures are not the audit's
                    t.start();
                    waitFor(() -> e.outcomeCalls.get() >= 2, "the audit is watched");
                    Expect.equal(task.state(), ScanTask.State.RUNNING, "an audit of a site that answers is not paused for the crawl's failures");
                    e.audit.set(out(9, 5, 4, 4));
                    waitFor(() -> task.state() == ScanTask.State.PAUSED, "the audit pauses");
                    Expect.isTrue(task.note().startsWith("Site not answering: http://app.test:3000"), task.note());
                    Expect.isTrue(String.join("\n", task.logLines()).contains("Audit of http://app.test:3000 paused: 4 requests in a row got no answer in time"), "the log says so");
                    int calls = e.outcomeCalls.get();
                    task.setState(ScanTask.State.RUNNING);
                    waitFor(() -> task.note().isEmpty(), "the note is cleared on resume");
                    waitFor(() -> e.outcomeCalls.get() >= calls + 3, "the audit is watched again");
                    Expect.equal(task.state(), ScanTask.State.RUNNING, "the same counts do not pause it again");
                } finally {
                    task.cancel();
                    try { t.join(15_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    ctx.scanChecks().close();
                }
                Expect.isFalse(t.isAlive(), "the scan ends when the task is deleted");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an audit that has finished is not paused for what its site does at the end", () -> {
            try (Engine e = new Engine()) {
                e.crawlStatus = 100;
                e.auditStatus = 100;
                e.audit.set(out(9, 0, 9, 9));   // the site is dead as the audit ends
                SuiteContext ctx = new SuiteContext();
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "");
                ScanConfig.Options o = new ScanConfig.Options(false, false, false, false, "", -1, 5, 0, 0, null, false, 0, false, false, false).withCrawlPause(ScanConfig.PauseLimits.OFF).withAuditPause(new ScanConfig.PauseLimits(3, 0));
                ScanConfig cfg = new ScanConfig("t", 2, 1, false, false, 0, 0, 0, "LOW", "MEDIUM", ScanConfig.INJECT_ALL, ScanConfig.RPC_ALL, 0, 0, o);
                Thread t = new Thread(() -> {
                    try { new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", true, cfg, task); }
                    catch (Exception x) { /* the end of the scan is what is looked at */ }
                }, "audit-finishing");
                t.setDaemon(true);
                try {
                    t.start();
                    t.join(30_000);
                    Expect.isFalse(t.isAlive(), "the scan ends by itself");
                    Expect.isTrue(task.state() != ScanTask.State.PAUSED, "it was not paused at the end: " + task.state());
                    Expect.isTrue(task.note().isEmpty(), "no note: " + task.note());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally {
                    task.cancel();
                    ctx.scanChecks().close();
                }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a crawl with no limit set never asks the engine how its requests fared", () -> {
            try (Engine e = new Engine()) {
                SuiteContext ctx = new SuiteContext();
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "crawl", "");
                ScanConfig cfg = ScanConfig.crawlDefault().with(new ScanConfig.Options(false, false, false, false, "", 5, -1, 0, 0, null, false, 0, false, false, false));
                e.crawl.set(out(9, 0, 9, 9));
                Thread t = new Thread(() -> {
                    try { new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", false, cfg, task); }
                    catch (Exception x) { /* looked at below */ }
                }, "crawl-no-limit");
                t.setDaemon(true);
                try {
                    t.start();
                    waitFor(() -> e.statusCalls.get() >= 3, "the crawl is running");
                    Expect.equal(e.outcomeCalls.get(), 0, "asked");
                    Expect.equal(task.state(), ScanTask.State.RUNNING, "not paused");
                } finally {
                    task.cancel();
                    try { t.join(15_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    ctx.scanChecks().close();
                }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a limit that cannot be kept is said in the log: an old add-on, and no timeout to be late for", () -> {
            for (boolean oldAddon : new boolean[]{true, false}) {
                try (Engine e = new Engine()) {
                    e.gate = oldAddon ? 7 : 8;
                    SuiteContext ctx = new SuiteContext();
                    ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "crawl", "");
                    // A timeout of -1 takes the general setting; none is a general setting of zero, which the test sets for the second.
                    ScanConfig.Options o = new ScanConfig.Options(false, false, false, false, "", oldAddon ? 5 : 0, -1, 0, 0, null, false, 0, false, false, false).withCrawlPause(new ScanConfig.PauseLimits(3, 0)).withAuditPause(ScanConfig.PauseLimits.OFF);
                    ScanConfig cfg = ScanConfig.crawlDefault().with(o);
                    Thread t = new Thread(() -> {
                        try { new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", false, cfg, task); }
                        catch (Exception x) { /* looked at below */ }
                    }, "crawl-limit-unkept");
                    t.setDaemon(true);
                    try {
                        t.start();
                        waitFor(() -> String.join("\n", task.logLines()).contains("Not watching the crawl for requests that get no answer at http://app.test:3000"), "said so");
                        String log = String.join("\n", task.logLines());
                        Expect.isTrue(oldAddon ? log.contains("older than version 8") : log.contains("no time limit on a request is set"), log);
                        Expect.equal(e.outcomeCalls.get(), 0, "asked");
                        Expect.isTrue(task.caution().contains("not watching"), "the task's card says so: " + task.caution());
                        Expect.isTrue(task.cautionDetail().contains("will not pause if the site stops answering"), task.cautionDetail());
                    } finally {
                        task.cancel();
                        try { t.join(15_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                        ctx.scanChecks().close();
                    }
                } catch (Exception x) { throw new RuntimeException(x); }
            }
        });

        Harness.test("the time a crawl is paused does not count toward its time limit", () -> {
            try (Engine e = new Engine()) {
                SuiteContext ctx = new SuiteContext();
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "crawl", "");
                // A limit of one minute, on a clock the test moves: no waiting for real minutes.
                ScanConfig base = ScanConfig.crawlDefault();
                ScanConfig cfg = new ScanConfig("limited", base.crawlDepth(), 1, base.submitForms(), false, 0, 0, 0, base.attackStrength(),
                        base.alertThreshold(), base.injectableMask(), base.rpcMask(), base.delayMs(), base.scanDurationMin());
                java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_000_000);
                ZapScanner scanner = new ZapScanner(ctx, e.api());
                scanner.useClock(now::get);
                Thread t = new Thread(() -> {
                    try { scanner.crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", false, cfg, task); }
                    catch (Exception x) { /* looked at below */ }
                }, "crawl-pause-limit");
                t.setDaemon(true);
                try {
                    t.start();
                    waitFor(() -> e.statusCalls.get() >= 2, "the crawl is running");
                    now.addAndGet(40_000);                       // 40 s of crawling
                    task.setState(ScanTask.State.PAUSED);
                    waitFor(() -> e.pauseCalls.get() > 0, "the engine is told to pause");
                    now.addAndGet(600_000);                      // ten minutes paused
                    task.setState(ScanTask.State.RUNNING);
                    waitFor(() -> e.resumeCalls.get() > 0, "the engine is told to resume");
                    int afterResume = e.statusCalls.get();
                    waitFor(() -> e.statusCalls.get() >= afterResume + 3, "the crawl is looked at again: it is stopped at once if the ten minutes paused are counted");
                    Expect.equal(e.stopCalls.get(), 0, "the ten minutes paused are not crawling time: 40 s of 60 are used");
                    now.addAndGet(15_000);                       // 55 s of crawling
                    int before = e.statusCalls.get();
                    waitFor(() -> e.statusCalls.get() >= before + 3, "the crawl is looked at once more");
                    Expect.equal(e.stopCalls.get(), 0, "still within the minute");
                    now.addAndGet(10_000);                       // 65 s of crawling
                    waitFor(() -> e.stopCalls.get() > 0, "the crawl is stopped at its limit");
                } finally {
                    task.cancel();
                    try { t.join(15_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    ctx.scanChecks().close();
                }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("time that passes while the engine is being told to pause is paused time too", () -> {
            try (Engine e = new Engine()) {
                SuiteContext ctx = new SuiteContext();
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "crawl", "");
                ScanConfig base = ScanConfig.crawlDefault();
                ScanConfig cfg = new ScanConfig("limited", base.crawlDepth(), 1, base.submitForms(), false, 0, 0, 0, base.attackStrength(),
                        base.alertThreshold(), base.injectableMask(), base.rpcMask(), base.delayMs(), base.scanDurationMin());
                java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_000_000);
                // A slow answer to the pause: ten minutes go by while the engine is being told.
                e.onPause = () -> now.addAndGet(600_000);
                ZapScanner scanner = new ZapScanner(ctx, e.api());
                scanner.useClock(now::get);
                Thread t = new Thread(() -> {
                    try { scanner.crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", false, cfg, task); }
                    catch (Exception x) { /* looked at below */ }
                }, "crawl-pause-slow-call");
                t.setDaemon(true);
                try {
                    t.start();
                    waitFor(() -> e.statusCalls.get() >= 2, "the crawl is running");
                    now.addAndGet(40_000);                       // 40 s of crawling
                    task.setState(ScanTask.State.PAUSED);
                    waitFor(() -> e.pauseCalls.get() > 0, "the engine is told to pause");
                    task.setState(ScanTask.State.RUNNING);
                    waitFor(() -> e.resumeCalls.get() > 0, "the engine is told to resume");
                    int afterResume = e.statusCalls.get();
                    waitFor(() -> e.statusCalls.get() >= afterResume + 3, "the crawl is looked at again");
                    Expect.equal(e.stopCalls.get(), 0, "the ten minutes that went by in the pause call are not crawling time: 40 s of 60 are used");
                } finally {
                    task.cancel();
                    try { t.join(15_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    ctx.scanChecks().close();
                }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        // ---- the addresses of the requests that failed
        Harness.test("the addresses of requests that failed are given once, in the order they were due, and only of those sent with one", () -> {
            Outcomes o = new Outcomes();
            o.sent("crawl a:80", new Object(), "http://a/1", 0, 5 * SECOND);
            o.sent("crawl a:80", new Object(), null, SECOND, 5 * SECOND);          // sent without an address: counted, not kept
            o.sent("crawl a:80", new Object(), "http://a/2", 2 * SECOND, 5 * SECOND);
            Expect.equal(o.takeFailed("crawl a:80", 3 * SECOND, 10), java.util.List.of(), "none is late yet");
            Expect.equal(o.takeFailed("crawl a:80", 20 * SECOND, 10), java.util.List.of("http://a/1", "http://a/2"), "the two with an address, in the order sent");
            Expect.equal(o.of("crawl a:80", 20 * SECOND).failed(), 3L, "all three are counted failed");
            Expect.equal(o.takeFailed("crawl a:80", 20 * SECOND, 10), java.util.List.of(), "given once");
        });

        Harness.test("the requests still waiting under a key are counted, answered and failed ones are not, and other keys are left out", () -> {
            Outcomes o = new Outcomes();
            Object done = new Object();
            o.sent("crawl a:80", done, "http://a/done", 0, 5 * SECOND);
            o.answered(done);
            o.sent("crawl a:80", new Object(), "http://a/1", 0, 5 * SECOND);
            o.sent("crawl a:80", new Object(), "http://a/2", 0, 50 * SECOND);
            o.sent("audit a:80", new Object(), "http://a/x", 0, 5 * SECOND);
            Expect.equal(o.waiting("crawl a:80"), 2, "two wait");
            o.of("crawl a:80", 10 * SECOND);   // the first is overdue now
            Expect.equal(o.waiting("crawl a:80"), 1, "one is failed, one waits");
            Expect.equal(o.waiting("crawl c:80"), 0, "a key never used");
        });

        Harness.test("an answered request leaves no address, a late answer does not take one back, and keys are kept apart", () -> {
            Outcomes o = new Outcomes();
            Object answered = new Object(), late = new Object();
            o.sent("crawl a:80", answered, "http://a/ok", 0, 5 * SECOND);
            o.answered(answered);
            o.sent("crawl a:80", late, "http://a/late", 0, 5 * SECOND);
            o.sent("crawl b:80", new Object(), "http://b/1", 0, 5 * SECOND);
            o.sent("audit a:80", new Object(), "http://a/audit", 0, 5 * SECOND);
            Expect.equal(o.takeFailed("crawl a:80", 20 * SECOND, 10), java.util.List.of("http://a/late"), "only the unanswered one of the crawl of a");
            o.answered(late);   // too slow: already failed
            Expect.equal(o.takeFailed("crawl b:80", 20 * SECOND, 10), java.util.List.of("http://b/1"), "b has its own");
            Expect.equal(o.takeFailed("crawl c:80", 20 * SECOND, 10), java.util.List.of(), "a key never used");
        });

        Harness.test("at most the number asked for is given, the rest wait, and an address that failed twice is kept once", () -> {
            Outcomes o = new Outcomes();
            for (int i = 0; i < 5; i++) o.sent("crawl a:80", new Object(), "http://a/" + i, i, SECOND);
            o.sent("crawl a:80", new Object(), "http://a/0", 5, SECOND);
            Expect.equal(o.takeFailed("crawl a:80", 10 * SECOND, 2), java.util.List.of("http://a/0", "http://a/1"), "two");
            Expect.equal(o.takeFailed("crawl a:80", 10 * SECOND, 10), java.util.List.of("http://a/2", "http://a/3", "http://a/4"), "the rest, with no repeat");
        });

        Harness.test("the addresses kept are bounded however many requests fail", () -> {
            Outcomes o = new Outcomes();
            int n = Outcomes.MOST_FAILED_ADDRESSES + 50;
            for (int i = 0; i < n; i++) o.sent("crawl a:80", new Object(), "http://a/" + i, i, SECOND);
            java.util.List<String> got = o.takeFailed("crawl a:80", 10 * SECOND, n);
            Expect.equal(got.size(), Outcomes.MOST_FAILED_ADDRESSES, "no more are kept");
            Expect.equal(got.get(0), "http://a/0", "the oldest are the ones kept");
            Expect.equal(o.of("crawl a:80", 10 * SECOND).failed(), (long) n, "the count is not bounded");
        });

        Harness.test("the engine's answer with the failed addresses is read, one to a line, with the requests still waiting", () -> {
            try (Engine e = new Engine()) {
                e.stale.add("http://app.test:3000/a");
                e.stale.add("http://app.test:3000/b?x=1");
                e.waiting.set(3);
                ZapApi.Failed got = e.api().takeFailedRequests("app.test:3000", 10);
                Expect.equal(got.addresses(), java.util.List.of("http://app.test:3000/a", "http://app.test:3000/b?x=1"), "both");
                Expect.equal(got.waiting(), 3, "and how many wait");
                Expect.equal(e.api().takeFailedRequests("app.test:3000", 10).addresses(), java.util.List.of(), "none left");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        // ---- follow-up passes
        Harness.test("a follow-up pass crawls again from each address that got no answer, once, and says so", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> 100;
                e.failed.add("http://app.test:3000/slow");
                e.failed.add("http://app.test:3000/slower?a=1");
                ScanTask task = followUps(e, 1);
                Expect.equal(e.scans, java.util.List.of("http://app.test:3000/", "http://app.test:3000/slow", "http://app.test:3000/slower?a=1"),
                        "the crawl, then the two addresses");
                String log = String.join("\n", task.logLines());
                Expect.isTrue(log.contains("Follow-up pass 1 (up to 1): asking again for 2 requests that got no answer"), log);
                Expect.equal(e.failedAsked.get(), 2, "the add-on is asked to drop old ones, then once for the pass: the passes are used");
                Expect.isFalse(log.contains("did not crawl"), "the site's own crawl is not taken as failed: " + log);
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a second pass asks for what failed in the first, and no pass is made when nothing failed", () -> {
            try (Engine e = new Engine()) {
                java.util.concurrent.atomic.AtomicBoolean release = new java.util.concurrent.atomic.AtomicBoolean();
                e.statusOf = id -> id == 4 && !release.get() ? 40 : 100;   // the first address's crawl is held until the test lets it end
                e.failed.add("http://app.test:3000/a");
                ScanTask[] task = new ScanTask[1];
                Thread t = crawl(e, 2, task);
                try {
                    waitFor(() -> e.scans.size() >= 2, "the first pass starts");
                    e.failed.add("http://app.test:3000/b");   // fails while the first pass runs
                    release.set(true);
                    t.join(30_000);
                    Expect.isFalse(t.isAlive(), "the crawl ends");
                } finally { stop(t, task[0]); }
                Expect.equal(e.scans, java.util.List.of("http://app.test:3000/", "http://app.test:3000/a", "http://app.test:3000/b"), "second pass");
                Expect.equal(e.failedAsked.get(), 3, "the old ones dropped, then each pass, and not again once the passes are used");
            } catch (Exception x) { throw new RuntimeException(x); }
            try (Engine e = new Engine()) {
                e.statusOf = id -> 100;
                ScanTask task = followUps(e, 3);
                Expect.equal(e.scans, java.util.List.of("http://app.test:3000/"), "nothing to ask again: no crawl is started");
                Expect.equal(e.failedAsked.get(), 2, "the old ones dropped, and the passes end at the first that finds nothing");
                Expect.isTrue(String.join("\n", task.logLines()).contains("No request to ask again"), "and it says so");
                Expect.isFalse(String.join("\n", task.logLines()).contains("Follow-up pass"), "no pass is made");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a request the crawl gave up on is given a few seconds to be counted failed before the pass is judged to have nothing", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> 100;
                e.waiting.set(1);   // still within its grace when first asked
                ScanTask[] task = new ScanTask[1];
                Thread t = crawl(e, 1, task);
                try {
                    waitFor(() -> e.failedAsked.get() >= 2, "it is asked again while one waits");
                    e.failed.add("http://app.test:3000/late");
                    e.waiting.set(0);
                    t.join(30_000);
                    Expect.isFalse(t.isAlive(), "the crawl ends");
                } finally { stop(t, task[0]); }
                Expect.equal(e.scans, java.util.List.of("http://app.test:3000/", "http://app.test:3000/late"), "the address that failed meanwhile is asked for again");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a request that stays unanswered does not hold the end of the crawl for longer than the few seconds given", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> 100;
                e.waiting.set(1);   // never fails
                long began = System.currentTimeMillis();
                followUps(e, 1);
                long took = System.currentTimeMillis() - began;
                Expect.isTrue(took < ZapScanner.SETTLE_MS + 10_000, "it ended after " + took + " ms");
                Expect.equal(e.scans.size(), 1, "and no pass was made");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("what an earlier scan left in the add-on is not asked for again by this one", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> 100;
                e.stale.add("http://app.test:3000/from-before");
                followUps(e, 2);
                Expect.equal(e.scans, java.util.List.of("http://app.test:3000/"), "no crawl is started on it");
                Expect.isTrue(e.stale.isEmpty(), "it was taken and dropped");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("no more follow-up crawls run together than the limit, and the rest start as those end", () -> {
            try (Engine e = new Engine()) {
                java.util.concurrent.atomic.AtomicBoolean release = new java.util.concurrent.atomic.AtomicBoolean();
                e.statusOf = id -> id == 3 || release.get() ? 100 : 40;
                for (int i = 0; i < 12; i++) e.failed.add("http://app.test:3000/q" + i);
                ScanTask[] task = new ScanTask[1];
                Thread t = crawl(e, 1, task);
                try {
                    waitFor(() -> e.scans.size() >= 1 + ZapScanner.FOLLOW_UPS_AT_ONCE, "the first crawls start");
                    Thread.sleep(2500);   // the loop has gone round more than once
                    Expect.equal(e.scans.size(), 1 + ZapScanner.FOLLOW_UPS_AT_ONCE, "no more than the limit while none has ended");
                    release.set(true);
                    t.join(30_000);
                    Expect.isFalse(t.isAlive(), "the crawl ends");
                    Expect.equal(e.scans.size(), 13, "all twelve were crawled in the end");
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally { stop(t, task[0]); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a follow-up crawl the engine loses is not a lost site: the site keeps the status its own crawl gave it", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> id == 3 ? 100 : -1;   // the follow-up crawl is unknown to the engine
                e.failed.add("http://app.test:3000/gone");
                ScanTask[] task = new ScanTask[1];
                Thread t = crawl(e, 1, task);
                try {
                    t.join(60_000);
                    Expect.isFalse(t.isAlive(), "the crawl ends");
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally { stop(t, task[0]); }
                String log = String.join("\n", task[0].logLines());
                Expect.isTrue(log.contains("The engine no longer knows the crawl of http://app.test:3000/gone"), log);
                osertsuite.core.SiteProgress.Site site = task[0].sites().get("http://app.test:3000");
                Expect.isFalse(site != null && site.status() == osertsuite.core.SiteProgress.Status.FAILED, "the site is not marked failed");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a site the user skipped is not asked again for", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> 40;
                e.failed.add("http://app.test:3000/x");
                ScanTask[] task = new ScanTask[1];
                Thread t = crawl(e, 1, task);
                try {
                    waitFor(() -> e.statusCalls.get() >= 2, "the crawl runs");
                    task[0].sites().skip("http://app.test:3000");
                    t.join(30_000);
                    Expect.isFalse(t.isAlive(), "the crawl ends");
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally { stop(t, task[0]); }
                Expect.equal(e.scans.size(), 1, "no crawl was started again");
                Expect.equal(e.failedAsked.get(), 1, "the add-on was asked only to drop the old ones when the crawl began");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("with no passes configured the engine is not asked what failed", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> 100;
                e.failed.add("http://app.test:3000/slow");
                followUps(e, 0);
                Expect.equal(e.scans, java.util.List.of("http://app.test:3000/"), "only the crawl");
                Expect.equal(e.failedAsked.get(), 0, "asked");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an add-on too old to say what failed is said in the log, once, and the crawl is not asked again", () -> {
            try (Engine e = new Engine()) {
                e.gate = ZapApi.FAILED_NEEDS_GATE - 1;
                e.statusOf = id -> 100;
                e.failed.add("http://app.test:3000/slow");
                ScanTask task = followUps(e, 2);
                String log = String.join("\n", task.logLines());
                Expect.isTrue(log.contains("Not asking again for requests that got no answer: the engine's add-on is older than version " + ZapApi.FAILED_NEEDS_GATE), log);
                Expect.equal(e.failedAsked.get(), 0, "asked");
                Expect.equal(e.scans.size(), 1, "crawls");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a pass asks again for no more addresses than the limit, and the rest are left for the next", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> 100;
                for (int i = 0; i < ZapScanner.MOST_RETRIED_PER_PASS + 5; i++) e.failed.add("http://app.test:3000/p" + i);
                followUps(e, 1);
                Expect.equal(e.scans.size(), 1 + ZapScanner.MOST_RETRIED_PER_PASS, "the crawl and the most a pass asks again");
                Expect.equal(e.failed.size(), 5, "the others stay with the add-on");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a follow-up crawl does not keep the scan from ending: it is stopped with the task like the others", () -> {
            try (Engine e = new Engine()) {
                e.statusOf = id -> id == 3 ? 100 : 40;   // the follow-up crawl never ends
                e.failed.add("http://app.test:3000/hang");
                ScanTask[] task = new ScanTask[1];
                Thread t = crawl(e, 1, task);
                try {
                    waitFor(() -> e.scans.size() >= 2 && e.statusCalls.get() >= 4, "the follow-up crawl is running");
                    Expect.isTrue(t.isAlive(), "the scan waits for it");
                    task[0].cancel();
                    t.join(15_000);
                    Expect.isFalse(t.isAlive(), "and ends when the task is deleted");
                } finally { stop(t, task[0]); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("the time a crawl was held does not count against its clocks", () -> {
            ZapScanner.Crawl c = new ZapScanner.Crawl(new ZapScanner.Seed(HttpService.parse("http://a:80"), "http://a:80/"));
            long began = c.began, lastNew = c.lastNew;
            c.heldFor(90_000);
            Expect.equal(c.began, began + 90_000, "its start moves on");
            Expect.equal(c.lastNew, lastNew + 90_000, "so does the last new page");
        });
    }

    /** Run a crawl of one site with this many follow-up passes to its end, and give its task. */
    private static ScanTask followUps(Engine e, int passes) {
        ScanTask[] task = new ScanTask[1];
        Thread t = crawl(e, passes, task);
        try {
            t.join(30_000);
            Expect.isFalse(t.isAlive(), "the crawl ends");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            stop(t, task[0]);
        }
        return task[0];
    }

    /** Start a crawl of one site, with this many follow-up passes, against the stand-in engine. */
    private static Thread crawl(Engine e, int passes, ScanTask[] taskOut) {
        SuiteContext ctx = new SuiteContext();
        ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "crawl", "");
        taskOut[0] = task;
        ScanConfig.Options o = new ScanConfig.Options(false, false, false, false, "", 5, -1, 0, 0, null, false, 0, false, false, false).withCrawlPause(ScanConfig.PauseLimits.OFF).withCrawlRetries(passes);
        ScanConfig cfg = ScanConfig.crawlDefault().with(o);
        Thread t = new Thread(() -> {
            try { new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", false, cfg, task); }
            catch (Exception x) { /* looked at by the test */ }
            finally { ctx.scanChecks().close(); }
        }, "crawl-follow-up");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void stop(Thread t, ScanTask task) {
        task.cancel();
        try { t.join(15_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }

    /** Wait for a condition the code under test brings about, giving up after a generous time so a failure is reported rather than hanging. */
    private static void waitFor(java.util.function.BooleanSupplier condition, String what) {
        long end = System.currentTimeMillis() + 30_000;
        try {
            while (!condition.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Expect.isTrue(condition.getAsBoolean(), "timed out waiting: " + what);
    }

    /** Stands in for the engine: a crawl that never ends, an add-on at the version asked for, and the counts the test sets. */
    private static final class Engine implements AutoCloseable {
        final AtomicReference<ZapApi.Outcome> crawl = new AtomicReference<>(ZapApi.Outcome.NONE), audit = new AtomicReference<>(ZapApi.Outcome.NONE);
        volatile int crawlStatus = 40, auditStatus = 40;
        final AtomicInteger outcomeCalls = new AtomicInteger(), statusCalls = new AtomicInteger(), stopCalls = new AtomicInteger(),
                pauseCalls = new AtomicInteger(), resumeCalls = new AtomicInteger();
        final AtomicReference<String> firstQuery = new AtomicReference<>(), lastQuery = new AtomicReference<>();
        volatile int gate = 9;
        /** Run while the engine is being told to pause a crawl: time that passes in that call. */
        volatile Runnable onPause = () -> { };
        volatile boolean answerWithoutCounts;
        /** The addresses the crawl started on, in order; scan numbers are 3, 4, 5, ... in that order. */
        final java.util.List<String> scans = new java.util.concurrent.CopyOnWriteArrayList<>();
        /** What a started crawl's status is, by its number: a crawl that never ends unless the test says. */
        volatile java.util.function.IntUnaryOperator statusOf = id -> crawlStatus;
        /** The addresses the add-on has to give as failed, given once; the number of times it was asked. */
        final java.util.concurrent.ConcurrentLinkedQueue<String> failed = new java.util.concurrent.ConcurrentLinkedQueue<>();
        /** What the add-on holds from an earlier scan, given while no crawl has started; {@link #failed} is what fails during this one. */
        final java.util.concurrent.ConcurrentLinkedQueue<String> stale = new java.util.concurrent.ConcurrentLinkedQueue<>();
        final AtomicInteger failedAsked = new AtomicInteger(), waiting = new AtomicInteger();
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String body = "{\"Result\":\"OK\"}";
                if (path.contains("/autoupdate/view/installedAddons")) body = "{\"installedAddons\":[{\"id\":\"osertsuitegate\",\"version\":\"" + gate + "\"}]}";
                else if (path.contains("/osertsuitegate/view/messages")) body = "{\"messages\":[{\"next\":\"0\",\"skipped\":\"0\",\"more\":\"0\"}]}";
                else if (path.contains("/osertsuitegate/view/outcomes")) {
                    outcomeCalls.incrementAndGet();
                    String q = x.getRequestURI().getRawQuery();
                    q = q.replaceAll("apikey=[^&]*&?", "").replaceAll("&$", "");
                    firstQuery.compareAndSet(null, q);
                    lastQuery.set(q);
                    ZapApi.Outcome c = crawl.get(), a = audit.get();
                    body = answerWithoutCounts ? "{\"Result\":\"OK\"}"
                            : "{\"crawl.sent\":\"" + c.sent() + "\",\"crawl.answered\":\"" + c.answered() + "\",\"crawl.failed\":\"" + c.failed()
                            + "\",\"crawl.streak\":\"" + c.streak() + "\",\"audit.sent\":\"" + a.sent() + "\",\"audit.answered\":\"" + a.answered() + "\",\"audit.failed\":\"" + a.failed()
                            + "\",\"audit.streak\":\"" + a.streak() + "\"}";
                } else if (path.contains("/osertsuitegate/action/takeFailed")) {
                    failedAsked.incrementAndGet();
                    String q = x.getRequestURI().getRawQuery();
                    int most = Integer.parseInt(q.replaceAll(".*count=(\\d+).*", "$1"));
                    StringBuilder out = new StringBuilder();
                    java.util.concurrent.ConcurrentLinkedQueue<String> from = scans.isEmpty() ? stale : failed;
                    for (int i = 0; i < most && from.peek() != null; i++) out.append(i == 0 ? "" : "\\n").append(from.poll());
                    body = "{\"addresses\":\"" + out + "\",\"waiting\":\"" + waiting.get() + "\"}";
                } else if (path.contains("/spider/action/scan")) {
                    String u = java.net.URLDecoder.decode(x.getRequestURI().getRawQuery().replaceAll(".*url=([^&]*).*", "$1"), StandardCharsets.UTF_8);
                    scans.add(u);
                    body = "{\"scan\":\"" + (2 + scans.size()) + "\"}";
                }
                else if (path.contains("/spider/action/stop")) stopCalls.incrementAndGet();
                else if (path.contains("/spider/action/pause")) { onPause.run(); pauseCalls.incrementAndGet(); }
                else if (path.contains("/spider/action/resume")) resumeCalls.incrementAndGet();
                else if (path.contains("/spider/view/status")) {
                    statusCalls.incrementAndGet();
                    int id = Integer.parseInt(x.getRequestURI().getRawQuery().replaceAll(".*scanId=(\\d+).*", "$1"));
                    body = "{\"status\":\"" + statusOf.applyAsInt(id) + "\"}";
                }
                else if (path.contains("/ascan/action/scan")) body = "{\"scan\":\"7\"}";
                else if (path.contains("/ascan/view/status")) body = "{\"status\":\"" + auditStatus + "\"}";
                else if (path.contains("/osertsuitegate/view/ruleSteps")) body = "{\"rules\":\"\",\"steps\":\"\",\"names\":\"\",\"addresses\":\"\",\"next\":\"0\",\"more\":\"0\"}";
                else if (path.contains("/osertsuitegate/view/alertIds")) body = "{\"ids\":\"\",\"last\":\"0\",\"top\":\"0\"}";
                else if (path.contains("/context/action/newContext")) body = "{\"contextId\":\"1\"}";
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
        }

        ZapApi api() { return new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), ""); }

        @Override public void close() { server.stop(0); }
    }
}
