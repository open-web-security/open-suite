package osertsuite.script;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

import osertsuite.core.Debug;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.MessageStore;
import osertsuite.script.api.Http;
import osertsuite.script.api.HttpRequest;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.HttpResponse;
import osertsuite.script.api.Utilities;

/**
 * Runs the switched-on scan checks on the messages a scan, the live audit or
 * the history gives them, and turns what they return into findings.
 *
 * <p>Nothing here waits for a check: the proxy and the scanner only hand a
 * message to a queue, and one worker thread of its own does the rest. A check
 * that fails five messages in a row, or that cannot be interrupted when its
 * time is up, is switched off; the others carry on.
 *
 * <p>Why it is one class: the parts (the library, the pins of what is switched
 * on, the compiler, the runner, the decoder) are separate and reusable, and
 * this is where they meet for the one kind that works on a stream of messages
 * off the caller's thread. A kind that works another way, such as a column
 * computed for a visible row, would use the same parts without this queue.
 */
public final class ScanChecks {

    /**
     * Where findings go, are counted and are taken back from: the suite's issue set, or a list in a test.
     * The two counting functions take a test of an issue and give how many issues passed it.
     */
    public record Findings(Consumer<osertsuite.core.Issue> add, ToIntFunction<Predicate<osertsuite.core.Issue>> countWhere,
                           ToIntFunction<Predicate<osertsuite.core.Issue>> removeWhere) {}

    /**
     * How a check sends during a scan. The sender is told the {@code cancel} of the check's run, which is
     * cancelled when the run ends early, so a request still waiting for a server is cut short.
     * {@code timeoutMillis} is the most time a check is given, over its own limit, for waiting on servers.
     */
    public record Sending(Sender sender, long timeoutMillis) {
        /** Sends one request on behalf of a check. */
        @FunctionalInterface
        public interface Sender {
            osertsuite.core.HttpMessage send(HttpService target, osertsuite.core.HttpMessage request, osertsuite.core.HttpClient.Cancel cancel) throws java.io.IOException;
        }
    }

    /** What is known of one check, for the library to show. */
    public record Status(boolean switchedOff, String offReason, long offAt, long lastRunAt, String lastScope,
                         int checked, int findings, int failed, String lastError) {}

    /** The result of a run over the history. */
    public record Run(int checked, int findings, int failed, boolean stopped) {}

    static final int QUEUE_SIZE = 1000;
    static final int MAX_BODY = 2 * 1024 * 1024;
    static final int MAX_ISSUES = 10, MAX_TITLE = 200, MAX_TEXT = 4096, MAX_EVIDENCE = 2048;
    static final int FAILURES_IN_A_ROW = 5;

    /** A message to check. {@code checkScope}: the live audit's messages are tested against the scope on the worker, a scan's already were. */
    private record Job(LogEntry entry, String source, boolean checkScope, BooleanSupplier sends, int generation) {}

    private static final BooleanSupplier NEVER = () -> false;

    private record Active(String name, String source, Compiled<CheckFn> compiled) {}

    /** What one message gave: how many checks ran, findings and failures, and whether the run should end here. */
    private record Counts(int checked, int findings, int failed, boolean cut) {
        static final Counts NONE = new Counts(0, 0, 0, false);
    }

    /**
     * The time a check has spent waiting for servers while it ran on one message, which is not counted against its
     * time limit, up to {@code cap}: a check that sends is slow because servers are, not because it is stuck.
     */
    private static final class Waiting {
        /** A request that is being waited on. */
        @FunctionalInterface
        interface Call<T> { T run() throws java.io.IOException; }

        private final long capMillis;
        private final AtomicLong doneNanos = new AtomicLong();
        private volatile long sinceNanos;   // when the request now waiting began; 0 when none is

        Waiting(long capMillis) { this.capMillis = capMillis; }

        <T> T during(Call<T> request) throws java.io.IOException {
            sinceNanos = System.nanoTime();
            try {
                return request.run();
            } finally {
                doneNanos.addAndGet(System.nanoTime() - sinceNanos);
                sinceNanos = 0;
            }
        }

        long millis() {
            long since = sinceNanos;
            long nanos = doneNanos.get() + (since == 0 ? 0 : System.nanoTime() - since);
            return Math.min(capMillis, nanos / 1_000_000);
        }
    }

