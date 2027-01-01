package osertsuite.discovery;

import osertsuite.core.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Forced browse: request each candidate path and report the ones that exist,
 * and optionally follow the links in what comes back, as a crawler does. Hits
 * flow into the shared store and site map like any other traffic, and the
 * session hook applies so discovery works against an authenticated target.
 */
public final class ContentDiscovery {

    public interface Listener {
        void hit(String path, int status, int length);
        void progress(int done, int total);
        void finished();
    }

    /** The most threads a discovery run will use, however many were asked for. */
    public static final int MAX_THREADS = 256;

    /** The thread count a run may use: at least one, at most {@link #MAX_THREADS}. */
    public static int boundedThreads(int threads) {
        return Math.max(1, Math.min(threads, MAX_THREADS));
    }

    private final SuiteContext ctx;
    private volatile Run current;

    public ContentDiscovery(SuiteContext ctx) { this.ctx = ctx; }

    public void stop() {
        Run r = current;
        if (r != null) r.stop();
    }

    /** A response exists for discovery purposes when it is not a 404 or an error. */
    public static boolean isHit(int status) { return status > 0 && status != 404; }

    /** The most addresses a run adds from links, on top of the wordlist. */
    public static final int MAX_LINKED = 2000;
    /** The most links deep a run follows from the page it began at. */
    public static final int MAX_DEPTH = 10;

    /** Addresses that end a signed-in session; they are never followed from a link. */
    private static final Pattern ENDS_SESSION = Pattern.compile("(?i)log-?out|sign-?out|log-?off|sign-?off");

    /** Try each path of the wordlist. */
    public void start(HttpService base, List<String> paths, int threads, long throttleMs, Listener l) {
        start(base, "/", paths, threads, throttleMs, false, l);
    }

    /**
     * Try each path of the wordlist and, when {@code follow} is set, also the
     * start page, the robots file, the sitemap and every same-site address those
     * and any later page link to. A path is requested once however many ways it
     * is found, so the total the listener is told of grows as links turn up.
     */
    public void start(HttpService base, String startPath, List<String> paths, int threads, long throttleMs,
                      boolean follow, Listener l) {
        stop();
        Run run = new Run(base, throttleMs, follow, boundedThreads(threads), l);
        current = run;
        List<String> first = new ArrayList<>();
        if (follow) for (String s : List.of(startPath, "/robots.txt", "/sitemap.xml")) if (run.seen.add(s)) first.add(s);
        for (String p : paths) if (run.seen.add(p)) first.add(p);
        // Counted before any is submitted, so a quick first answer cannot end the run early.
        run.queued.set(first.size());
        l.progress(0, first.size());
        if (first.isEmpty()) { run.pool.shutdown(); l.finished(); }
        for (String p : first) run.submit(p, 0);
    }

    /** One run: the paths already asked for, and how many are queued and done. */
    private final class Run {
        final HttpService base;
        final long throttleMs;
        final boolean follow;
        final Listener l;
        /** This run's own, so a stopped run's late answers cannot reach the next one. */
        final ExecutorService pool;
        volatile boolean stopped;
        final Set<String> seen = ConcurrentHashMap.newKeySet();
        final AtomicInteger queued = new AtomicInteger(), done = new AtomicInteger(), linked = new AtomicInteger();

        Run(HttpService base, long throttleMs, boolean follow, int threads, Listener l) {
            this.base = base; this.throttleMs = throttleMs; this.follow = follow; this.l = l;
            ThreadFactory tf = r -> { Thread t = new Thread(r, "discovery"); t.setDaemon(true); return t; };
            this.pool = Executors.newFixedThreadPool(threads, tf);
        }

        void stop() {
            stopped = true;
            pool.shutdownNow();
        }

        void submit(String path, int depth) {
            pool.submit(() -> {
                try {
                    if (stopped || Thread.currentThread().isInterrupted()) return;
                    if (throttleMs > 0) { try { Thread.sleep(throttleMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; } }
                    probe(this, path, depth);
                } catch (Exception e) {
                    // The Future is discarded, so without this the failure is
                    // invisible and the run never reports itself finished.
                    Debug.log("discovery probe " + path + ": " + e);
                } finally {
                    // Counted on every path, including the stopped one, so the
                    // window's progress and finished state always resolve. Links
                    // were queued before this ran, so done cannot catch up early.
                    // One at a time, so that no thread's count is told after the last one's.
                    synchronized (Run.this) {
                        int d = done.incrementAndGet();
                        int total = queued.get();
                        if (!stopped) l.progress(d, total);
                        if (d == total && !stopped) { pool.shutdown(); l.finished(); }
                    }
                }
            });
        }

        /** Queue the same-site addresses {@code response} links to, each the first time it is seen. */
        void followLinks(String path, int depth, HttpMessage response) {
            if (!follow || depth >= MAX_DEPTH) return;
            for (String p : LinkExtractor.links(response, path, base)) {
                if (stopped || ENDS_SESSION.matcher(p).find() || linked.get() >= MAX_LINKED) continue;
                if (!seen.add(p)) continue;
                linked.incrementAndGet();
                queued.incrementAndGet();
                submit(p, depth + 1);
            }
        }
    }

    private void probe(Run run, String path, int depth) {
        HttpService base = run.base;
        if (run.stopped) return;
        HttpMessage req = new HttpMessage(Bytes.bytes(
                "GET " + path + " HTTP/1.1\r\nHost: " + hostHeader(base)
                        + "\r\nUser-Agent: OSERTSuite-discovery\r\nAccept: */*\r\nConnection: close\r\n\r\n"));
        HttpClient.Options opt = new HttpClient.Options();
        opt.followRedirects = false;
        opt.unpackGzip = true;
        if (ctx != null) { opt.session = ctx.sessions(); opt.sessionTool = "discovery"; }
        HttpClient.Result r = new HttpClient().send(base, req, opt);
        if (!r.ok()) return;
        int status = r.response.statusCode();
        if (!isHit(status)) return;

        if (ctx != null) {
            LogEntry e = new LogEntry("discovery", base, req);
            e.setResponse(r.response);
            e.setRemoteIp(r.remoteIp);
            ctx.store().add(e);
            ctx.siteMapChanged(e);
        }
        if (run.stopped) return;
        run.l.hit(path, status, r.response.length());
        run.followLinks(path, depth, r.response);
    }

    private static String hostHeader(HttpService svc) {
        return svc.defaultPort() ? svc.host() : svc.host() + ":" + svc.port();
    }
}
