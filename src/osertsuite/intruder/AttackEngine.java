package osertsuite.intruder;

import osertsuite.core.*;

import javax.swing.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs one Intruder attack on a bounded thread pool. It expands the payload
 * sets into request combinations according to the attack type, substitutes
 * them into the marked request, sends each, records the exchange into history
 * and feeds the result to the {@link ResultsWindow}.
 */
public class AttackEngine {

    /** Upper bound on the number of requests a single attack will issue. */
    static final int MAX_REQUESTS = 50_000;

    /** Most combinations of a cluster bomb looked at while making the list of requests, including those left out. */
    static final long MAX_COMBINATIONS_WALKED = 5_000_000L;

    private final SuiteContext ctx;
    private final HttpService svc;
    private final String markedText;
    private final AttackType type;
    private final int positions;
    private final List<List<String>> payloadsPerSet;
    private final ResponseGrep grep;
    private final int threads;
    private final boolean followRedirects;
    private final long throttleMs;
    private final HttpMode mode;
    private final ResultsWindow window;

    private final Options opts;

    private volatile ExecutorService pool;
    /** Set when a payload set takes each payload from the answer to the one before: one request at a time on one thread. */
    private volatile java.util.function.IntFunction<PayloadChain> chains;
    private volatile Thread chainThread;
    private volatile boolean stopped;
    private volatile boolean paused;
    /** The sends in flight right now, one cancel handle each, so stop() can close every socket they are reading from. */
    private final java.util.Set<HttpClient.Cancel> inFlight = ConcurrentHashMap.newKeySet();

    /** How much of a payload is kept in a result when full payloads are not stored. */
    static final int PAYLOAD_KEPT = 100;

    /** The payload as a result keeps it: whole, or its first {@value #PAYLOAD_KEPT} characters and a mark that more followed. */
    static String storedPayload(String payload, boolean full) {
        if (full || payload == null || payload.length() <= PAYLOAD_KEPT) return payload;
        return payload.substring(0, PAYLOAD_KEPT) + "\u2026";
    }

    /** The error-handling, header and result-capture options for an attack. */
    public static class Options {
        public boolean updateContentLength = true;
        public boolean setConnectionHeader = true;
        public int retries = 0;
        public int retryPauseMs = 2000;
        public boolean storeRequests = true;
        public boolean storeResponses = true;
        /** Keep each result's payload whole; otherwise a long payload is kept by its start only. */
        public boolean storeFullPayloads = false;
        /** Auto-pause looks for these, as plain text or as regular expressions. */
        public java.util.List<String> pauseExpressions = java.util.List.of();
        public boolean pauseRegex, pauseCaseSensitive;
        /** Which redirections are followed: {@code never}, {@code onsite}, {@code inscope} or {@code always}. */
        public String redirects = "always";
        public boolean cookiesInRedirects;
        /** Whether HTTP/1 connections are kept for the next request; null leaves it to the project's setting. */
        public Boolean keepAlive;
        /** Write the attack beside the project file when it finishes. */
        public boolean saveToProject = false;
        public boolean baselineRequest = false;
        public boolean dosMode = false;
        public boolean autoPause = false;
        public boolean pauseOnMissing = false;   // else pause when a flag expression appears
    }

    public AttackEngine(SuiteContext ctx, HttpService svc, String markedText, AttackType type,
                        int positions, List<List<String>> payloadsPerSet, ResponseGrep grep,
                        int threads, boolean followRedirects, long throttleMs, HttpMode mode,
                        ResultsWindow window) {
        this(ctx, svc, markedText, type, positions, payloadsPerSet, grep, threads,
                followRedirects, throttleMs, mode, window, new Options());
    }

    public AttackEngine(SuiteContext ctx, HttpService svc, String markedText, AttackType type,
                        int positions, List<List<String>> payloadsPerSet, ResponseGrep grep,
                        int threads, boolean followRedirects, long throttleMs, HttpMode mode,
                        ResultsWindow window, Options opts) {
        this.ctx = ctx;
        this.svc = svc;
        this.markedText = markedText;
        this.type = type;
        this.positions = positions;
        this.payloadsPerSet = payloadsPerSet;
        this.grep = grep == null ? ResponseGrep.none() : grep;
        this.threads = Math.max(1, threads);
        this.followRedirects = followRedirects;
        this.throttleMs = Math.max(0, throttleMs);
        this.mode = mode == null ? HttpMode.HTTP_1 : mode;
        this.window = window;
        this.opts = opts == null ? new Options() : opts;
    }

