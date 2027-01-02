package osertsuite.script;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.core.LogEntry;
import osertsuite.core.MessageStore;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.tools.ToolProvider;

/**
 * Scan checks run on the messages they are given, off the caller's thread:
 * only switched-on scripts run, what they return becomes a finding on the
 * message, and a check that fails or cannot be stopped is switched off while
 * the others carry on.
 */
public final class ScanChecksTest {

    private static final HttpService SVC = new HttpService("example.test", 80, false);
    private static final ScriptCompiler COMPILER = new ScriptCompiler(ToolProvider.getSystemJavaCompiler());

    private static final String GOOD = "return List.of(Issue.of(\"found\", Issue.Severity.LOW));";
    private static final String MARKER = "return List.of(Issue.of(\"marker\", Issue.Severity.INFORMATION));";
    private static final String DEAF = "long end = System.nanoTime() + 1_500_000_000L;\n"
            + "while (System.nanoTime() < end) { try { Thread.sleep(10); } catch (InterruptedException e) { } }\n"
            + "return List.of();";

    /** A library folder, the switched-on set and the findings, with the limits kept small so a test is quick. */
    private static final class Rig implements AutoCloseable {
        final Path dir;
        final EnabledScripts enabled;
        final List<Issue> found = Collections.synchronizedList(new ArrayList<>());
        final List<String> alerts = Collections.synchronizedList(new ArrayList<>());
        final MessageStore store;
        final ScanChecks checks;
        /** The requests checks sent, and what the server answers to one (null: it does not answer). */
        final List<HttpMessage> sent = Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.atomic.AtomicBoolean cutShort = new java.util.concurrent.atomic.AtomicBoolean();
        volatile boolean hang;
        volatile java.util.function.Function<HttpMessage, HttpMessage> server = req ->
                new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nvulnerable"));

        Rig() { this(null, 0); }

        Rig(SuiteContext ctx) { this(ctx, 0); }

        /** @param watch how seldom the library's files are looked at for a change made outside the editor, in milliseconds */
        Rig(long watch) { this(null, watch); }

        Rig(SuiteContext ctx, long watch) { this(ctx, watch, 200); }

        /** @param timeout what a check is given on one message, in milliseconds */
        Rig(SuiteContext ctx, long watch, long timeout) { this(ctx, watch, timeout, 5000); }

        /** @param sendingTimeout what a check that sends is given on one message, in milliseconds */
        Rig(SuiteContext ctx, long watch, long timeout, long sendingTimeout) {
            try { dir = Files.createTempDirectory("scan-checks-"); } catch (IOException e) { throw new AssertionError(e); }
            Settings settings = new Settings();
            settings.remove(EnabledScripts.key(ScriptKind.SCAN_CHECK));
            enabled = new EnabledScripts(settings, ScriptKind.SCAN_CHECK);
            store = ctx == null ? new MessageStore() : ctx.store();
            ScanChecks.Findings findings = ctx != null
                    ? new ScanChecks.Findings(ctx::addIssue, ctx::countIssuesWhere, ctx::removeIssuesWhere)
                    : new ScanChecks.Findings(found::add, p -> { synchronized (found) { return (int) found.stream().filter(p).count(); } },
                            p -> { synchronized (found) { int n = 0; for (Issue i : new ArrayList<>(found)) if (p.test(i)) { found.remove(i); n++; } return n; } });
            checks = new ScanChecks(COMPILER, new ScriptLibrary(dir), enabled, findings, alerts::add,
                    (svc, path) -> svc.host().equals("example.test"), store, timeout, 100, watch,
                    new ScanChecks.Sending((svc, request, cancel) -> {
                        sent.add(request);
                        if (hang) {
                            // A server that never answers: held until the check's run is cut short.
                            while (!cancel.cancelled()) Thread.onSpinWait();
                            cutShort.set(true);
                            throw new IOException("cancelled");
                        }
                        return server.apply(request);
                    }, sendingTimeout));
        }

        void write(String name, String body) {
            try { Files.writeString(dir.resolve(name + ".java"), body); } catch (IOException e) { throw new AssertionError(e); }
        }

        void script(String name, String body, boolean on) { write(name, body); if (on) enabled.enable(name, body); }

        /** Saved from the editor: the text changes and a check that was on stays on. */
        void save(String name, String body) { write(name, body); enabled.repin(name, body); }

        long count(String title) { synchronized (found) { return found.stream().filter(i -> i.title().equals(title)).count(); } }

        @Override public void close() { checks.close(); }
    }

    private static LogEntry entry(String tool, String path) { return entry(tool, SVC, path, "hello"); }