    /** What the worker, the history run and the library all read and write, so every field is atomic. */
    private static final class State {
        final AtomicInteger inARow = new AtomicInteger();
        final AtomicInteger checked = new AtomicInteger(), findings = new AtomicInteger(), failed = new AtomicInteger();
        final AtomicLong lastRunAt = new AtomicLong(), offAt = new AtomicLong();
        volatile boolean switchedOff;
        volatile String offReason = "", lastScope = "", lastError = "";

        /** The user fixed it and ticked it: it gets a fresh start. */
        void reenable() { switchedOff = false; inARow.set(0); }

        /** A message is about to be checked as part of {@code scope}; the counts shown are those of the latest scope. */
        void begin(String scope) {
            if (!scope.equals(lastScope)) {
                lastScope = scope;
                checked.set(0); findings.set(0); failed.set(0);
            }
            lastRunAt.set(System.currentTimeMillis());
            checked.incrementAndGet();
        }
    }

    private final ScriptCompiler compiler;
    private final ScriptLibrary library;
    private final EnabledScripts enabled;
    private final Findings findings;
    private final Consumer<String> alert;
    private final BiPredicate<HttpService, String> inScope;
    private final MessageStore store;
    private final ScriptRunner runner;
    private final long watchMillis;
    private final Sending sending;

    private final BlockingQueue<Job> queue = new ArrayBlockingQueue<>(QUEUE_SIZE);
    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final AtomicInteger generation = new AtomicInteger();
    private final AtomicInteger dropped = new AtomicInteger(), skipped = new AtomicInteger();
    private volatile List<Active> snapshot = List.of();
    private final AtomicLong changes = new AtomicLong();   // counts what the library and the UI said had changed
    private volatile long builtFor = -1;          // the count the snapshot was made for
    private volatile long builtStamp;             // what the library and the choice looked like then
    private volatile long lookedAt = System.nanoTime();   // when they were last looked at
    private volatile boolean none;                // the snapshot had no check in it: messages are queued only now and then, to look again
    private volatile boolean closed;
    private volatile Thread worker;
    private MessageStore.Listener live;

    /**
     * @param inScope        whether a message is in scope; applied to the live audit's messages
     * @param timeoutMillis  what a check is given on one message
     * @param graceMillis    how long a check is given to end after it was told to
     * @param watchMillis    how seldom the library's files are looked at for a change made outside the editor
     * @param sending        how a check sends requests during a scan; null when it cannot
     */
    public ScanChecks(ScriptCompiler compiler, ScriptLibrary library, EnabledScripts enabled, Findings findings,
                      Consumer<String> alert, BiPredicate<HttpService, String> inScope, MessageStore store,
                      long timeoutMillis, long graceMillis, long watchMillis, Sending sending) {
        this.compiler = compiler;
        this.library = library;
        this.enabled = enabled;
        this.findings = findings;
        this.alert = alert;
        this.inScope = inScope;
        this.store = store;
        this.runner = new ScriptRunner(timeoutMillis, graceMillis);
        this.watchMillis = watchMillis;
        this.sending = sending;
    }

    // ---- handing messages over

    /** Hand over a message of a scan, as {@code source} ("Scan 3"); the checks do not send for it. Never waits; false when it was not queued. */
    public boolean submit(LogEntry entry, String source) { return submit(entry, source, NEVER); }

    /**
     * As {@link #submit(LogEntry, String)}, and the checks may send requests for the message while
     * {@code requestsAllowed} is true: it is asked at every request, so a scan that is paused or stopped
     * sends nothing more, and the request that was to be sent gets no response.
     */
    public boolean submit(LogEntry entry, String source, BooleanSupplier requestsAllowed) {
        return offer(new Job(entry, source, false, requestsAllowed, generation.get()));
    }

    private boolean offer(Job job) {
        if (closed) return false;
        // Nothing is switched on: nothing to queue, except one message in a while, which makes the worker look again.
        if (none && (System.nanoTime() - lookedAt) / 1_000_000 < watchMillis) return false;
        startWorker();
        if (queue.offer(job)) return true;
        dropped.incrementAndGet();
        return false;
    }

    /** Messages that were not checked because the queue was full, or the lane was held up. */
    public int dropped() { return dropped.get(); }

    /** Messages that were not checked because their body, decoded, was over the limit. */
    public int skipped() { return skipped.get(); }

    /** True while scripts that could not be stopped are still running and no more are started. */
    public boolean paused() { return runner.abandoned() >= ScriptRunner.MAX_ABANDONED; }