    /** Pause or resume the attack; running threads wait between requests while paused. */
    public void setPaused(boolean p) { this.paused = p; }
    public boolean isPaused() { return paused; }

    /** One request: the per-position payloads (null = keep base) and a label. */
    private record Combo(String[] values, String label) {}

    /** Run the attack as a chain: {@code chains} gives a new chain for a position (its index; -1 for all positions at once). */
    public void setChain(java.util.function.IntFunction<PayloadChain> chains) { this.chains = chains; }

    /**
     * For each position, the position whose payload it copies, or -1; null when none does. A position that copies is not
     * a dimension of a cluster bomb: it takes the payload its source has in each request, from a list of the same order.
     */
    public void setCopies(int[] copiesFrom) { this.copies = copiesFrom; }

    private int[] copies;

    private boolean copies(int p) { return copies != null && p < copies.length && copies[p] >= 0; }

    /** Whether a position that copies has nothing in this request, because a processing rule dropped the payload it was given. */
    private boolean dropped(String[] values) {
        for (int p = 0; p < values.length; p++) if (copies(p) && values[p] == null) return true;
        return false;
    }

    public void start() {
        if (chains != null) { startChain(); return; }
        List<Combo> combos = buildCombos();
        // An unmodified baseline request goes first, so results can be compared to it.
        if (opts.baselineRequest) combos.add(0, new Combo(new String[positions], ""));
        window.setTotal(combos.size());

        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "intruder-attack");
            t.setDaemon(true);
            return t;
        };
        pool = Executors.newFixedThreadPool(threads, tf);
        // The baseline is request 0; the payloads count from 1.
        AtomicInteger counter = new AtomicInteger(opts.baselineRequest ? -1 : 0);
        AtomicInteger done = new AtomicInteger(0);
        int total = combos.size();

        for (Combo combo : combos) {
            pool.submit(() -> {
                try {
                    if (stopped || Thread.currentThread().isInterrupted()) return;
                    int number = counter.incrementAndGet();
                    runOne(number, combo);
                } catch (Exception e) {
                    // The Future is discarded, so without this the failure is
                    // invisible and the done counter below never completes.
                    Debug.log("intruder request: " + e);
                } finally {
                    // Counted on every path: an exception or an early stop must
                    // not leave the window stuck short of "finished".
                    if (done.incrementAndGet() == total) finish();
                }
            });
        }
        if (total == 0) finish();
        pool.shutdown();
    }

    /**
     * Stop the attack and release the pool. Interrupting the workers cannot
     * unblock a socket read, so each in-flight send is cancelled as well:
     * closing its socket is what ends it now rather than at the read timeout.
     */
    public void stop() {
        stopped = true;
        for (HttpClient.Cancel cancel : inFlight) cancel.cancel();
        if (pool != null) pool.shutdownNow();
        Thread t = chainThread;
        if (t != null) t.interrupt();
    }

    /**
     * A chain attack, one request at a time: the baseline if asked for, then
     * Sniper: for each position in turn a chain run; Battering ram: one run for all positions;
     * Pitchfork: one run in which every position advances, a list by its next payload and a chain by the answer;
     * Cluster bomb: a chain run for each combination of the other positions' payloads.
     * The window is told how each run ended.
     */
    private void startChain() {
        // Built here, where the panels may be read, so that the chain thread never touches them.
        List<PayloadChain> own = new ArrayList<>();
        boolean sniper = type == AttackType.SNIPER, perPosition = type == AttackType.PITCHFORK || type == AttackType.CLUSTER_BOMB;
        int runs = sniper ? Math.max(1, positions) : 1;
        for (int k = 0; k < (perPosition ? positions : runs); k++) own.add(chains.apply(sniper || perPosition ? k : -1));
        int chainAt = -1;
        for (int k = 0; perPosition && k < own.size(); k++) if (own.get(k) != null) chainAt = k;
        final int clusterChain = type == AttackType.CLUSTER_BOMB ? chainAt : -1;
        List<Combo> outer = clusterChain < 0 ? List.of() : clusterCombos(clusterChain);
        int limit = Integer.MAX_VALUE;
        for (int k = 0; k < own.size(); k++) {
            if (own.get(k) != null) limit = Math.min(limit, own.get(k).limit());
            else if (type == AttackType.PITCHFORK) limit = Math.min(limit, set(k).size());
        }
        if (limit == Integer.MAX_VALUE) limit = 0;
        long total = (opts.baselineRequest ? 1 : 0) + Math.min(MAX_REQUESTS, (long) (clusterChain >= 0 ? outer.size() : runs) * limit);
        window.setTotal((int) total);
        Thread t = new Thread(() -> {
            StringBuilder ended = new StringBuilder();
            try {
                int[] number = {0};
                if (opts.baselineRequest) runOne(number[0], new Combo(new String[positions], ""));
                if (type == AttackType.PITCHFORK) {
                    List<PayloadChain> all = new ArrayList<>();
                    for (int k = 0; k < positions; k++) all.add(own.get(k) != null ? own.get(k) : ChainRun.over(set(k)));
                    ended.append(endText(ChainRun.run(all, values -> runOne(++number[0], new Combo(values, String.join(", ", values))), () -> stopped)));
                } else if (clusterChain >= 0) {
                    ended.append(runCluster(outer, own.get(clusterChain), clusterChain, number));
                } else {
                    for (int k = 0; k < runs && !stopped; k++) {
                        int target = sniper ? k : -1;
                        ChainRun.Ran ran = ChainRun.run(own.get(k), payload -> runOne(++number[0], chainCombo(target, payload)), () -> stopped);
                        if (ended.length() > 0) ended.append("; ");
                        if (sniper && positions > 1) ended.append("position ").append(k + 1).append(": ");
                        ended.append(endText(ran));
                    }
                }
            } catch (Exception e) {
                Debug.log("intruder chain: " + e);
            } finally {
                window.note("chain " + ended);
                finish();
            }
        }, "intruder-chain");
        t.setDaemon(true);
        chainThread = t;
        t.start();
    }

    /** The chain run to its end for each of the other positions' combinations, and what came of them. */
    private String runCluster(List<Combo> outer, PayloadChain first, int chainAt, int[] number) {
        int runs = 0, sent = 0, limited = 0, failed = 0;
        PayloadChain chain = first;
        for (Combo combo : outer) {
            if (stopped || number[0] >= MAX_REQUESTS) break;
            ChainRun.Ran ran = ChainRun.run(chain, payload -> {
                String[] values = combo.values().clone();
                values[chainAt] = payload;
                return runOne(++number[0], new Combo(values, String.join(", ", values)));
            }, () -> stopped || number[0] >= MAX_REQUESTS);
            chain = chain.again();
            runs++; sent += ran.sent();
            if (ran.end() == ChainRun.End.LIMIT) limited++;
            if (ran.end() == ChainRun.End.FAILED) failed++;
        }
        return "ran " + runs + (runs == 1 ? " chain" : " chains") + " of " + outer.size() + ", " + sent + (sent == 1 ? " request" : " requests")
                + (limited > 0 ? "; " + limited + " reached the maximum" : "") + (failed > 0 ? "; " + failed + " ended on a failed request" : "")
                + (stopped ? "; stopped" : runs < outer.size() ? "; stopped at the limit of " + MAX_REQUESTS + " requests" : "");
    }

    private Combo chainCombo(int target, String payload) {
        String[] values = new String[positions];
        if (target < 0) java.util.Arrays.fill(values, payload); else values[target] = payload;
        return new Combo(values, payload);
    }

    private static String endText(ChainRun.Ran ran) {
        String requests = ran.sent() + (ran.sent() == 1 ? " request" : " requests");
        return switch (ran.end()) {
            case NOTHING_FOUND -> "ended after " + requests + ": no next payload was found, it repeated, a rule dropped it, or a list ran out";
            case LIMIT -> "ended at the maximum of " + requests;
            case STOPPED -> "stopped after " + requests;
            case FAILED -> "ended after " + requests + ": a request failed";
        };
    }

    private void finish() { window.finished(); }

    /** Send one request and record it; the response, or null when none came (or the attack was stopped first). */
    private HttpMessage runOne(int number, Combo combo) {
        // Honour pause (and throttle) before issuing the request.
        while (paused && !stopped && !Thread.currentThread().isInterrupted()) {
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
        }
        if (stopped) return null;
        if (throttleMs > 0) { try { Thread.sleep(throttleMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; } }

        String substituted = substitute(markedText, combo.values());
        HttpMessage req = new HttpMessage(Bytes.bytes(substituted));
        boolean keep = opts.keepAlive != null ? opts.keepAlive : HttpClient.defaultKeepAlive;
        if (opts.setConnectionHeader) req.setHeader("Connection", keep ? "keep-alive" : "close");
        if (opts.updateContentLength) req.updateContentLength();

        HttpClient.Options opt = new HttpClient.Options();
        opt.updateContentLength = false;   // already applied above
        opt.unpackGzip = true;
        opt.followRedirects = followRedirects && !"never".equals(opts.redirects);
        if ("onsite".equals(opts.redirects)) {
            opt.redirectFilter = (from, to) -> from.host().equalsIgnoreCase(to.host()) && from.port() == to.port();
        } else if ("inscope".equals(opts.redirects)) {
            opt.redirectFilter = (from, to) -> ctx.scope().isInScope(to, "/");
        }
        opt.cookiesInRedirects = opts.cookiesInRedirects;
        opt.keepAlive = keep;
        opt.session = ctx.sessions();
        opt.sessionTool = "intruder";
        opt.mode = mode;
        HttpClient.Cancel cancel = new HttpClient.Cancel();
        opt.cancel = cancel;
        inFlight.add(cancel);

        // Retry a network failure the configured number of times, pausing between tries.
        long t0 = System.currentTimeMillis();
        HttpClient.Result r;
        try {
            r = new HttpClient().send(svc, req, opt);
            for (int attempt = 0; attempt < opts.retries && !r.ok() && !stopped; attempt++) {
                if (opts.retryPauseMs > 0) {
                    try { Thread.sleep(opts.retryPauseMs); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
                }
                r = new HttpClient().send(svc, req, opt);
            }
        } finally {
            inFlight.remove(cancel);
        }
        long ms = System.currentTimeMillis() - t0;
        // Stopped (or cancelled) while this send was in flight: it is not
        // recorded, neither as a result nor in the history.
        if (stopped || cancel.cancelled()) return null;

        HttpMessage resp = r.ok() ? r.response : null;
        int status = resp != null ? resp.statusCode() : 0;
        int length = resp != null ? resp.length() : 0;
        String error = r.ok() ? null : r.error;
        Object[] extra = grep.evaluate(resp, combo.values());

        // Denial-of-service mode sends the request but keeps no result.
        if (!opts.dosMode) {
            HttpMessage storedResp = opts.storeResponses ? resp : null;
            window.addResult(new ResultsWindow.Result(number, storedPayload(combo.label(), opts.storeFullPayloads), svc,
                    opts.storeRequests ? req : null, storedResp, status, length, ms, error, extra,
                    r.sentAt > 0 ? r.sentAt : t0, r.firstByteMillis));
        }
        if (opts.autoPause && !paused && grepFlagged(resp) == !opts.pauseOnMissing) {
            setPaused(true);
            window.autoPaused(number);
        }
        record(req, resp, r.remoteIp, ms, error);
        return resp;
    }

    /** Whether any of auto-pause's own expressions appears in the response. */
    private boolean grepFlagged(HttpMessage resp) {
        if (resp == null) return false;
        if (pauseGrep == null) {
            pauseGrep = new ResponseGrep(new ResponseGrep.Match(opts.pauseExpressions, opts.pauseRegex,
                    opts.pauseCaseSensitive, false), null, null);
        }
        Object[] cols = pauseGrep.evaluate(resp, null);
        for (Object c : cols) if (c instanceof Boolean b && b) return true;
        return false;
    }

    private volatile ResponseGrep pauseGrep;

    private void record(HttpMessage req, HttpMessage resp, String remoteIp, long ms, String error) {
        SwingUtilities.invokeLater(() -> {
            LogEntry entry = new LogEntry("intruder", svc, req);
            if (resp != null) entry.setResponse(resp);
            if (error != null) entry.setError(error);
            if (remoteIp != null) entry.setRemoteIp(remoteIp);
            entry.setDurationMillis(ms);
            ctx.store().add(entry);
            ctx.siteMapChanged(entry);
        });
    }

    // ---------------- combination expansion ----------------

    private List<Combo> buildCombos() {
        List<Combo> out = new ArrayList<>();
        if (positions <= 0 || payloadsPerSet.isEmpty()) return out;

        switch (type) {
            case SNIPER -> {
                // One list for every position, or a list for each where the payloads depend on the position.
                for (int p = 0; p < positions && out.size() < MAX_REQUESTS; p++) {
                    List<String> set = payloadsPerSet.get(payloadsPerSet.size() == positions ? p : 0);
                    for (String payload : set) {
                        if (out.size() >= MAX_REQUESTS) break;
                        String[] values = new String[positions];
                        values[p] = payload;
                        out.add(new Combo(values, payload));
                    }
                }
            }
            case BATTERING_RAM -> {
                for (String payload : payloadsPerSet.get(0)) {
                    if (out.size() >= MAX_REQUESTS) break;
                    String[] values = new String[positions];
                    for (int p = 0; p < positions; p++) values[p] = payload;
                    out.add(new Combo(values, payload));
                }
            }
            case PITCHFORK -> {
                int n = Integer.MAX_VALUE;
                for (int p = 0; p < positions; p++) n = Math.min(n, set(p).size());
                if (n == Integer.MAX_VALUE) n = 0;
                for (int i = 0; i < n && out.size() < MAX_REQUESTS; i++) {
                    String[] values = new String[positions];
                    for (int p = 0; p < positions; p++) values[p] = set(p).get(i);
                    if (!dropped(values)) out.add(new Combo(values, String.join(", ", values)));
                }
            }
            case CLUSTER_BOMB -> cluster(out, payloadsPerSet);
        }
        return out;
    }

    /** The combinations of the other positions' payloads, the chain's own position left unset. */
    private List<Combo> clusterCombos(int chainAt) {
        List<List<String>> sets = new ArrayList<>(payloadsPerSet);
        while (sets.size() < positions) sets.add(List.of());
        sets.set(chainAt, java.util.Collections.singletonList(null));
        List<Combo> out = new ArrayList<>();
        cluster(out, sets);
        return out;
    }

    private void cluster(List<Combo> out, List<List<String>> sets) {
        int[] idx = new int[positions];
        for (int p = 0; p < positions; p++) if (p >= sets.size() || sets.get(p).isEmpty()) return;
        // Combinations left out because a rule dropped a copy do not count towards the limit, so the walk has its own.
        for (long step = 0; out.size() < MAX_REQUESTS && step < MAX_COMBINATIONS_WALKED; step++) {
            String[] values = new String[positions];
            for (int p = 0; p < positions; p++) values[p] = sets.get(p).get(copies(p) ? idx[copies[p]] : idx[p]);
            if (!dropped(values)) out.add(new Combo(values, String.join(", ", values)));
            // increment the odometer, over the positions that have payloads of their own
            int p = positions - 1;
            while (p >= 0) {
                if (copies(p)) { p--; continue; }
                if (++idx[p] < sets.get(p).size()) break;
                idx[p] = 0;
                p--;
            }
            if (p < 0) break;
        }
    }

    private List<String> set(int p) {
        return p < payloadsPerSet.size() ? payloadsPerSet.get(p) : List.of();
    }

    /** Replace each {@code §…§} region with its payload, dropping all markers. */
    static String substitute(String marked, String[] values) {
        StringBuilder out = new StringBuilder(marked.length());
        int pos = 0, i = 0;
        while (i < marked.length()) {
            char c = marked.charAt(i);
            if (c == PositionsPanel.MARK) {
                int end = marked.indexOf(PositionsPanel.MARK, i + 1);
                if (end < 0) { out.append(marked, i + 1, marked.length()); break; }
                String base = marked.substring(i + 1, end);
                String v = (pos < values.length && values[pos] != null) ? values[pos] : base;
                out.append(v);
                pos++;
                i = end + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