    private static LogEntry entry(String tool, HttpService svc, String path, String body) {
        LogEntry e = new LogEntry(tool, svc, new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: " + svc.host() + "\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n" + body)));
        return e;
    }

    private static boolean await(BooleanSupplier condition, long millis) {
        long end = System.nanoTime() + millis * 1_000_000;
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return true;
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return condition.getAsBoolean();
    }

    private static void pause(long millis) {
        try { Thread.sleep(millis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    public void run() {
        Harness.suite("scan checks");

        Harness.test("a finding is on the message it was raised on, with everything the check gave", () -> {
            try (Rig r = new Rig()) {
                r.script("map", "return List.of(Issue.of(\"Leaked key\", Issue.Severity.HIGH).confidence(Issue.Confidence.TENTATIVE)"
                        + ".detail(\"d\").remediation(\"r\").evidence(\"AKIA\").param(\"q\").dedupe(Issue.Dedupe.PARAM));", true);
                r.checks.submit(entry("crawl", "/page"), "Scan 4");
                Expect.isTrue(await(() -> !r.found.isEmpty(), 5000), "a finding");
                Issue i = r.found.get(0);
                Expect.equal(i.title(), "Leaked key", "title");
                Expect.severity(i, Issue.Severity.HIGH);
                Expect.confidence(i, Issue.Confidence.TENTATIVE);
                Expect.equal(i.service(), SVC, "service");
                Expect.equal(i.path(), "/page", "path");
                Expect.param(i, "q");
                Expect.equal(i.detail() + i.remediation() + i.evidence(), "drAKIA", "text");
                Expect.equal(i.dedupeScope(), Issue.Dedupe.PARAM, "dedupe");
                Expect.equal(i.source(), "Scan 4", "source");
                Expect.equal(i.check(), "map", "the check that raised it");
                Expect.notNull(i.request(), "request");
                Expect.notNull(i.response(), "response");
            }
        });

        Harness.test("what a check returns is cut down to the limits, and nulls give nothing", () -> {
            try (Rig r = new Rig()) {
                r.script("many", "List<Issue> l = new ArrayList<>(); for (int i = 0; i < 11; i++) l.add(Issue.of(\"t\" + i, Issue.Severity.LOW)); return l;", true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.found.size() >= 10, 5000), "ten findings");
                pause(200);
                Expect.equal(r.found.size(), 10, "the eleventh is dropped");
            }
            try (Rig r = new Rig()) {
                r.script("long", "return List.of(Issue.of(\"t\".repeat(300), Issue.Severity.LOW).detail(\"d\".repeat(10000)).evidence(\"e\".repeat(5000)));", true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> !r.found.isEmpty(), 5000), "a finding");
                Expect.equal(r.found.get(0).title().length(), 200, "title");
                Expect.equal(r.found.get(0).detail().length(), 4096, "detail");
                Expect.equal(r.found.get(0).evidence().length(), 2048, "evidence");
            }
            try (Rig r = new Rig()) {
                r.script("a-null", "return null;", true);
                r.script("b-hole", "return java.util.Arrays.asList((Issue) null, Issue.of(\"kept\", Issue.Severity.LOW));", true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.count("kept") == 1, 5000), "the real finding");
                pause(200);
                Expect.equal(r.found.size(), 1, "nothing else");
                Expect.equal(r.checks.status("a-null").failed(), 0, "null is not a failure");
            }
        });

        Harness.test("a check in a scan sends a request to its own server and reports what the answer shows", () -> {
            try (Rig r = new Rig()) {
                r.script("probe", "HttpRequestResponse got = http.send(base.request().withHeader(\"X-Probe\", \"1\"));\n"
                        + "if (!got.hasResponse() || !got.response().bodyText().contains(\"vulnerable\")) return List.of();\n"
                        + "return List.of(Issue.of(\"Probe answered\", Issue.Severity.LOW));", true);
                r.checks.submit(entry("crawl", "/page"), "Scan 1", () -> true);
                Expect.isTrue(await(() -> r.count("Probe answered") == 1, 5000), "the finding that rests on the answer");
                Expect.equal(r.sent.size(), 1, "one request sent");
                Expect.equal(r.sent.get(0).header("X-Probe"), "1", "it is the changed request");
                Expect.equal(r.sent.get(0).path(), "/page", "to the message's own path");
            }
        });

        Harness.test("live traffic and a run on the history never send: the check fails with the reason", () -> {
            try (Rig r = new Rig()) {
                r.script("probe", "http.send(base.request()); return List.of();", true);
                r.checks.live(true);
                r.store.add(entry("proxy", "/live"));
                Expect.isTrue(await(() -> r.checks.status("probe").failed() == 1, 5000), "the live run failed");
                Expect.isTrue(r.checks.status("probe").lastError().contains("only while a scan runs"), "says why: " + r.checks.status("probe").lastError());
                r.checks.live(false);
                ScanChecks.Run run = r.checks.runOnHistory("probe", () -> false);
                Expect.equal(run.failed(), 1, "the history run failed too");
                Expect.equal(r.sent.size(), 0, "and nothing was sent");
            }
        });

        Harness.test("a check cannot send to another server, and not more than the limit for one message", () -> {
            try (Rig r = new Rig()) {
                r.script("other", "return List.of(Issue.of(\"x\", Issue.Severity.LOW));", false);
                r.script("elsewhere", "http.send(HttpRequest.of(new osertsuite.core.HttpService(\"other.test\", 80, false), base.request().message()));"
                        + "return List.of(Issue.of(\"left\", Issue.Severity.LOW));", true);
                r.script("many", "for (int i = 0; i < 25; i++) http.send(base.request());\nreturn List.of(Issue.of(\"flood\", Issue.Severity.LOW));", true);
                r.checks.submit(entry("crawl", "/p"), "Scan 1", () -> true);
                Expect.isTrue(await(() -> r.checks.status("elsewhere").failed() == 1 && r.checks.status("many").failed() == 1, 5000), "both failed");
                Expect.isTrue(r.checks.status("elsewhere").lastError().contains("the server it was run for"), r.checks.status("elsewhere").lastError());
                Expect.isTrue(r.checks.status("many").lastError().contains("at most " + osertsuite.script.api.Http.MAX_REQUESTS), r.checks.status("many").lastError());
                Expect.equal(r.sent.size(), osertsuite.script.api.Http.MAX_REQUESTS, "the allowed requests were sent, no more");
                Expect.equal(r.found.size(), 0, "a failed check reports nothing");
            }
        });

        Harness.test("a server that does not answer is a missing response, not a failure of the check", () -> {
            try (Rig r = new Rig()) {
                r.server = req -> null;
                r.script("quiet", "return http.send(base.request()).hasResponse() ? List.of() : List.of(Issue.of(\"no answer\", Issue.Severity.LOW));", true);
                r.checks.submit(entry("crawl", "/p"), "Scan 1", () -> true);
                Expect.isTrue(await(() -> r.count("no answer") == 1, 5000), "the check saw that there was no response");
                Expect.equal(r.checks.status("quiet").failed(), 0, "and did not fail");
            }
        });

        Harness.test("a check that waits on a server for longer than its time is cut short, and the waiting request ends", () -> {
            try (Rig r = new Rig(null, 0, 200, 300)) {
                r.hang = true;
                r.script("slow", "http.send(base.request()); return List.of();", true);
                r.checks.submit(entry("crawl", "/p"), "Scan 1", () -> true);
                Expect.isTrue(await(() -> r.cutShort.get(), 5000), "the request waiting for the server was cancelled");
                Expect.isTrue(await(() -> r.checks.status("slow").failed() == 1, 5000), "the check timed out");
                Expect.isTrue(r.checks.status("slow").lastError().contains("timed out"), r.checks.status("slow").lastError());
            }
        });

        Harness.test("time spent waiting for the server is not counted against a check's own time limit", () -> {
            try (Rig r = new Rig()) {   // a check's own limit is 200 ms; the server keeps this one waiting for longer
                java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
                r.server = req -> {
                    try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nslow answer"));
                };
                r.script("patient", "return List.of(Issue.of(\"answered\", Issue.Severity.LOW).detail(http.send(base.request()).response().bodyText()));", true);
                r.checks.submit(entry("crawl", "/p"), "Scan 1", () -> true);
                pause(500);
                release.countDown();
                Expect.isTrue(await(() -> r.count("answered") == 1, 5000), "it was given the time the server took");
                Expect.equal(r.checks.status("patient").failed(), 0, "and did not time out");
            }
        });

        Harness.test("a scan that is no longer running sends nothing more: the request gets no response", () -> {
            try (Rig r = new Rig()) {
                java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
                r.script("probe", "return List.of(Issue.of(http.send(base.request()).hasResponse() ? \"answered\" : \"silent\", Issue.Severity.LOW));", true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1", running::get);
                Expect.isTrue(await(() -> r.count("answered") == 1, 5000), "answered while running");
                running.set(false);
                r.checks.submit(entry("crawl", "/b"), "Scan 1", running::get);
                Expect.isTrue(await(() -> r.count("silent") == 1, 5000), "silent once it stopped");
                Expect.equal(r.sent.size(), 1, "only the first request was sent");
            }
        });

        Harness.test("a message handed over without permission to send behaves as live traffic does", () -> {
            try (Rig r = new Rig()) {
                r.script("probe", "http.send(base.request()); return List.of();", true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.checks.status("probe").failed() == 1, 5000), "failed");
                Expect.equal(r.sent.size(), 0, "nothing sent");
            }
        });

        Harness.test("a thread a check leaves behind cannot send once the check has returned", () -> {
            try (Rig r = new Rig()) {
                r.script("late", "Thread t = new Thread(() -> { try { Thread.sleep(300); http.send(base.request()); } catch (Exception e) { } });\n"
                        + "t.setDaemon(true); t.start();\nreturn List.of();", true);
                r.checks.submit(entry("crawl", "/p"), "Scan 1", () -> true);
                Expect.isTrue(await(() -> r.checks.status("late").checked() == 1, 5000), "the check returned");
                pause(600);
                Expect.equal(r.sent.size(), 0, "the late request was refused");
            }
        });

        Harness.test("a saved check that has a variable named http of its own still compiles and runs", () -> {
            try (Rig r = new Rig()) {
                r.script("old", "String http = \"http://\"; return List.of(Issue.of(http, Issue.Severity.LOW));", true);
                r.checks.submit(entry("crawl", "/p"), "Scan 1");
                Expect.isTrue(await(() -> r.count("http://") == 1, 5000), "it ran");
            }
        });

        Harness.test("a script that is off never runs, and one that is on runs once for each message", () -> {
            try (Rig r = new Rig()) {
                r.script("off", GOOD, false);
                r.script("zz-marker", MARKER, true);
                for (int n = 0; n < 3; n++) r.checks.submit(entry("crawl", "/p" + n), "Scan 1");
                Expect.isTrue(await(() -> r.count("marker") == 3, 5000), "the marker ran for each message");
                Expect.equal(r.count("found"), 0L, "the check that is off did not run");
                r.enabled.enable("off", GOOD);
                r.checks.libraryChanged("off");   // the library does this when a tick is made
                for (int n = 0; n < 3; n++) r.checks.submit(entry("crawl", "/q" + n), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 3, 5000), "now it runs for each message: " + r.count("found"));
            }
        });

        Harness.test("a check can match on the request as well as the response", () -> {
            try (Rig r = new Rig()) {
                r.script("req", "return base.request().path().equals(\"/secret\") ? List.of(Issue.of(\"by request\", Issue.Severity.LOW)) : List.of();", true);
                r.checks.submit(entry("crawl", "/other"), "Scan 1");
                r.checks.submit(entry("crawl", "/secret"), "Scan 1");
                Expect.isTrue(await(() -> r.count("by request") == 1, 5000), "found on /secret");
                pause(200);
                Expect.equal(r.found.size(), 1, "only there");
            }
        });

        Harness.test("a message without a response, a 101 and an over-large body are not checked", () -> {
            try (Rig r = new Rig()) {
                r.script("found", GOOD, true);
                LogEntry none = new LogEntry("crawl", SVC, new HttpMessage(Bytes.bytes("GET /n HTTP/1.1\r\nHost: example.test\r\n\r\n")));
                LogEntry upgrade = entry("crawl", "/u");
                upgrade.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n")));
                LogEntry big = entry("crawl", SVC, "/b", "x".repeat(3 * 1024 * 1024));
                r.checks.submit(none, "Scan 1");
                r.checks.submit(upgrade, "Scan 1");
                r.checks.submit(big, "Scan 1");
                r.checks.submit(entry("crawl", "/ok"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 1, 5000), "only the ordinary message");
                pause(200);
                Expect.equal(r.found.size(), 1, "nothing else");
                Expect.equal(r.checks.skipped(), 1, "the large body is counted");
            }
        });

        Harness.test("the check sees the body decoded, and the response as the server sent it", () -> {
            try (Rig r = new Rig()) {
                r.script("seen", "return base.response().bodyText().contains(\"AKIA\") && base.response().header(\"X-Secret\") != null"
                        + " ? List.of(Issue.of(\"saw\", Issue.Severity.LOW)) : List.of();", true);
                LogEntry e = entry("proxy", SVC, "/g", "");
                byte[] zipped;
                try {
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    try (java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(out)) { g.write(Bytes.bytes("key AKIA1234")); }
                    zipped = out.toByteArray();
                } catch (IOException ex) { throw new AssertionError(ex); }
                byte[] head = Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nX-Secret: yes\r\n\r\n");
                byte[] sent = java.util.Arrays.copyOf(head, head.length + zipped.length);
                System.arraycopy(zipped, 0, sent, head.length, zipped.length);
                e.setOriginalResponse(new HttpMessage(sent));
                e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nmodified by a rule")));
                r.checks.submit(e, "Scan 1");
                Expect.isTrue(await(() -> r.count("saw") == 1, 5000), "decoded, and the server's own response");
            }
        });

        Harness.test("a throwing, a timing-out and a non-compiling check each fail on their own, the others carry on", () -> {
            try (Rig r = new Rig()) {
                r.script("a-throws", "throw new IllegalStateException(\"boom\");", true);
                r.script("b-bad", "return List.of(nope);", true);
                r.script("c-slow", "Thread.sleep(5000); return List.of();", true);
                r.script("d-good", GOOD, true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 1, 5000), "the good check still found");
                Expect.isTrue(await(() -> r.checks.status("c-slow").failed() == 1, 5000), "the slow one failed");
                Expect.equal(r.checks.status("a-throws").failed(), 1, "throws");
                Expect.isTrue(r.checks.status("a-throws").lastError().contains("boom") && r.checks.status("a-throws").lastError().contains("line 1"), "its error: " + r.checks.status("a-throws").lastError());
                Expect.isTrue(r.checks.status("b-bad").lastError().startsWith("line 1:"), "its error: " + r.checks.status("b-bad").lastError());
                Expect.isTrue(r.checks.status("c-slow").lastError().contains("timed out"), "its error: " + r.checks.status("c-slow").lastError());
                Expect.equal(r.checks.status("d-good").failed(), 0, "the good one");
            }
        });