    /** Which checks are switched on, shared with the library's ticks. */
    public EnabledScripts enabled() { return enabled; }

    /** True while proxied traffic is being checked. */
    public synchronized boolean isLive() { return live != null; }

    /**
     * The library or the choice of checks changed: the next message sees the new set at once. A check
     * that switched itself off is given another chance when its name is given (the user fixed and ticked it).
     */
    public void libraryChanged(String name) {
        if (name != null) {
            State st = states.get(name);
            if (st != null) st.reenable();
        }
        none = false;
        changes.incrementAndGet();
    }

    /** The history was replaced (a project was opened): queued work and the work under way belong to the old one. */
    public void generationChanged() {
        generation.incrementAndGet();
        queue.clear();
    }

    /** Check the proxy's traffic as it passes, in scope, or stop doing so. */
    public synchronized void live(boolean on) {
        if (on && live == null) {
            live = new MessageStore.Listener() {
                // Runs on the proxy's thread under the store's lock: only a tool test and an offer, nothing that reads a body.
                @Override public void entryAdded(LogEntry e) {
                    if ("proxy".equals(e.tool())) offer(new Job(e, "Live audit", true, NEVER, generation.get()));
                }
                @Override public void entryUpdated(LogEntry e) { }
            };
            store.addListener(live);
        } else if (!on && live != null) {
            store.removeListener(live);
            live = null;
        }
    }

    // ---- what the library shows

    public Status status(String name) {
        State s = states.get(name);
        if (s == null) return new Status(false, "", 0, 0, "", 0, 0, 0, "");
        return new Status(s.switchedOff, s.offReason, s.offAt.get(), s.lastRunAt.get(), s.lastScope,
                s.checked.get(), s.findings.get(), s.failed.get(), s.lastError);
    }

    /** How many findings the check has raised that are still in the issue set. */
    public int findingCount(String check) { return findings.countWhere().applyAsInt(i -> check.equals(i.check())); }

    /** Take the findings of one check out of the issue set; how many were taken out. */
    public int removeFindings(String check) { return findings.removeWhere().applyAsInt(i -> check.equals(i.check())); }

    // ---- running over the history

    /**
     * Run one check, as saved, on the in-scope proxy and crawl history, on the
     * caller's thread. The check need not be switched on. Findings are added as
     * "Custom check: name". The counts of the run are its own: the worker's messages
     * for the same check do not mix into them, and an earlier run is not added to.
     */
    public Run runOnHistory(String name, BooleanSupplier stopped) {
        int gen = generation.get();
        String source = library.scripts().get(name);
        State state = state(name);
        if (source == null) { state.lastError = "the script was not found"; return new Run(0, 0, 1, false); }
        Active check = new Active(name, source, compiler.compileCheck(source));
        if (!check.compiled().ok()) {
            // Said once: it would only fail on every message.
            state.lastError = String.join("; ", check.compiled().errors());
            return new Run(0, 0, 1, false);
        }
        boolean wasOn = enabled.isEnabled(name, source);
        if (wasOn) state.reenable();
        int checked = 0, found = 0, failed = 0;
        boolean cut = false;
        for (LogEntry e : store.all()) {
            if (stopped.getAsBoolean() || gen != generation.get()) { cut = true; break; }
            if (!"proxy".equals(e.tool()) && !"crawl".equals(e.tool())) continue;
            if (paused()) {
                state.lastError = "scripts that could not be stopped are still running: the run was ended";
                failed++;
                cut = true;
                break;
            }
            Counts c = process(e, "Custom check: " + name, "history", true, NEVER, gen, List.of(check), wasOn, false, stopped);
            checked += c.checked; found += c.findings; failed += c.failed;
            if (c.cut) { cut = true; break; }   // a script that will not stop: no more are started for it
            if (wasOn && state.switchedOff) { cut = true; break; }   // it switched itself off: nothing more to run
        }
        state.lastScope = "history";
        state.lastRunAt.set(System.currentTimeMillis());
        state.checked.set(checked); state.findings.set(found); state.failed.set(failed);
        return new Run(checked, found, failed, cut);
    }

    // ---- the worker

    private void startWorker() {
        if (worker != null) return;
        synchronized (this) {
            if (worker != null || closed) return;
            Thread t = new Thread(this::work, "osertsuite-scan-checks");
            t.setDaemon(true);
            worker = t;
            t.start();
        }
    }