        Harness.test("a check that overflows the stack fails, and the worker goes on", () -> {
            try (Rig r = new Rig()) {
                r.script("a-deep", "java.util.function.IntUnaryOperator[] f = new java.util.function.IntUnaryOperator[1];\n"
                        + "f[0] = n -> f[0].applyAsInt(n + 1) + 1;\nf[0].applyAsInt(0);\nreturn List.of();", true);
                r.script("b-good", GOOD, true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                r.checks.submit(entry("crawl", "/b"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 2, 5000), "both messages reached the good check");
                Expect.isTrue(r.checks.status("a-deep").failed() >= 1, "the deep one failed");
            }
        });

        Harness.test("five failures in a row switch a check off, once, and a success in between starts the count again", () -> {
            try (Rig r = new Rig()) {
                r.script("flaky", "if (base.request().path().equals(\"/bad\")) throw new RuntimeException(\"x\");\n"
                        + "return List.of(Issue.of(\"ok\", Issue.Severity.LOW));", true);
                for (int n = 0; n < 4; n++) r.checks.submit(entry("crawl", "/bad"), "Scan 1");
                r.checks.submit(entry("crawl", "/fine"), "Scan 1");
                for (int n = 0; n < 4; n++) r.checks.submit(entry("crawl", "/bad"), "Scan 1");
                r.checks.submit(entry("crawl", "/fine2"), "Scan 1");
                Expect.isTrue(await(() -> r.count("ok") == 2, 5000), "both good messages");
                Expect.isFalse(r.checks.status("flaky").switchedOff(), "never five in a row");
            }
            try (Rig r = new Rig()) {
                r.script("bad", "throw new RuntimeException(\"x\");", true);
                for (int n = 0; n < 6; n++) r.checks.submit(entry("crawl", "/p" + n), "Scan 1");
                Expect.isTrue(await(() -> r.checks.status("bad").switchedOff(), 5000), "switched off");
                pause(200);
                Expect.equal(r.alerts.size(), 1, "told once: " + r.alerts);
                Expect.isTrue(r.alerts.get(0).contains("\"bad\"") && r.alerts.get(0).contains("5 messages in a row"), r.alerts.get(0));
                Expect.isFalse(r.enabled.isEnabled("bad", "throw new RuntimeException(\"x\");"), "the tick is off");
                Expect.equal(r.checks.status("bad").failed(), 5, "it was not run again");
            }
        });

        Harness.test("a check that ignores the time limit is switched off at once, and the others keep running", () -> {
            try (Rig r = new Rig()) {
                r.script("a-deaf", DEAF, true);
                r.script("b-good", GOOD, true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 1, 5000), "the good check ran on the same message");
                Expect.isTrue(r.checks.status("a-deaf").switchedOff(), "switched off");
                Expect.isTrue(r.checks.status("a-deaf").offReason().contains("timed out"), r.checks.status("a-deaf").offReason());
                Expect.equal(r.alerts.size(), 1, "told once");
                r.checks.submit(entry("crawl", "/b"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 2, 5000), "and on the next");
            }
        });

        Harness.test("with three scripts that cannot be stopped the lane waits, counts what it dropped, then goes on", () -> {
            // Held for 3 s, so that on a slow machine the first has not ended before the third is given up on and the second message is handed over.
            String deaf = DEAF.replace("1_500_000_000L", "3_000_000_000L");
            try (Rig r = new Rig()) {
                r.script("a1", deaf, true);
                r.script("a2", deaf, true);
                r.script("a3", deaf, true);
                r.script("b-good", GOOD, true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.checks.paused(), 5000), "paused");
                r.checks.submit(entry("crawl", "/b"), "Scan 1");
                Expect.isTrue(await(() -> r.checks.dropped() >= 1, 5000), "a message was dropped while held up");
                Expect.isTrue(await(() -> !r.checks.paused(), 5000), "the scripts ended: not held up any more");
                r.checks.submit(entry("crawl", "/c"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 2, 5000), "checking goes on: " + r.count("found"));
            }
        });

        Harness.test("handing over a message never waits or reads it, and a full queue drops the newest", () -> {
            try (Rig r = new Rig()) {
                r.script("slow", "Thread.sleep(150); return List.of();", true);
                List<LogEntry> entries = new ArrayList<>();
                for (int n = 0; n < 1100; n++) entries.add(entry("crawl", "/p" + n));
                long start = System.nanoTime();
                for (LogEntry e : entries) r.checks.submit(e, "Scan 1");
                long millis = (System.nanoTime() - start) / 1_000_000;
                Expect.isTrue(millis < 250, "1100 hand-overs took " + millis + " ms");
                Expect.isTrue(r.checks.dropped() > 0, "some were dropped");
                LogEntry unreadable = new LogEntry("crawl", SVC, new HttpMessage(Bytes.bytes("GET /x HTTP/1.1\r\nHost: example.test\r\n\r\n"))) {
                    @Override public HttpMessage response() { throw new AssertionError("read on the caller's thread"); }
                    @Override public HttpMessage originalResponse() { throw new AssertionError("read on the caller's thread"); }
                    @Override public HttpMessage responseForScanning() { throw new AssertionError("read on the caller's thread"); }
                };
                r.checks.submit(unreadable, "Scan 1");   // must not throw
            }
        });

        Harness.test("with nothing switched on, messages are not even queued, and ticking one starts them again", () -> {
            try (Rig r = new Rig(600_000)) {   // looks again only when told, in this test
                r.script("idle", GOOD, false);
                r.checks.submit(entry("crawl", "/first"), "Scan 1");   // the worker finds that nothing is on
                Expect.isTrue(await(() -> !r.checks.submit(entry("crawl", "/x"), "Scan 1"), 5000), "not queued any more");
                Expect.equal(r.checks.dropped(), 0, "and not counted as dropped");
                r.enabled.enable("idle", GOOD);
                r.checks.libraryChanged("idle");
                r.checks.submit(entry("crawl", "/again"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 1, 5000), "queued and checked again");
            }
        });

        Harness.test("a change to what is switched on, made without telling the library, is seen on the next message", () -> {
            try (Rig r = new Rig()) {
                r.script("x", GOOD, true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 1, 5000), "on");
                r.enabled.disable("x");   // as when settings are loaded: no libraryChanged
                r.checks.submit(entry("crawl", "/b"), "Scan 1");
                r.checks.submit(entry("crawl", "/c"), "Scan 1");
                pause(400);
                Expect.equal(r.count("found"), 1L, "off at once");
                r.enabled.enable("x", GOOD);
                r.checks.submit(entry("crawl", "/d"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 2, 5000), "and on again, even though nothing was queued while it was off");
            }
        });

        Harness.test("an untick is never undone by a rebuild that was under way", () -> {
            try (Rig r = new Rig()) {
                r.script("a", "return List.of(Issue.of(\"a\", Issue.Severity.LOW));", true);
                r.script("b", "return List.of(Issue.of(\"b\", Issue.Severity.LOW));", true);
                String bBody = "return List.of(Issue.of(\"b\", Issue.Severity.LOW));";
                Thread flipper = new Thread(() -> {
                    for (int n = 0; n < 150; n++) {
                        if (n % 2 == 0) r.enabled.disable("b"); else r.enabled.enable("b", bBody);
                        r.checks.libraryChanged("b");
                    }
                });
                flipper.start();
                for (int n = 0; n < 150; n++) r.checks.submit(entry("crawl", "/p" + n), "Scan 1");
                try { flipper.join(10000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                r.enabled.disable("b");   // the last word: b is off
                r.checks.libraryChanged("b");
                pause(500);
                long bBefore = r.count("b"), aBefore = r.count("a");
                for (int n = 0; n < 20; n++) r.checks.submit(entry("crawl", "/q" + n), "Scan 1");
                Expect.isTrue(await(() -> r.count("a") >= aBefore + 20, 10000), "the check that is on runs on all twenty");
                Expect.equal(r.count("b"), bBefore, "the one that was unticked does not run on any");
            }
        });

        Harness.test("a rebuild does not give another check's failures a fresh start", () -> {
            try (Rig r = new Rig()) {
                r.script("flaky", "if (base.request().path().equals(\"/bad\")) throw new RuntimeException(\"x\");\nreturn List.of();", true);
                for (int n = 0; n < 4; n++) r.checks.submit(entry("crawl", "/bad"), "Scan 1");
                Expect.isTrue(await(() -> r.checks.status("flaky").failed() == 4, 5000), "four failures");
                r.checks.libraryChanged(null);   // another script was saved, say
                r.checks.submit(entry("crawl", "/bad"), "Scan 1");
                Expect.isTrue(await(() -> r.checks.status("flaky").switchedOff(), 5000), "the fifth in a row still switches it off");
            }
        });

        Harness.test("a finding holds its own copy of the response, not the history's", () -> {
            try (Rig r = new Rig()) {
                r.script("copy", GOOD, true);
                LogEntry e = entry("crawl", "/a");
                byte[] before = e.response().raw().clone();
                r.checks.submit(e, "Scan 1");
                Expect.isTrue(await(() -> !r.found.isEmpty(), 5000), "a finding");
                r.found.get(0).response().setBody(Bytes.bytes("changed"));
                r.found.get(0).request().setHeader("X-Changed", "1");
                Expect.isTrue(java.util.Arrays.equals(e.response().raw(), before), "the entry's response is as it was");
                Expect.isNull(e.request().header("X-Changed"), "and its request");
            }
        });

        Harness.test("closing returns at once, even while a check is being stopped", () -> {
            Rig r = new Rig();
            r.script("deaf", DEAF, true);
            r.checks.submit(entry("crawl", "/a"), "Scan 1");
            pause(100);
            long start = System.nanoTime();
            r.close();
            Expect.isTrue((System.nanoTime() - start) / 1_000_000 < 1000, "closed in " + (System.nanoTime() - start) / 1_000_000 + " ms");
        });

        Harness.test("one site-wide finding on fifty paths is one issue with fifty places", () -> {
            SuiteContext ctx = new SuiteContext();
            try (Rig r = new Rig(ctx)) {
                r.script("site", "return List.of(Issue.of(\"Missing header\", Issue.Severity.LOW).dedupe(Issue.Dedupe.SITE));", true);
                for (int n = 0; n < 50; n++) r.checks.submit(entry("crawl", "/p" + n), "Scan 1");
                Expect.isTrue(await(() -> ctx.issues().size() == 1 && ctx.issues().get(0).locationCount() == 50, 10000), "one issue, fifty places");
                Expect.equal(ctx.issues().get(0).check(), "site", "raised by the check");
                Expect.equal(ctx.issues().get(0).source(), "Scan 1", "source");
            }
        });

        Harness.test("when the history is replaced, queued work is dropped and a run under way adds nothing", () -> {
            // The check says when it has begun and waits to be let go, so that the change comes while it runs, however slow the machine.
            String begun = "ot.scanChecksTest.begun", go = "ot.scanChecksTest.go";
            try (Rig r = new Rig(null, 0, 10_000)) {
                r.script("slow", "System.setProperty(\"" + begun + "\", \"yes\"); while (System.getProperty(\"" + go + "\") == null) Thread.sleep(5); "
                        + "return List.of(Issue.of(\"late\", Issue.Severity.LOW));", true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> System.getProperty(begun) != null, 5000), "the first is being checked");
                r.checks.submit(entry("crawl", "/b"), "Scan 1");
                r.checks.submit(entry("crawl", "/c"), "Scan 1");
                r.checks.generationChanged();
                System.setProperty(go, "yes");
                r.checks.submit(entry("crawl", "/d"), "Scan 1");   // checked after all of those, were they still to be
                Expect.isTrue(await(() -> r.count("late") == 1, 5000), "work after the change is checked");
                pause(100);
                Expect.equal(r.found.size(), 1, "and nothing from before it");
            } finally {
                System.clearProperty(begun);
                System.clearProperty(go);
            }
        });

        Harness.test("a script saved while on is used next; an outside edit leaves it off", () -> {
            try (Rig r = new Rig()) {
                r.script("edit", "return List.of(Issue.of(\"v1\", Issue.Severity.LOW));", true);
                r.script("zz-marker", MARKER, true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.count("v1") == 1, 5000), "v1");
                r.save("edit", "return List.of(Issue.of(\"v2\", Issue.Severity.LOW));");
                r.checks.submit(entry("crawl", "/b"), "Scan 1");
                Expect.isTrue(await(() -> r.count("v2") == 1, 5000), "saved from the editor: v2 runs");
                Expect.isTrue(await(() -> r.count("marker") == 2, 5000), "the second message's marker has been counted");   // else it would be taken for the third's
                r.write("edit", "return List.of(Issue.of(\"v3\", Issue.Severity.LOW));");
                long markers = r.count("marker");
                r.checks.submit(entry("crawl", "/c"), "Scan 1");
                Expect.isTrue(await(() -> r.count("marker") == markers + 1, 5000), "the message was checked");
                Expect.equal(r.count("v3"), 0L, "an outside edit does not run");
            }
        });

        Harness.test("an entry whose body was moved to disk is checked", () -> {
            try (Rig r = new Rig()) {
                r.script("disk", "return base.response().bodyText().contains(\"AKIA\") ? List.of(Issue.of(\"on disk\", Issue.Severity.LOW)) : List.of();", true);
                MessageStore disk = new MessageStore();
                try { disk.useDiskStore(Files.createTempDirectory("scan-checks-disk-")); } catch (IOException e) { throw new AssertionError(e); }
                LogEntry e = entry("proxy", SVC, "/d", "<html>key AKIA1234</html>");
                disk.add(e);
                Expect.isTrue(await(e::offloaded, 5000), "moved to disk");
                r.checks.submit(e, "Scan 1");
                Expect.isTrue(await(() -> r.count("on disk") == 1, 5000), "checked");
            }
        });

        Harness.test("live: in-scope proxy traffic with a response is checked; other tools and sites are not; off stops it", () -> {
            try (Rig r = new Rig()) {
                r.script("found", GOOD, true);
                r.checks.live(true);
                r.store.add(entry("repeater", "/r"));
                r.store.add(entry("intruder", "/i"));
                r.store.add(entry("proxy", new HttpService("other.test", 80, false), "/o", "x"));
                r.store.add(new LogEntry("proxy", SVC, new HttpMessage(Bytes.bytes("GET /n HTTP/1.1\r\nHost: example.test\r\n\r\n"))));
                r.store.add(entry("proxy", "/in1"));
                r.store.add(entry("proxy", "/in2"));
                Expect.isTrue(await(() -> r.count("found") == 2, 5000), "the two in-scope proxy messages");
                pause(300);
                Expect.equal(r.found.size(), 2, "and no others");
                Expect.equal(r.found.get(0).source(), "Live audit", "source");
                r.checks.live(false);
                r.store.add(entry("proxy", "/after"));
                pause(300);
                Expect.equal(r.found.size(), 2, "nothing after it was turned off");
            }
        });

        Harness.test("run on history checks proxy and crawl messages in scope, needs no tick, and can be stopped", () -> {
            try (Rig r = new Rig()) {
                r.script("hist", GOOD, false);
                r.store.add(entry("proxy", "/p"));
                r.store.add(entry("crawl", "/c"));
                r.store.add(entry("repeater", "/r"));
                r.store.add(entry("intruder", "/i"));
                r.store.add(entry("proxy", new HttpService("other.test", 80, false), "/o", "x"));
                ScanChecks.Run run = r.checks.runOnHistory("hist", () -> false);
                Expect.equal(run.checked(), 2, "two messages");
                Expect.equal(run.findings(), 2, "two findings");
                Expect.isFalse(run.stopped(), "not stopped");
                Expect.equal(r.found.get(0).source(), "Custom check: hist", "source");
                int[] asked = {0};
                ScanChecks.Run cut = r.checks.runOnHistory("hist", () -> asked[0]++ >= 1);
                Expect.isTrue(cut.stopped() && cut.checked() == 1, "stopped after one: " + cut);
                Expect.equal(r.checks.runOnHistory("missing", () -> false).failed(), 1, "a script that is not there is a failure, not an error");
            }
        });

        Harness.test("run on history and a scan at once lose and repeat nothing", () -> {
            try (Rig r = new Rig()) {
                r.script("both", GOOD, true);
                for (int n = 0; n < 200; n++) r.store.add(entry("proxy", "/h" + n));
                Thread scan = new Thread(() -> { for (int n = 0; n < 200; n++) r.checks.submit(entry("crawl", "/s" + n), "Scan 1"); });
                scan.start();
                ScanChecks.Run run = r.checks.runOnHistory("both", () -> false);
                try { scan.join(5000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                Expect.equal(run.checked(), 200, "the history");
                Expect.isTrue(await(() -> r.count("found") == 400, 10000), "every message once: " + r.count("found"));
            }
        });

        Harness.test("a returned list that misbehaves fails its check and never stops the worker", () -> {
            try (Rig r = new Rig()) {
                r.script("a-deep", "return new java.util.AbstractList<Issue>() { public int size() { return 1; } public Issue get(int i) { return get(i); } };", true);
                r.script("b-endless", "return new java.util.AbstractList<Issue>() { public int size() { return Integer.MAX_VALUE; }"
                        + " public Issue get(int i) { return Issue.of(\"e\" + i, Issue.Severity.LOW); } };", true);
                r.script("c-good", GOOD, true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                r.checks.submit(entry("crawl", "/b"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 2, 10000), "the worker went on to both messages");
                Expect.isTrue(r.checks.status("a-deep").failed() >= 1, "the deep list failed its check");
                Expect.equal(r.found.stream().filter(i -> i.title().startsWith("e")).count(), 20L, "ten of the endless list for each message");
            }
        });

        Harness.test("run on history ends at a script that cannot be stopped, and leaves the lane alone", () -> {
            try (Rig r = new Rig()) {
                r.script("deaf", DEAF, false);
                r.script("zz-marker", MARKER, true);
                for (int n = 0; n < 30; n++) r.store.add(entry("proxy", "/p" + n));
                long start = System.nanoTime();
                ScanChecks.Run run = r.checks.runOnHistory("deaf", () -> false);
                Expect.isTrue((System.nanoTime() - start) / 1_000_000 < 3000, "ended at once, not after 30 time-outs");
                Expect.isTrue(run.failed() >= 1 && run.stopped(), "reported as stopped: " + run);
                Expect.isTrue(r.checks.status("deaf").lastError().contains("could not be stopped"), r.checks.status("deaf").lastError());
                Expect.isFalse(r.checks.paused(), "one script held up: the lane goes on");
                r.checks.submit(entry("crawl", "/after"), "Scan 1");
                Expect.isTrue(await(() -> r.count("marker") == 1, 5000), "scans are still checked");
            }
        });

        Harness.test("run on history of a script that does not compile reports it once and does not go through the history", () -> {
            try (Rig r = new Rig()) {
                r.script("broken", "return List.of(nope);", false);
                for (int n = 0; n < 50; n++) r.store.add(entry("proxy", "/p" + n));
                ScanChecks.Run run = r.checks.runOnHistory("broken", () -> false);
                Expect.equal(run.checked(), 0, "nothing was checked");
                Expect.equal(run.failed(), 1, "one failure");
                Expect.isTrue(r.checks.status("broken").lastError().startsWith("line 1:"), r.checks.status("broken").lastError());
            }
        });

        Harness.test("two runs on history in a row show the second, not the sum", () -> {
            try (Rig r = new Rig()) {
                r.script("hist", GOOD, false);
                for (int n = 0; n < 3; n++) r.store.add(entry("proxy", "/p" + n));
                r.checks.runOnHistory("hist", () -> false);
                r.checks.runOnHistory("hist", () -> false);
                ScanChecks.Status st = r.checks.status("hist");
                Expect.equal(st.checked(), 3, "checked");
                Expect.equal(st.findings(), 3, "findings");
                Expect.equal(st.lastScope(), "history", "scope");
            }
        });

        Harness.test("a check that switched itself off works again once it is fixed and ticked", () -> {
            try (Rig r = new Rig()) {
                r.script("flaky", "throw new RuntimeException(\"x\");", true);
                for (int n = 0; n < 6; n++) r.checks.submit(entry("crawl", "/p" + n), "Scan 1");
                Expect.isTrue(await(() -> r.checks.status("flaky").switchedOff(), 5000), "switched off");
                for (int n = 0; n < 3; n++) r.store.add(entry("proxy", "/h" + n));
                r.save("flaky", GOOD);
                r.enabled.enable("flaky", GOOD);
                r.checks.libraryChanged("flaky");
                ScanChecks.Run run = r.checks.runOnHistory("flaky", () -> false);
                Expect.equal(run.checked(), 3, "the run does not skip it");
                Expect.isFalse(r.checks.status("flaky").switchedOff(), "no longer switched off");
                r.checks.submit(entry("crawl", "/again"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") >= 4, 5000), "and scans use it again");
            }
        });

        Harness.test("ticking and unticking take effect at once, however seldom the library is read", () -> {
            try (Rig r = new Rig(600_000)) {
                r.script("x", GOOD, true);
                r.checks.submit(entry("crawl", "/a"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 1, 5000), "on");
                r.enabled.disable("x");
                r.checks.libraryChanged(null);
                r.checks.submit(entry("crawl", "/b"), "Scan 1");
                pause(300);
                Expect.equal(r.count("found"), 1L, "unticked: not run");
                r.enabled.enable("x", GOOD);
                r.checks.libraryChanged(null);
                r.checks.submit(entry("crawl", "/c"), "Scan 1");
                Expect.isTrue(await(() -> r.count("found") == 2, 5000), "ticked again: run");
            }
        });
    }
}