    private void work() {
        while (!closed) {
            Job job;
            try { job = queue.take(); } catch (InterruptedException e) { return; }
            if (closed) return;
            if (job.generation() != generation.get()) continue;
            if (paused()) { dropped.incrementAndGet(); continue; }
            try {
                process(job.entry(), job.source(), job.source(), job.checkScope(), job.sends(), job.generation(), checks(), true, true, () -> false);
            } catch (Throwable e) {
                // Whatever went wrong with this message, the worker goes on to the next.
                Debug.error("a scan check could not be run on a message", e);
            }
        }
    }

    /** Stop the worker. Returns within a second, whatever a check is doing. */
    public void close() {
        closed = true;
        live(false);
        queue.clear();
        Thread w = worker;
        if (w != null) {
            // Woken, not interrupted: an interrupt that lands while the compiler is working can break the one it shares.
            queue.offer(new Job(null, "", false, NEVER, -1));
            try { w.join(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    /**
     * The scripts that are switched on, as they are now. They are read again when the library or the UI said
     * something changed, or when the folder's files or the choice are not what they were (an edit made outside
     * the editor, settings that were loaded). The count of changes is read before the library is, and the
     * snapshot is marked with it, so a change that comes while it is being made is not lost: the next
     * message makes it again.
     */
    private List<Active> checks() {
        long c = changes.get();
        long t = System.nanoTime();
        if (builtFor == c && (t - lookedAt) / 1_000_000 < watchMillis) return snapshot;
        lookedAt = t;
        long stamp = library.stamp() * 31 + enabled.stamp();
        if (builtFor == c && stamp == builtStamp) return snapshot;
        List<Active> next = new ArrayList<>();
        for (Map.Entry<String, String> s : library.scripts().entrySet()) {
            if (!enabled.isEnabled(s.getKey(), s.getValue())) continue;
            State st = state(s.getKey());
            // Ticked again after it switched itself off. Under the lock the switch-off takes: it unticks before it marks.
            synchronized (st) { if (st.switchedOff && enabled.isEnabled(s.getKey(), s.getValue())) st.reenable(); }
            next.add(new Active(s.getKey(), s.getValue(), compiler.compileCheck(s.getValue())));
        }
        snapshot = List.copyOf(next);
        builtFor = c;
        builtStamp = stamp;
        none = next.isEmpty();
        if (changes.get() != c) none = false;   // something changed while this was made: look again at once
        return snapshot;
    }

    private State state(String name) { return states.computeIfAbsent(name, n -> new State()); }

    /**
     * Run each of {@code checks} on one message and add what they return.
     *
     * @param sends  true while the checks may send requests: only for what a scan found, never for live traffic or the history
     * @param tally  the counts the library shows are kept as the messages go (a scan or the live audit); a run on
     *               the history keeps its own and writes them at its end
     * @param stop   ends the check that is running, for a run on the history that is stopped
     */
    private Counts process(LogEntry entry, String source, String scope, boolean checkScope, BooleanSupplier sends, int gen,
                           List<Active> checks, boolean switchOffOnFailure, boolean tally, BooleanSupplier stop) {
        if (checks.isEmpty()) return Counts.NONE;
        HttpMessage request = entry.request();
        HttpMessage response = entry.responseForScanning();
        if (request == null || response == null || response.statusCode() == 101) return Counts.NONE;
        if (checkScope && !inScope.test(entry.service(), request.path())) return Counts.NONE;
        BodyDecoder.Decoded decoded = BodyDecoder.decode(response, MAX_BODY);
        if (decoded.tooLarge()) { skipped.incrementAndGet(); return Counts.NONE; }
        HttpRequestResponse rr = new HttpRequestResponse(HttpRequest.of(entry.service(), request), HttpResponse.of(decoded.message()));

        int checked = 0, found = 0, failed = 0;
        boolean cut = false;
        // One allowance of waiting for servers for the whole message, so several checks cannot each hold the lane for the cap.
        Waiting waiting = new Waiting(sending != null && sends != NEVER ? sending.timeoutMillis() : 0);
        for (Active check : checks) {
            State st = state(check.name());
            if (st.switchedOff && switchOffOnFailure) continue;
            if (tally) st.begin(scope);
            checked++;

            String problem = null;
            boolean abandoned = false;
            List<osertsuite.script.api.Issue> result = List.of();
            if (!check.compiled().ok()) {
                problem = String.join("; ", check.compiled().errors());
            } else {
                Utilities utilities = new Utilities(s -> { });
                osertsuite.core.HttpClient.Cancel cancel = new osertsuite.core.HttpClient.Cancel();
                Http http = sending != null && sends != NEVER
                        ? Http.to(entry.service(), (svc, msg) -> sends.getAsBoolean() ? waiting.during(() -> sending.sender().send(svc, msg, cancel)) : null)
                        : Http.unavailable("a check can send requests only while a scan runs, not on live traffic or the history");
                // The returned list is the script's own object: it is read inside the run, under the time limit and the catch.
                ScriptRunner.Result<List<osertsuite.script.api.Issue>> ran = runner.call(
                        () -> copyOf(check.compiled().fn().check(rr, utilities, http)), () -> closed || stop.getAsBoolean(), waiting::millis);
                // A request still waiting for a server when the run was ended is cut short. A run that finished left
                // nothing waiting, and its connection may already serve someone else.
                http.close();   // a thread the check left behind can send nothing more
                if (ran.outcome() != ScriptRunner.Outcome.DONE) cancel.cancel();
                abandoned = ran.abandoned();
                cut |= abandoned;
                switch (ran.outcome()) {
                    case STOPPED -> { return new Counts(checked, found, failed, true); }   // closing, or the user's stop
                    case TIMEOUT -> problem = "timed out after " + ScriptRunner.seconds(runner.timeoutMillis() + waiting.millis()) + " s on " + request.path()
                            + (abandoned ? "; it could not be stopped" : "");
                    case DONE -> {
                        if (ran.thrown() != null) problem = ScriptEngine.describe(ran.thrown(), check.compiled().className());
                        else result = ran.value();
                    }
                }
            }

            if (problem != null) {
                failed++;
                if (tally) st.failed.incrementAndGet();
                st.lastError = problem;
                int row = st.inARow.incrementAndGet();
                if (switchOffOnFailure && (abandoned || row >= FAILURES_IN_A_ROW)) {
                    switchOff(check.name(), st, abandoned ? problem : "failed " + FAILURES_IN_A_ROW + " messages in a row: " + problem);
                }
                continue;
            }
            st.inARow.set(0);
            st.lastError = "";
            if (gen != generation.get()) continue;   // the project changed under the run: nothing is added to the new one
            for (osertsuite.script.api.Issue f : result) findings.add().accept(map(f, check.name(), source, entry, request, decoded.message()));
            if (tally) st.findings.addAndGet(result.size());
            found += result.size();
        }
        return new Counts(checked, found, failed, cut);
    }

    private void switchOff(String name, State st, String reason) {
        synchronized (st) {
            if (st.switchedOff) return;
            // Unticked first: a rebuild that sees it switched off must not also see it still ticked.
            enabled.disable(name);
            st.switchedOff = true;
            st.offReason = reason;
            st.offAt.set(System.currentTimeMillis());
        }
        changes.incrementAndGet();
        alert.accept("custom check \"" + name + "\" switched off: " + reason);
    }

    /** At most {@code MAX_ISSUES} findings of what a check returned, read off now: a list that misbehaves fails here. */
    private static List<osertsuite.script.api.Issue> copyOf(List<osertsuite.script.api.Issue> returned) {
        List<osertsuite.script.api.Issue> out = new ArrayList<>();
        if (returned == null) return out;
        int looked = 0;
        for (Object o : returned) {
            if (o instanceof osertsuite.script.api.Issue i) out.add(i);
            if (out.size() == MAX_ISSUES || ++looked >= MAX_ISSUES * 10) break;
        }
        return out;
    }

    private static osertsuite.core.Issue map(osertsuite.script.api.Issue f, String check, String source,
                                            LogEntry entry, HttpMessage request, HttpMessage response) {
        osertsuite.core.Issue i = osertsuite.core.Issue.builder(clamp(f.title(), MAX_TITLE))
                .severity(osertsuite.core.Issue.Severity.valueOf(f.severity().name()))
                .confidence(osertsuite.core.Issue.Confidence.valueOf(f.confidence().name()))
                .dedupe(osertsuite.core.Issue.Dedupe.valueOf(f.dedupe().name()))
                .service(entry.service()).path(request.path()).param(f.param())
                .detail(clamp(f.detail(), MAX_TEXT)).remediation(clamp(f.remediation(), MAX_TEXT))
                .evidence(clamp(f.evidence(), MAX_EVIDENCE)).check(check)
                .request(request.copy()).response(response.copy()).build();
        i.setSource(source);
        return i;
    }

    private static String clamp(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }
}
