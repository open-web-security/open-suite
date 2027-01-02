package osertsuite.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import osertsuite.core.Bytes;
import osertsuite.core.Debug;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.core.LogEntry;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.core.JsonValue;

/**
 * Drives a crawl-then-audit against the ZAP engine and maps everything it finds
 * into OSERT Suite's own model: crawled traffic into the site map and live passive
 * audit, and every ZAP alert into an OSERT Suite {@link Issue} in the issue tree.
 *
 * <p>The ZAP engine does the detecting; this class is only the bridge, nothing of
 * ZAP's data model leaks into OSERT Suite beyond what is translated here.
 */
public final class ZapScanner {

    /** The engine context that mirrors the suite's target scope. */
    public static final String SCOPE_CONTEXT = "OSERT Suite scope";
    /**
     * The engine context that holds this scan's scope. Every scan has its own,
     * so scans running side by side never draw each other's boundaries.
     */
    private final String scopeContext = SCOPE_CONTEXT + " " + Long.toHexString(System.nanoTime());

    private final SuiteContext ctx;
    private final ZapApi api;
    /** The time the crawl's clocks are read from: the system's, except in tests that must move time without waiting for it. */
    private java.util.function.LongSupplier clock = System::currentTimeMillis;
    private final EngineHistory history;

    /** Drive the shared engine; the reading of its message history is the engine's. */
    public ZapScanner(SuiteContext ctx, ZapEngine engine) {
        this(ctx, engine.api(), engine.history());
    }

    public ZapScanner(SuiteContext ctx, ZapApi api) {
        this(ctx, api, new EngineHistory());
    }

    /** For tests: read the crawl's time limit from this clock. */
    void useClock(java.util.function.LongSupplier clock) { this.clock = clock; }

    ZapScanner(SuiteContext ctx, ZapApi api, EngineHistory history) {
        this.ctx = ctx;
        this.api = api;
        this.history = history;
    }

    private java.util.List<String> avoid = java.util.List.of();

    /** Patterns of addresses this scan must not request, on top of the scope's own excludes. */
    public void setAvoid(java.util.List<String> patterns) {
        this.avoid = patterns == null ? java.util.List.of() : java.util.List.copyOf(patterns);
    }

    private java.util.Map<String, java.util.regex.Pattern> skipWhy = java.util.Map.of();
    private LoopCheck loops;
    /** What the scan left out under its own rules, by reason. Kept in the order found. */
    private final java.util.Map<String, java.util.Set<String>> skipped = new java.util.LinkedHashMap<>();

    /**
     * The same patterns with the reason each is there, so the scan can say
     * what it left out and why. Each reason takes the patterns that carry it.
     */
    public void setSkipRules(java.util.Map<String, String> patternToReason) {
        java.util.Map<String, java.util.regex.Pattern> why = new java.util.LinkedHashMap<>();
        if (patternToReason != null) for (java.util.Map.Entry<String, String> e : patternToReason.entrySet()) {
            try { why.put(e.getKey(), java.util.regex.Pattern.compile(e.getKey())); } catch (RuntimeException ignore) { }
            reasons.put(e.getKey(), e.getValue());
        }
        skipWhy = why;
        setAvoid(patternToReason == null ? null : new java.util.ArrayList<>(patternToReason.keySet()));
    }
    private final java.util.Map<String, String> reasons = new java.util.HashMap<>();

    /** The check that confirms a crawl loop before anything is skipped for one. Null for none. */
    public void setLoopCheck(LoopCheck check) { this.loops = check; }

    /** The reason a URL is one this scan leaves out under its own rules, or null when it is not. */
    String whySkipped(String url) {
        if (url == null) return null;
        if (loops != null && loops.isLoop(url)) return SessionGuard.WHY_LOOP;
        for (java.util.Map.Entry<String, java.util.regex.Pattern> e : skipWhy.entrySet())
            if (e.getValue().matcher(url).matches()) return reasons.get(e.getKey());
        return null;
    }

    private void noteSkipped(String url) {
        String why = whySkipped(url);
        if (why != null) skipped.computeIfAbsent(why, k -> new java.util.LinkedHashSet<>()).add(url);
    }

    /**
     * Settle any crawl loop among the URLs found so far. A confirmed loop is
     * excluded from then on, and the few of its URLs already found are taken
     * out of the engine's site tree, so they are neither counted nor audited.
     */
    private void checkLoops(String site, ScanTask task) {
        if (loops == null) return;
        try {
            java.util.List<String> urls = api.urls(site);
            for (LoopCheck.Finding f : loops.examine(site, urls)) {
                if (f.loop()) {
                    api.excludeFromContext(scopeContext, f.pattern());
                    task.bar(f.pattern());
                    task.log("Crawl loop confirmed: " + f.sample() + " returns the same response as " + f.shorter()
                            + ". URLs on " + f.site() + " that repeat /" + f.name() + "/ three or more times are skipped from now on.");
                } else {
                    task.log("Not a crawl loop: " + f.sample() + " returns a different response from " + f.shorter()
                            + ". URLs that repeat /" + f.name() + "/ are kept.");
                }
                ctx.taskChanged(task);
            }
            for (String u : urls) {
                if (!loops.isLoop(u) || !dropped.add(u)) continue;
                noteSkipped(u);
                try { api.deleteSiteNode(u); } catch (Exception ignore) { /* it stays in the tree, out of scope */ }
            }
        } catch (Exception e) {
            Debug.log("crawl loop check failed: " + e);
        }
    }
    private final java.util.Set<String> dropped = new java.util.HashSet<>();

    /** How many URLs of one reason the log lists before it gives the count of the rest. */
    private static final int LISTED = 100;

    /** Say in the task's log what the crawl left out under the scan's own rules, URL by URL. */
    private void reportSkipped(ScanTask task) {
        int total = 0;
        java.util.List<String> counts = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, java.util.Set<String>> e : skipped.entrySet()) {
            total += e.getValue().size();
            counts.add(e.getValue().size() + " " + e.getKey());
        }
        if (total == 0) {
            if (!skipWhy.isEmpty() || loops != null) task.log("No URL was skipped under this scan's rules.");
            return;
        }
        task.log("Skipped " + total + " URL(s) under this scan's rules: " + String.join(", ", counts) + ". They are listed below.");
        for (java.util.Map.Entry<String, java.util.Set<String>> e : skipped.entrySet()) {
            int n = 0;
            for (String url : e.getValue()) {
                if (++n > LISTED) { task.log("Skipped (" + e.getKey() + "): " + (e.getValue().size() - LISTED) + " more"); break; }
                task.log("Skipped (" + e.getKey() + "): " + url);
            }
        }
    }

    /**
     * Say when a crawl was ended by its time limit and not by running out of
     * pages, and whether it was still finding new ones: that is a crawl cut
     * short, and what it did not reach is not audited.
     *
     * <p>OSERT Suite ends the crawl at the limit itself, so that this is known
     * and not guessed from how long the crawl ran. The engine cannot say: its
     * crawler is ended by a limit of N minutes only once N + 1 whole minutes
     * have gone, and one that ran out of pages in that last minute looks the
     * same afterwards as one that was stopped.
     *
     * @param stoppedAtLimit the crawl was still running at its limit and was stopped there
     */
    static String timeLimitNote(String what, int limitMin, boolean stoppedAtLimit, long sinceNewMs) {
        if (limitMin <= 0 || !stoppedAtLimit) return null;
        String limit = limitMin + (limitMin == 1 ? " minute" : " minutes");
        return sinceNewMs < 60_000
                ? what + " stopped at its time limit (" + limit + ") while still discovering new locations. Coverage is incomplete: "
                        + "use a deeper scan configuration to continue."
                : what + " stopped at its time limit (" + limit + "). No new location was discovered in its final minute.";
    }

    /** One request to audit on its own. */
    public record Item(HttpService service, HttpMessage request) {}

    /**
     * Audit the given requests and nothing else: each is sent through the
     * engine so that it knows the request, then attacked on its own without
     * following anything under it. With {@code active} false the requests are
     * only sent, and the engine's passive rules read the answers.
     */
    public void auditRequests(java.util.List<Item> items, boolean active, ScanConfig cfg, ScanTask task) throws Exception {
        java.util.List<String> held = new java.util.ArrayList<>();
        for (Item i : items) held.add(i.service().url());
        gateSites = held;
        chosenSites(items);
        reading("audit", task);
        try { auditChosen(items, active, cfg, task); } finally { history.readers.remove(this); }
    }

    private void auditChosen(java.util.List<Item> items, boolean active, ScanConfig cfg, ScanTask task) throws Exception {
        consolidatePassive = cfg.more().consolidatePassive();
        ScanPolicy.Made policy = null;
        try {
            // A scan made paused sends nothing until it is resumed.
            if (!task.awaitRunning()) return;
            if (active) {
                try {
                    api.setAllAttackStrength(cfg.attackStrength());
                    api.setAllAlertThreshold(cfg.alertThreshold());
                    api.setInjectableParams(cfg.injectableMask());
                    api.setInjectableRpc(cfg.rpcMask());
                    api.setActiveDelayMs(cfg.delayMs());
                    api.setActiveMaxScanDuration(cfg.scanDurationMin());
                    applyAuditOptions(cfg);
                } catch (Exception ignore) { /* use the engine defaults */ }
                try {
                    policy = ScanPolicy.create(api, task.number, cfg);
                } catch (Exception e) {
                    // A scan told to leave a check out does not run it: without the policy that says so, it does not run.
                    String what = "The audit was not started: the checks chosen for it could not be applied: " + e.getMessage();
                    task.log(what);
                    task.setFailure(what);
                    ctx.alert("scanner", "Scan " + task.number + ": " + what);
                    return;
                }
                if (policy != null) task.log("Auditing with the checks chosen for this scan: " + policy.rules() + " checks, " + cfg.more().checks().enable().size()
                        + " turned on and " + cfg.more().checks().disable().size() + " turned off from the engine's own choice, which is not changed.");
                try {
                    int rules = policy != null ? policy.rules() : 0;
                    if (policy == null) for (JsonValue s : api.activeScanners()) if ("true".equals(ZapApi.str(s, "enabled"))) rules++;
                    task.setAuditItemsTotal(rules);
                } catch (Exception ignore) { /* leave at 0 if ZAP cannot report it */ }
                applyPointLimits(cfg, task);
                applyNameInsertionPoints(cfg, task);
                applyNestedInsertionPoints(cfg, task);
                applyRelocations(cfg, task);
                applyOutOfBand(task);
            }
            Map<String, Issue.Severity> seen = new HashMap<>();
            int done = 0;
            task.setItemsTotal(100);
            for (Item item : items) {
                if (task.cancelled()) break;
                HttpMessage req = item.request().copy();
                String url = item.service().url() + req.requestTarget();
                // Findings are taken for this address only, not the whole host.
                String at = url.contains("?") ? url.substring(0, url.indexOf('?')) : url;
                // The engine wants the whole address on the request line.
                req.setRequestTarget(url);
                req.removeHeader("Accept-Encoding");
                req.updateContentLength();
                task.log((active ? "Auditing " : "Passively scanning ") + req.method() + " " + url);
                ctx.taskChanged(task);
                try {
                    api.sendRequest(Bytes.str(req.raw()));
                } catch (Exception e) {
                    task.log("The engine could not send the request: " + e.getMessage());
                    done++;
                    continue;
                }
                drain("audit", false, task);
                if (active) {
                    final String aid;
                    try {
                        // By the request itself where the add-on can: the engine's own action looks a request up by its
                        // address, method and body, and misses one whose content type and body disagree.
                        aid = api.gateVersion() >= ZapApi.AUDIT_REQUEST_NEEDS_GATE
                                ? api.auditRequest(Bytes.str(req.raw()), policy == null ? null : policy.name())
                                : api.ascanScanOne(url, req.method(), req.bodyText(), policy == null ? null : policy.name());
                    } catch (Exception e) {
                        task.log("The engine did not audit the request: " + e.getMessage());
                        done++;
                        continue;
                    }
                    boolean paused = false;
                    int lost = 0;
                    RuleFeed rules = new RuleFeed(api, aid, task.rules());
                    rules.pull();   // at once: the add-on listens to the scan from its first request or from this
                    ScanGate.running(task.number, aid == null || aid.isBlank() ? null : "A" + aid);
                    while (aid != null && !aid.isBlank()) {
                        if (task.cancelled()) { stopQuietly(() -> api.ascanStop(aid)); break; }
                        if (task.state() == ScanTask.State.PAUSED) {
                            if (!paused) {
                                ScanGate.hold(api, task.number, List.of(item.service().url()));   // a pause sends nothing more
                                stopQuietly(() -> api.ascanPause(aid));
                                paused = true;
                            }
                            Thread.sleep(500);
                            continue;
                        }
                        if (paused) { stopQuietly(() -> api.ascanResume(aid)); ScanGate.release(api, task.number); paused = false; }
                        int st = api.ascanStatus(aid);
                        lost = st < 0 ? lost + 1 : 0;
                        if (lost >= LOST_AFTER) {
                            task.log("The engine no longer knows the audit of " + item.service().url() + ": it is left as it was");
                            break;
                        }
                        task.setItemsDone(Math.min(100, (done * 100 + Math.max(0, st)) / items.size()));
                        rules.pull();
                        pullAlerts(at, task, seen);
                        drain("audit", false, task, POLL_DRAIN_MS);
                        ctx.taskChanged(task);
                        if (st >= 100) break;
                        Thread.sleep(1000);
                    }
                    rules.pull();
                } else {
                    // Give the passive rules a moment to read the answer.
                    for (int i = 0; i < 6 && !task.cancelled(); i++) {
                        Thread.sleep(500);
                        pullAlerts(at, task, seen);
                    }
                }
                pullAlerts(at, task, seen, true);
                drain("audit", false, task);
                done++;
                task.setItemsDone(Math.min(100, done * 100 / items.size()));
                ctx.taskChanged(task);
            }
            if (active) settleOutOfBand(task, seen);
            task.log(task.cancelled() ? "Audit stopped"
                    : (active ? "Audit" : "Passive scan") + " finished: " + seen.size() + " finding(s)");
        } finally {
            // A scan stopped or interrupted while paused leaves its hold behind, and the renewer would keep it for ever.
            ScanGate.release(api, task.number);
            ScanGate.running(task.number, null);
            ScanPolicy.end(api, policy);
            task.setState(ScanTask.State.FINISHED);
            ctx.taskChanged(task);
        }
    }

    /**
     * Hand the scan's own scope to the engine as a context, so the crawl and
     * the audit are bound to the scan's sites whatever the project's scope
     * is. Returns the context id.
     * Fails rather than falling back: a scan that cannot be bound to the
     * scope must not run unbounded.
     */
    private String applyScope(java.util.List<Seed> seeds, ScanTask task) throws Exception {
        // One scan at a time: the engine loses a context when two are drawn up at the same moment.
        synchronized (SCOPE_LOCK) { return applyScopeNow(seeds, task); }
    }

    private static final Object SCOPE_LOCK = new Object();

    private String applyScopeNow(java.util.List<Seed> seeds, ScanTask task) throws Exception {
        try { api.removeContext(scopeContext); } catch (Exception ignore) { /* none yet */ }
        String id = api.newContext(scopeContext);
        if (id == null || id.isBlank()) throw new Exception("the engine did not create the scope context");
        int inc = 0, exc = 0;
        java.util.List<String> included = new ArrayList<>(), excluded = new ArrayList<>();
        osertsuite.core.Scope scope = scopeOf(seeds);
        for (osertsuite.core.Scope.Rule r : scope.include()) {
            if (!r.enabled) continue;
            String re = r.urlRegex();
            if (re != null) { api.includeInContext(scopeContext, re); included.add(re); inc++; }
        }
        if (inc == 0) {
            // No usable include rule: bind the scan to the targets themselves.
            for (Seed seed : seeds) {
                for (String p : osertsuite.core.Scope.sitePrefixes(seed.service())) {
                    String re = osertsuite.core.Scope.Rule.prefix(p, false).urlRegex();
                    if (re != null) { api.includeInContext(scopeContext, re); included.add(re); inc++; }
                }
            }
        }
        for (osertsuite.core.Scope.Rule r : scope.exclude()) {
            if (!r.enabled) continue;
            String re = r.urlRegex();
            if (re != null) { api.excludeFromContext(scopeContext, re); excluded.add(re); exc++; }
        }
        // Links that would end the scan's own session are left alone.
        for (String re : avoid) { api.excludeFromContext(scopeContext, re); excluded.add(re); exc++; }
        api.setContextInScope(scopeContext, true);
        // The task knows its own limits, so what is shown of the scan can leave out what the scan refused.
        task.setReach(included, excluded);
        task.log("Scope applied to the engine: " + inc + " include rule(s), " + exc + " exclude rule(s)"
                + (avoid.isEmpty() ? "" : ", including the pages excluded from this scan"));
        return id;
    }

    /** One seed to crawl: the target service and the full seed URL. */
    public record Seed(HttpService service, String url) {}

    /** Single-seed convenience (the Spider button), delegating to the list form. */
    public void crawlAndAudit(HttpService seed, String seedUrl, boolean thenAudit,
                              ScanConfig cfg, ScanTask crawlTask) throws Exception {
        crawlAndAudit(java.util.List.of(new Seed(seed, seedUrl)), thenAudit, cfg, crawlTask);
    }

    /**
     * Crawl every seed, then (when {@code thenAudit}) audit what was found, all
     * as one job: one crawl task and one audit task. The seeds are processed one
     * at a time on this single thread, so the configured thread count applies
     * once to the engine rather than being multiplied across targets.
     *
     * @param crawlTask a LIVE_ACTIVE task to report crawl progress on
     */
    public void crawlAndAudit(java.util.List<Seed> seeds, boolean thenAudit,
                              ScanConfig cfg, ScanTask crawlTask) throws Exception {
        scopeOf(seeds);   // which records are the scan's is known before any is read
        reading("crawl", crawlTask);
        try { crawlThenAudit(seeds, thenAudit, cfg, crawlTask); } finally { history.readers.remove(this); }
    }

    private void crawlThenAudit(java.util.List<Seed> seeds, boolean thenAudit,
                                ScanConfig cfg, ScanTask crawlTask) throws Exception {
        // The checks chosen for the scan are made into a policy before anything is sent: a scan told to leave a check out that cannot be
        // made to does not crawl for hours to say so.
        ScanPolicy.Made policy = null;
        if (thenAudit) {
            try {
                policy = ScanPolicy.create(api, crawlTask.number, cfg);
            } catch (Exception e) {
                String what = "The scan was not started: the checks chosen for it could not be applied: " + e.getMessage();
                crawlTask.log(what);
                crawlTask.setFailure(what);
                ctx.alert("scanner", "Scan " + crawlTask.number + ": " + what);
                crawlTask.setState(ScanTask.State.FINISHED);
                ctx.taskChanged(crawlTask);
                return;
            }
        }
        try {
            crawlAndAudit(seeds, thenAudit, cfg, crawlTask, policy);
        } finally {
            ScanPolicy.end(api, policy);
        }
    }

    private void crawlAndAudit(java.util.List<Seed> seeds, boolean thenAudit,
                               ScanConfig cfg, ScanTask crawlTask, ScanPolicy.Made policy) throws Exception {
        java.util.List<String> at = new java.util.ArrayList<>();
        for (Seed s : seeds) at.add(s.service().url());
        gateSites = at;
        consolidatePassive = cfg.more().consolidatePassive();
        // ---- crawl each seed into the one task ---------------------------
        // A scan made paused sends nothing until it is resumed.
        if (!crawlTask.awaitRunning()) { crawlTask.setState(ScanTask.State.FINISHED); ctx.taskChanged(crawlTask); return; }
        try {
            api.setSpiderMaxDepth(cfg.crawlDepth());
            api.setSpiderMaxDuration(cfg.crawlDurationMin());
            api.setSpiderProcessForms(cfg.submitForms());
            ScanConfig.Options o = cfg.more();
            // A site map with a limit is read here, not by the engine, which takes all of one.
            api.setSpiderSources(o.robots(), o.sitemap() && o.sitemapMax() <= 0, o.hiddenLinks());
            api.setUserAgent(o.userAgent());
            api.setTimeoutSecs(timeoutFor(o.crawlTimeoutSecs()));
        } catch (Exception ignore) { /* use the engine defaults */ }

        // Everything the engine does in this job stays inside the suite scope.
        final String contextId = applyScope(seeds, crawlTask);
        ctx.taskChanged(crawlTask);

        // Every site is in the task from the start, each with its own progress.
        final osertsuite.core.SiteProgress sites = crawlTask.sites();
        for (Seed seed : seeds) sites.add(seed.service().url(), seed.url());
        final boolean several = seeds.size() > 1;
        // The thread setting is the scan's, not each site's: sites crawled together share it.
        if (several && crawlThreads > 0) {
            try { api.setSpiderThreads(spiderThreadsPerSite(cfg, crawlThreads, seeds.size())); } catch (Exception ignore) { /* the setting as it was */ }
        }

        // ---- crawl every site together ------------------------------------
        // The engine's crawler takes several sites at once, so each is found in the
        // first moments of the scan. What it finds is audited one site at a time.
        forgetEarlierFailures(seeds, cfg);
        java.util.List<Crawl> crawls = new ArrayList<>();
        java.util.List<Seed> ready = new ArrayList<>();   // seeds whose crawl is over, in the order they got there
        for (Seed seed : seeds) {
            if (crawlTask.cancelled()) break;
            String site = seed.service().url();
            Crawl c = new Crawl(seed);
            c.watch = watchFor(site, cfg.more().crawlPause(), cfg.more().crawlTimeoutSecs(), false, crawlTask);
            crawls.add(c);
            sites.set(site, osertsuite.core.SiteProgress.Status.CRAWLING, "");
            if (!several) {
                // A scan of one site that cannot start has nothing else to do: the failure is the scan's.
                api.accessUrl(seed.url());
                readSitemap(site, cfg.more(), crawlTask);
                // 0 = no per-node child limit: crawl every in-scope link within the
                // depth budget, instead of stopping after 20 links per page.
                c.sid = api.spiderScan(seed.url(), 0, scopeContext);
                c.began = c.lastNew = clock.getAsLong();
                if (c.sid == null || c.sid.isBlank()) { c.sid = null; c.error = "The engine did not start the crawl"; }
                continue;
            }
            crawlTask.log("Crawling " + seed.url());
            // Each site is started on a thread of its own: the first fetch of one that is slow
            // or does not answer takes its time, and the others are not kept waiting for it.
            Thread starter = new Thread(() -> {
                try {
                    api.accessUrl(seed.url());
                    if (crawlTask.cancelled()) { c.error = "Stopped"; return; }
                    readSitemap(site, cfg.more(), crawlTask);
                    String sid = api.spiderScan(seed.url(), 0, scopeContext);
                    if (sid == null || sid.isBlank()) { c.error = "The engine did not start the crawl"; return; }
                    c.began = c.lastNew = clock.getAsLong();
                    c.sid = sid;
                } catch (Exception e) {
                    c.error = String.valueOf(e.getMessage());
                }
            }, "crawl-start");
            starter.setDaemon(true);
            starter.start();
        }
        ctx.taskChanged(crawlTask);
        // One crawl can be held by itself. Several are held by their sites.
        ScanGate.running(crawlTask.number, crawls.size() == 1 && crawls.get(0).sid != null ? "S" + crawls.get(0).sid : null);
        long crawlLimit = cfg.crawlDurationMin() > 0 ? cfg.crawlDurationMin() * 60_000L : Long.MAX_VALUE;
        final FollowUps followUps = new FollowUps();
        boolean zapPaused = false;
        boolean notAnswering = false;   // paused here because a site stopped answering
        long pausedAt = 0;
        int lastLoc = -1;
        while (true) {
            final boolean paused = crawlTask.state() == ScanTask.State.PAUSED;
            if (!paused && !crawlTask.cancelled()) startFollowUps(followUps, crawls, scopeContext, crawlTask);
            // A crawl still being started is neither running nor over. One that could not be started has failed.
            java.util.List<Crawl> active = new ArrayList<>();
            boolean starting = false;
            for (Crawl c : crawls) {
                if (c.over) continue;
                if (c.sid != null) { active.add(c); continue; }
                if (c.error == null) { starting = true; continue; }
                c.over = true;
                String site = c.seed.service().url();
                if (!crawlTask.cancelled()) {
                    crawlTask.log("The engine did not crawl " + c.seed.url() + ": " + c.error);
                    sites.set(site, osertsuite.core.SiteProgress.Status.FAILED, c.error);
                }
            }
            if (active.isEmpty() && !starting && followUps.pending.isEmpty()) {
                if (crawlTask.cancelled()) break;
                // A pass is not made while the scan is paused: nothing more is sent until it is resumed.
                if (paused && followUps.due(cfg)) { Thread.sleep(500); continue; }
                if (!planFollowUpPass(followUps, crawls, sites, cfg, crawlTask)) break;
                continue;
            }
            if (active.isEmpty()) {
                if (crawlTask.cancelled()) break;
                ctx.taskChanged(crawlTask);
                Thread.sleep(500);
                continue;
            }
            // Stop the moment the task is deleted, so nothing keeps crawling.
            if (crawlTask.cancelled()) { for (Crawl c : active) { final String id = c.sid; stopQuietly(() -> api.spiderStop(id)); } break; }
            // Honour a paused task by pausing the engine's crawls too.
            if (crawlTask.state() == ScanTask.State.PAUSED) {
                if (!zapPaused) {
                    // The pause began now, not when the engine has been told: the time its answers take is paused time too.
                    pausedAt = clock.getAsLong();
                    java.util.List<String> held = new ArrayList<>();
                    for (Crawl c : active) held.add(c.seed.service().url());
                    ScanGate.hold(api, crawlTask.number, held);   // a pause sends nothing more
                    for (Crawl c : active) { final String id = c.sid; stopQuietly(() -> api.spiderPause(id)); }
                    zapPaused = true;
                }
                Thread.sleep(500);
                continue;
            }
            if (zapPaused) {
                for (Crawl c : active) { final String id = c.sid; stopQuietly(() -> api.spiderResume(id)); }
                ScanGate.release(api, crawlTask.number);
                zapPaused = false;
                // A pause is not crawling time: the crawl's time limit does not run while the scan waits.
                long waited = clock.getAsLong() - pausedAt;
                for (Crawl c : active) c.heldFor(waited);
                for (Crawl c : followUps.pending) c.heldFor(waited);
            }
            if (notAnswering) {
                // Paused for a site that was not answering and resumed by the user, whether or not the engine was held in between:
                // judge the site from here on.
                notAnswering = false;
                if (crawlTask.note().startsWith(NOT_ANSWERING)) crawlTask.setNote("");   // another note is another's
                for (Crawl c : active) restartWatch(c, crawlTask);
            }
            long now = clock.getAsLong();
            for (Crawl c : active) {
                final String id = c.sid;
                String site = c.seed.service().url();
                osertsuite.core.SiteProgress.Site mine = sites.get(site);
                if (mine != null && mine.skipAsked()) {
                    stopQuietly(() -> api.spiderStop(id));
                    c.over = true;
                    continue;
                }
                int st = api.spiderStatus(id);
                c.lost = st < 0 ? c.lost + 1 : 0;
                if (c.lost >= LOST_AFTER) {
                    // The engine answers an error for a crawl it no longer holds (restarted, or removed): it will never end.
                    c.over = true;
                    crawlTask.log("The engine no longer knows the crawl of " + c.seed.url());
                    // A follow-up crawl is lost without the site being: its own crawl was over and is kept as it was.
                    if (!c.followUp) sites.set(site, osertsuite.core.SiteProgress.Status.FAILED, "The engine lost the crawl");
                    continue;
                }
                if (c.watch != null && now - c.watchedAt >= FAILURE_POLL_MS && pauseIfNotAnswering(crawlTask, c, now)) { notAnswering = true; break; }
                int own = locations(site);
                if (own >= 0) {
                    sites.locations(site, own);
                    if (own > c.lastLoc) { c.lastNew = now; c.lastLoc = own; }
                }
                checkLoops(site, crawlTask);
                boolean atLimit = false;
                if (st < 100 && now - c.began >= crawlLimit) {
                    // Still crawling at its time limit: it is stopped here, at the limit as stated.
                    stopQuietly(() -> api.spiderStop(id));
                    atLimit = true;
                }
                // The limits of a custom configuration: how many locations, and how many requests.
                String capped = null;
                if (st < 100 && !atLimit) {
                    capped = crawlCap(cfg.more(), own, cfg.more().maxRequests() > 0 ? requestsTo(site) : 0);
                    if (capped != null) stopQuietly(() -> api.spiderStop(id));
                }
                if ((st >= 100 || atLimit || capped != null) && c.followUp) {
                    c.over = true;   // the site's crawl was over before; only what the pass found is added to it
                    continue;
                }
                if (st >= 100 || atLimit || capped != null) {
                    c.over = true;
                    c.retryable = st >= 100 && !atLimit && capped == null;   // one cut short by a limit is not crawled again
                    String cut = capped != null ? capped : timeLimitNote("Crawl", cfg.crawlDurationMin(), atLimit, now - c.lastNew);
                    if (cut != null) crawlTask.log(several ? label(c.seed) + ": " + cut : cut);
                    try { for (String u : api.spiderOutOfScope(id)) noteSkipped(u); } catch (Exception ignore) { /* the list is then shorter */ }
                    if (cfg.more().readsWsdl()) readWsdls(site, crawlTask);
                    if (cfg.more().asksGraphql()) tryGraphql(site, crawlTask);
                    if (several && c.lastLoc <= 0) {
                        // Nothing came back from it at all: there is nothing to crawl further or to audit.
                        crawlTask.log("No page could be fetched from " + label(c.seed) + ": it is left out of the rest of the scan");
                        sites.set(site, osertsuite.core.SiteProgress.Status.FAILED, "No page could be fetched from the site");
                    } else {
                        ready.add(c.seed);
                        if (several) sites.set(site, osertsuite.core.SiteProgress.Status.QUEUED,
                                cfg.ajaxSpider() ? "Crawled. Queued for its browser crawl, which the engine runs one site at a time" : "Crawled. Queued for its audit");
                    }
                }
            }
            drain("crawl", true, crawlTask);
            int loc = totalLocations(seeds);
            if (loc >= 0 && loc != lastLoc) {
                crawlTask.setDiscoveredLocations(loc);
                crawlTask.log("Discovered " + loc + " location(s)");
                lastLoc = loc;
            }
            ctx.taskChanged(crawlTask);
            // A crawl with a limit on locations or requests is looked at more often, to stop nearer the limit.
            Thread.sleep(cfg.more().maxLocations() > 0 || cfg.more().maxRequests() > 0 ? 200 : 1000);
        }
        ScanGate.running(crawlTask.number, null);
        drain("crawl", true, crawlTask);

        // ---- then the browser crawl, one site at a time, and the audits together ----
        // The engine runs one browser crawl at a time, so the sites take that in
        // turn, in the order their crawls ended. A site's audit starts the moment
        // its own crawling is over and runs beside the others': the scan does not
        // wait for one site to be audited before it starts on the next.
        final ScanTask auditTask = crawlTask;
        final Audits audits = new Audits(seeds.size(), several, cfg, contextId, auditTask, policy);
        try {
            for (int turn = 0; turn < ready.size(); turn++) {
                Seed seed = ready.get(turn);
                String site = seed.service().url();
                boolean lastCrawl = turn == ready.size() - 1;
                if (crawlTask.cancelled()) break;
                if (skipped(sites, site, crawlTask)) { audits.passed(); continue; }

                // AJAX crawl (headless Chromium) for JavaScript-rendered routes.
                if (cfg.ajaxSpider()) {
                    sites.set(site, osertsuite.core.SiteProgress.Status.CRAWLING, "Browser crawl");
                    ctx.taskChanged(crawlTask);
                    runAjaxCrawl(seed.url(), contextId, cfg, crawlTask, sites.get(site), audits);
                }
                drain("crawl", true, crawlTask);
                checkLoops(site, crawlTask);
                sites.locations(site, locations(site));
                int kept = totalLocations(seeds);
                if (kept >= 0) crawlTask.setDiscoveredLocations(kept);
                if (crawlTask.cancelled()) break;
                if (skipped(sites, site, crawlTask)) { audits.passed(); continue; }
                osertsuite.core.SiteProgress.Site mine = sites.get(site);
                if (several) crawlTask.log("Crawl finished: " + label(seed) + ", "
                        + (mine == null ? 0 : mine.locations()) + " location(s)");
                if (lastCrawl) {
                    reportSkipped(crawlTask);
                    // With several sites each has said so itself, and the task's requests by now include audits.
                    if (!several) crawlTask.log("Crawl finished: " + crawlTask.requests() + " request(s)");
                }
                sites.set(site, thenAudit ? osertsuite.core.SiteProgress.Status.CRAWLED : osertsuite.core.SiteProgress.Status.FINISHED, "");
                ctx.taskChanged(crawlTask);
                if (!thenAudit) { audits.passed(); continue; }
                audits.add(seed);
                audits.poll();
            }
            // Every crawl is over: the audits still running are seen through.
            while (audits.busy()) {
                if (!audits.poll()) break;
                Thread.sleep(auditTask.state() == ScanTask.State.PAUSED ? 500 : 2000);
            }
            // Each pass took in what it could in its time; the rest of the audits' traffic is taken now.
            if (audits.setUp) drain("audit", false, auditTask);
            if (ready.isEmpty() && !crawlTask.cancelled()) {
                // No site could be crawled: the reasons are in the log, one a site.
                crawlTask.log("Crawl finished: " + crawlTask.requests() + " request(s)");
            }
            if (crawlTask.cancelled()) {
                audits.stopAll();
                crawlTask.log(audits.setUp ? "Audit stopped" : "Crawl stopped");
            } else if (thenAudit && audits.setUp) {
                settleOutOfBand(auditTask, audits.seen);
                // The findings as the task lists them, not every alert the engine raised for them.
                String src = "Scan " + auditTask.number;
                int finds = 0;
                for (Issue is : ctx.issues()) if (is.foundBy(src)) finds++;
                auditTask.log("Audit finished: " + finds + " finding(s)");
            }
        } finally {
            audits.stopAll();
            sites.stopRest();
            auditTask.setState(ScanTask.State.FINISHED);
            ctx.taskChanged(auditTask);
        }
    }

    /** The most sites audited at the same moment. Others wait for one to end. */
    static final int AUDITS_AT_ONCE = 6;

    /**
     * How many status readings in a row may be unreadable (negative: the engine
     * answers an error for a scan it no longer holds) before the scan is taken
     * as lost. One failed reading alone is only a hiccup.
     */
    static final int LOST_AFTER = 5;

    /** One site's audit as the engine runs it. */
    private static final class Audit extends Watched {
        final String aid;
        final RuleFeed rules;
        boolean paused, over;
        int status;
        int lost;   // unreadable status readings in a row
        Audit(Seed seed, String aid, RuleFeed rules) { super(seed); this.aid = aid; this.rules = rules; }
    }

    /**
     * The audits of one scan, run side by side. A site is added when its crawl
     * is over; {@link #poll} is called every second or two for as long as any
     * is running, from the loop that is crawling other sites or from the one
     * that waits for the audits to end.
     */
    private final class Audits {
        private final int total;
        private final boolean several;
        private final ScanConfig cfg;
        private final String contextId;
        private final ScanTask task;
        private final osertsuite.core.SiteProgress sites;
        private final java.util.List<Audit> running = new ArrayList<>();
        private final java.util.ArrayDeque<Seed> waiting = new java.util.ArrayDeque<>();
        private final Map<String, Issue.Severity> seen = new HashMap<>();
        boolean setUp;
        /** The policy this scan's audits run under, when it chose its checks; null when they run under the engine's own. */
        private final ScanPolicy.Made policy;
        private int done;            // sites with nothing more to audit: audited, skipped, failed, or never to be
        private boolean held;
        private boolean notAnswering;   // paused here because a site stopped answering
        // Throttled proof-of-life for the event log. The active-scan
        // percentage can sit at 0 for a while as the engine builds its
        // attack queue, so - like the crawl's "Discovered N locations" - the
        // audit reports what it has done so far whenever the numbers move, at
        // most about once every 15s, so a flat bar never reads as hung.
        private long lastProgressLog;
        private int lastLoggedReq = -1, lastLoggedFind = -1;

        Audits(int total, boolean several, ScanConfig cfg, String contextId, ScanTask task, ScanPolicy.Made policy) {
            this.policy = policy;
            this.total = Math.max(1, total);
            this.several = several;
            this.cfg = cfg;
            this.contextId = contextId;
            this.task = task;
            this.sites = task.sites();
        }

        boolean busy() { return !running.isEmpty() || !waiting.isEmpty(); }

        /** A site that will not be audited: it still counts towards the whole. */
        void passed() { done++; }

        /** Queue a site's audit. It starts at the next poll if fewer than the most allowed are running. */
        void add(Seed seed) {
            waiting.add(seed);
            if (running.size() >= AUDITS_AT_ONCE)
                sites.set(seed.service().url(), osertsuite.core.SiteProgress.Status.QUEUED, "Crawled. Queued for its audit: " + AUDITS_AT_ONCE + " sites are audited at once");
        }

        private void setUp() {
            if (setUp) return;
            setUp = true;
            // One job is one task: the card that said it was
            // crawling now says it is auditing and carries the issue counts.
            task.setType(ScanTask.Type.AUDIT);
            try {
                int rules = policy != null ? policy.rules() : 0;
                if (policy == null) for (JsonValue s : api.activeScanners()) if ("true".equals(ZapApi.str(s, "enabled"))) rules++;
                task.setAuditItemsTotal(rules);
            } catch (Exception ignore) { /* leave at 0 if ZAP cannot report it */ }
            // Apply the tier's audit settings once before starting. One scan at a time: two scans
            // writing the engine's rule settings at the same moment lose some of each other's writes.
            try { synchronized (AUDIT_SETUP_LOCK) {
                api.setAllAttackStrength(cfg.attackStrength());
                api.setAllAlertThreshold(cfg.alertThreshold());
                api.setInjectableParams(cfg.injectableMask());
                api.setInjectableRpc(cfg.rpcMask());
                api.setActiveDelayMs(cfg.delayMs());
                api.setActiveMaxScanDuration(cfg.scanDurationMin());
                applyAuditOptions(cfg);
                // The thread setting is the scan's: sites audited together share it.
                if (several && crawlThreads > 0)
                    api.setActiveThreadPerHost(Math.max(2, crawlThreads / Math.min(total, AUDITS_AT_ONCE)));
            } } catch (Exception ignore) { /* use the engine defaults */ }
            applyPointLimits(cfg, task);
            applyNameInsertionPoints(cfg, task);
            applyNestedInsertionPoints(cfg, task);
            applyRelocations(cfg, task);
            applyOutOfBand(task);
            task.log("Auditing with the ZAP active rules (" + cfg.name()
                    + ": strength " + cfg.attackStrength() + ", threshold " + cfg.alertThreshold() + ")"
                    + (policy == null ? "" : "; " + policy.rules() + " checks chosen for this scan, " + cfg.more().checks().enable().size() + " turned on and "
                    + cfg.more().checks().disable().size() + " turned off from the engine's own choice, which is not changed") + "...");
            ctx.taskChanged(task);
        }

        private void start(Seed seed) {
            String site = seed.service().url();
            if (skipped(sites, site, task)) { done++; return; }
            setUp();
            // The audit is bound to the scope context: only what the crawl
            // found inside it is attacked. Nothing crawled for this seed, or
            // a seed the scope no longer covers, is skipped with a note
            // rather than driving the loop with an id the engine rejected.
            String aid;
            try {
                aid = api.ascanScan(seed.url(), contextId, policy == null ? null : policy.name());
            } catch (Exception e) {
                task.log("Nothing to audit for " + label(seed) + ": " + e.getMessage());
                sites.set(site, osertsuite.core.SiteProgress.Status.FINISHED, "Nothing to audit");
                done++;
                return;
            }
            if (aid == null || aid.isBlank()) {
                task.log("Nothing to audit for " + label(seed)
                        + (task.discoveredLocations() <= 0 ? " (no crawlable content found)" : ""));
                sites.set(site, osertsuite.core.SiteProgress.Status.FINISHED, "Nothing to audit");
                done++;
                return;
            }
            sites.set(site, osertsuite.core.SiteProgress.Status.AUDITING, "");
            if (several) task.log("Auditing " + label(seed));
            Audit a = new Audit(seed, aid, new RuleFeed(api, aid, task.rules()));
            a.watch = watchFor(site, cfg.more().auditPause(), cfg.more().auditTimeoutSecs(), true, task);
            a.rules.pull();   // at once: the add-on listens to the scan from its first request or from this
            running.add(a);
            mark();
        }

        /** One audit can be held by itself. Several are held by their sites. */
        private void mark() {
            ScanGate.running(task.number, running.size() == 1 ? "A" + running.get(0).aid : null);
        }

        /** Stop whatever is still running: the task was deleted, or the scan is ending. */
        void stopAll() {
            for (Audit a : running) { final String id = a.aid; stopQuietly(() -> api.ascanStop(id)); }
            running.clear();
            waiting.clear();
            if (held) { ScanGate.release(api, task.number); held = false; }
            ScanGate.running(task.number, null);
        }

        /**
         * Look at every running audit once: follow a pause or a skip, take its
         * new findings and requests, and close it when it is done. Starts the
         * audits that were waiting for room. False when the task was deleted.
         */
        boolean poll() throws Exception {
            if (task.cancelled()) { stopAll(); return false; }
            if (task.state() == ScanTask.State.PAUSED) {
                if (!held && !running.isEmpty()) {
                    java.util.List<String> at = new ArrayList<>();
                    for (Audit a : running) at.add(a.seed.service().url());
                    ScanGate.hold(api, task.number, at);   // a pause sends nothing more
                    for (Audit a : running) { final String id = a.aid; stopQuietly(() -> api.ascanPause(id)); }
                    held = true;
                }
                return true;
            }
            if (held) {
                for (Audit a : running) { final String id = a.aid; stopQuietly(() -> api.ascanResume(id)); }
                ScanGate.release(api, task.number);
                held = false;
            }
            if (notAnswering) {
                // Paused for a site that was not answering and resumed by the user: judge the site from here on.
                notAnswering = false;
                if (task.note().startsWith(NOT_ANSWERING)) task.setNote("");
                for (Audit a : running) restartWatch(a, task);
            }
            while (!waiting.isEmpty() && running.size() < AUDITS_AT_ONCE) start(waiting.poll());
            if (running.isEmpty()) { progress(); return true; }

            for (Audit a : new ArrayList<>(running)) {
                final String id = a.aid;
                String site = a.seed.service().url();
                osertsuite.core.SiteProgress.Site own = sites.get(site);
                boolean left = own != null && own.skipAsked();
                if (left) stopQuietly(() -> api.ascanStop(id));
                else a.status = api.ascanStatus(id);
                if (!left) {
                    a.lost = a.status < 0 ? a.lost + 1 : 0;
                    if (a.lost >= LOST_AFTER) {
                        running.remove(a);
                        done++;
                        task.log("The engine no longer knows the audit of " + label(a.seed));
                        sites.set(site, osertsuite.core.SiteProgress.Status.FAILED, "The engine lost the audit");
                        mark();
                        continue;
                    }
                }
                a.rules.pull();
                pullAlerts(site, task, seen, left || a.status >= 100);
                // An audit that is over is not judged: what its site does now is no news to it. The findings are in before a pause.
                long polledAt = System.currentTimeMillis();
                if (!left && a.status < 100 && a.watch != null && polledAt - a.watchedAt >= FAILURE_POLL_MS && pauseIfNotAnswering(task, a, polledAt)) {
                    notAnswering = true;
                    break;
                }
                if (!left && a.status < 100) continue;
                running.remove(a);
                done++;
                if (left) {
                    task.log("Skipped the rest of " + label(a.seed) + ", as asked");
                    sites.set(site, osertsuite.core.SiteProgress.Status.SKIPPED, "Skipped during its audit");
                } else {
                    sites.set(site, osertsuite.core.SiteProgress.Status.FINISHED, "");
                    if (several) task.log("Audit finished: " + label(a.seed));
                }
                mark();
            }
            drain("audit", false, task, POLL_DRAIN_MS);
            progress();
            long nowMs = System.currentTimeMillis();
            int req = task.requests();
            // De-duplicated findings this task raised, not the raw alert count.
            String asrc = "Scan " + task.number;
            int finds = 0;
            for (Issue is : ctx.issues()) if (is.foundBy(asrc)) finds++;
            if (!running.isEmpty() && nowMs - lastProgressLog >= 15000 && (req != lastLoggedReq || finds != lastLoggedFind)) {
                String what = running.size() == 1 ? label(running.get(0).seed) : running.size() + " sites";
                task.log("Auditing " + what + ": " + req + " request(s), " + finds + " finding(s) so far");
                lastProgressLog = nowMs;
                lastLoggedReq = req;
                lastLoggedFind = finds;
            }
            ctx.taskChanged(task);
            return true;
        }

        /** The whole scan's progress: the sites done, and how far those being audited have got. */
        private void progress() {
            if (!setUp) return;
            long sum = (long) done * 100;
            for (Audit a : running) sum += Math.max(0, Math.min(100, a.status));
            task.setItemsTotal(100);
            task.setItemsDone((int) Math.min(100, sum / total));
        }
    }

    /**
     * Tell the engine how many of a request's insertion points the audit may use, and which frequent ones to leave out after
     * a few requests; with no limit, lift any an earlier scan set. The limit belongs to the engine, not to a task: when scans
     * run together the one that starts last sets it. Where it cannot be applied (the engine's add-on is too old, or could not
     * take its place), the task's log, its card and the alerts say so, and the audit uses every point.
     */
    void applyPointLimits(ScanConfig cfg, ScanTask task) {
        ScanConfig.PointLimits asked = cfg.more().points();
        String why;
        try {
            int gate = api.gateVersion();
            // An add-on that can limit but cannot leave out array elements still applies the rest, and says what it leaves.
            ScanConfig.PointLimits limits = asked;
            if (asked.failChecks() > 0 && gate < ZapApi.FAILING_POINTS_NEED_GATE) {
                limits = new ScanConfig.PointLimits(limits.maxPerRequest(), limits.frequentKinds(), limits.firstArrayElementOnly(), 0);
                String what = "Not leaving out points that keep failing: the engine's OSERT Suite add-on is older than version " + ZapApi.FAILING_POINTS_NEED_GATE
                        + ". The audit will probe every point to the end.";
                task.log(what);
                task.setCaution("not leaving out failing points", what);
                ctx.alert("scanner", "Scan " + task.number + ": " + what);
            }
            if (asked.firstArrayElementOnly() && gate < ZapApi.ARRAY_POINTS_NEEDS_GATE) {
                limits = new ScanConfig.PointLimits(limits.maxPerRequest(), limits.frequentKinds(), false, limits.failChecks());
                String what = "Not limiting the elements of arrays: the engine's OSERT Suite add-on is older than version " + ZapApi.ARRAY_POINTS_NEEDS_GATE
                        + ". The audit will use every element.";
                task.log(what);
                task.setCaution("not limiting array elements", what);
                ctx.alert("scanner", "Scan " + task.number + ": " + what);
            }
            if (gate < ZapApi.POINT_LIMITS_NEEDS_GATE) {
                if (!limits.any()) return;   // an add-on that cannot limit has no limit to lift
                why = "the engine's OSERT Suite add-on is older than version " + ZapApi.POINT_LIMITS_NEEDS_GATE;
            } else if (asked.any() && !limits.any()) {
                return;   // what was asked for could not be done and has been said; there is none to apply or to lift
            } else if (api.setPointLimits(limits)) {
                if (limits.any()) task.log(describe(limits));
                return;
            } else
                why = "the add-on could not take its place in front of the engine's insertion points";
        } catch (Exception e) {
            why = String.valueOf(e.getMessage());
        }
        if (!asked.any()) { task.log("Insertion point limits could not be lifted: " + why); return; }
        String what = "Not limiting the insertion points: " + why + ". The audit will use all of them.";
        task.log(what);
        task.setCaution("not limiting the insertion points", what);
        ctx.alert("scanner", "Scan " + task.number + ": " + what);
    }

    /** The limits on insertion points as a line for the log. */
    static String describe(ScanConfig.PointLimits l) {
        List<String> parts = new ArrayList<>();
        if (l.maxPerRequest() > 0) parts.add("at most " + l.maxPerRequest() + " in a request");
        if (l.frequentKinds() != 0)
            parts.add("a point that keeps coming back is audited in the first " + ScanConfig.PointLimits.FREQUENT_AFTER + " requests it is in");
        if (l.firstArrayElementOnly()) parts.add("only the first element of an array of values");
        if (l.failChecks() > 0) parts.add("a point whose probes fail " + l.failChecks() + " times in a row is left out of the checks that follow");
        return "Insertion points: " + String.join("; ", parts) + ".";
    }

    /**
     * Have the engine use the names of parameters as insertion points when the configuration asks for them, and not when it
     * does not (an earlier scan may have asked). Where that cannot be done (the engine's add-on is too old, or fails), the
     * task's log, its card and the alerts say so, and the audit goes on with the parameters' values only.
     */
    void applyNameInsertionPoints(ScanConfig cfg, ScanTask task) {
        // The names follow the ticks of the places they are in: names of query parameters need the query, of form parameters the body.
        boolean named = (cfg.injectableMask() & ScanConfig.INJECT_NAME) != 0;
        boolean inQuery = named && (cfg.injectableMask() & ScanConfig.INJECT_QUERY) != 0, inForm = named && (cfg.injectableMask() & ScanConfig.INJECT_BODY) != 0;
        boolean on = inQuery || inForm;
        String why;
        try {
            if (api.gateVersion() < ZapApi.NAMES_NEED_GATE) {
                if (!on) return;   // an add-on that cannot use them is not using them
                why = "the engine's OSERT Suite add-on is older than version " + ZapApi.NAMES_NEED_GATE;
            } else {
                api.setNameInsertionPoints(inQuery, inForm);
                if (on) task.log("Insertion points: the names of parameters are used too.");
                return;
            }
        } catch (Exception e) {
            why = String.valueOf(e.getMessage());
        }
        if (!on) {
            String what = "The names of parameters could not be taken out of the insertion points: " + why + ". The audit may use them.";
            task.log(what);
            task.setCaution("parameter names may be in use", what);
            return;
        }
        String what = "Not using the names of parameters as insertion points: " + why + ". The audit will use their values only.";
        task.log(what);
        task.setCaution("not using parameter names", what);
        ctx.alert("scanner", "Scan " + task.number + ": " + what);
    }

    /**
     * Have the audit use the leaves of JSON carried in query and form parameters, as the configuration says, or not use them where it
     * does not (an earlier scan may have asked). They follow the ticks of the places they are in, as the names of parameters do.
     * Where that cannot be done (the engine's add-on is too old, or fails), the task's log, its card and the alerts say so, and the
     * audit goes on with the parameters' values as whole strings.
     */
    void applyNestedInsertionPoints(ScanConfig cfg, ScanTask task) {
        boolean nested = (cfg.injectableMask() & ScanConfig.INJECT_NESTED) != 0;
        boolean inQuery = nested && (cfg.injectableMask() & ScanConfig.INJECT_QUERY) != 0, inForm = nested && (cfg.injectableMask() & ScanConfig.INJECT_BODY) != 0;
        boolean on = inQuery || inForm;
        String why;
        try {
            if (api.gateVersion() < ZapApi.NESTED_NEEDS_GATE) {
                if (!on) return;   // an add-on that cannot use them is not using them
                why = "the engine's OSERT Suite add-on is older than version " + ZapApi.NESTED_NEEDS_GATE;
            } else {
                api.setNestedInsertionPoints(inQuery, inForm);
                if (on) task.log("Insertion points: the leaves of JSON in " + (inQuery && inForm ? "query and form" : inQuery ? "query" : "form") + " parameters are used too.");
                return;
            }
        } catch (Exception e) {
            why = String.valueOf(e.getMessage());
        }
        if (!on) {
            String what = "The leaves of JSON in parameters could not be taken out of the insertion points: " + why + ". The audit may use them.";
            task.log(what);
            task.setCaution("nested values may be in use", what);
            return;
        }
        String what = "Not using the leaves of JSON in parameters as insertion points: " + why + ". The audit will use the whole values only.";
        task.log(what);
        task.setCaution("not using nested values", what);
        ctx.alert("scanner", "Scan " + task.number + ": " + what);
    }

    /**
     * Have the audit also move parameters from one place of a request to another, as the configuration says, or not where it does
     * not (an earlier scan may have asked). Where that cannot be done (the engine's add-on is too old, or fails), the task's log, its card
     * and the alerts say so, and the audit goes on with the parameters where they are.
     */
    void applyRelocations(ScanConfig cfg, ScanTask task) {
        int ways = (cfg.injectableMask() & ScanConfig.RELOCATE_ALL) >> ScanConfig.RELOCATION_SHIFT;
        String why;
        try {
            if (api.gateVersion() < ZapApi.RELOCATION_NEEDS_GATE) {
                if (ways == 0) return;   // an add-on that cannot move them is not moving them
                why = "the engine's OSERT Suite add-on is older than version " + ZapApi.RELOCATION_NEEDS_GATE;
            } else {
                api.setRelocations(ways);
                if (ways != 0) task.log("Insertion points: parameters are also moved to another place (" + Integer.bitCount(ways) + " rule" + (Integer.bitCount(ways) == 1 ? "" : "s") + ").");
                return;
            }
        } catch (Exception e) {
            why = String.valueOf(e.getMessage());
        }
        if (ways == 0) {
            String what = "The payload relocation rules could not be turned off: " + why + ". The audit may move parameters.";
            task.log(what);
            task.setCaution("relocation may be in use", what);
            return;
        }
        String what = "Not moving parameters to other places: " + why + ". The audit will put payloads where the parameters are.";
        task.log(what);
        task.setCaution("not relocating payloads", what);
        ctx.alert("scanner", "Scan " + task.number + ": " + what);
    }

    /** Whether this scan's audit has the engine's out-of-band checks in use: its end then asks the server what called. */
    private volatile boolean outOfBand;

    /** When this scan's audit set up its out-of-band checks: the server's silences from then on are its own. */
    private volatile long outOfBandFrom;

    /**
     * Give the engine's out-of-band checks the Collaborator's server, or turn them off where the Collaborator is turned off
     * (an earlier scan may have turned them on). They are said to be in use only when the engine is registered with the
     * server; where that cannot be done, the task's log and its card say so, and the audit goes on without them.
     */
    void applyOutOfBand(ScanTask task) {
        outOfBand = false;
        outOfBandFrom = System.currentTimeMillis();
        try {
            boolean off = "none".equals(ctx.settings().get("oast.mode", "default"));
            String server = ctx.collaborator().serverInUse();
            // What the engine sends its out-of-band server is not a request to the target: the scope setting does not drop it.
            osertsuite.proxy.EngineRelay.outOfBandServer(off || server == null || server.isBlank() ? null : HttpService.parse(server));
            OutOfBand.Outcome done = OutOfBand.apply(api, off, server, ctx.settings().get(osertsuite.oast.Collaborator.TOKEN_KEY, ""));
            // A server that was restarted, or let the registration go, no longer knows the engine: it registers again, so that
            // the rest of the scan is heard of. What called back in between is lost, and the scan's log says for how long.
            final ZapApi engine = api;
            osertsuite.proxy.EngineRelay.whenOutOfBandForgotten(() -> {
                try {
                    String failed = engine.outOfBandRegisterAgain();
                    osertsuite.core.Debug.log("the out-of-band server no longer held the engine's registration: "
                            + (failed.isEmpty() ? "registered again" : "not registered again (" + failed + ")"));
                } catch (Exception e) { osertsuite.core.Debug.log("the engine was not registered again with its out-of-band server: " + e); }
            });
            outOfBand = done.inUse();
            task.log(done.log());
            if (done.hasCaution()) {
                task.setCaution(done.cautionShortly(), done.caution());
                ctx.alert("scanner", "Scan " + task.number + ": " + done.caution());
            }
        } catch (Exception e) {
            String what = "Out-of-band checks could not be set up: " + e.getMessage() + ". The audit will not find what only shows by a call back.";
            task.log(what);
            task.setCaution("no out-of-band checks", what);
        }
    }

    /**
     * The audit is over: the engine asks its out-of-band server what called back, now and once more a little later, and
     * what it raises is taken in as this scan's findings. Where the server could not be asked, the task says so.
     */
    private void settleOutOfBand(ScanTask task, Map<String, Issue.Severity> seen) {
        if (!outOfBand || task.cancelled()) return;
        try {
            String missed = OutOfBand.settle(api, osertsuite.proxy.EngineRelay::outOfBandAnswers, osertsuite.proxy.EngineRelay::outOfBandFault,
                    task::cancelled, OutOfBand.SETTLE_MS);
            String gaps = OutOfBand.gaps(osertsuite.proxy.EngineRelay.outOfBandOutages(outOfBandFrom));
            if (gaps != null) {
                task.log(gaps);
                task.setCaution("out-of-band findings may be missing", gaps);
                ctx.alert("scanner", "Scan " + task.number + ": " + gaps);
            }
            if (missed != null) {
                task.log(missed);
                task.setCaution("out-of-band findings may be missing", missed);
                ctx.alert("scanner", "Scan " + task.number + ": " + missed);
            }
            for (String site : new ArrayList<>(feeds.keySet())) pullAlerts(site, task, seen, true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            String what = "The engine could not be asked for its out-of-band findings: " + e.getMessage() + ". Some may be missing.";
            task.log(what);
            task.setCaution("out-of-band findings may be missing", what);
        }
    }

    /** The audit's own timeout, User-Agent and list of parameters to leave alone. */
    private void applyAuditOptions(ScanConfig cfg) throws Exception {
        ScanConfig.Options o = cfg.more();
        api.setUserAgent(o.userAgent());
        api.setTimeoutSecs(timeoutFor(o.auditTimeoutSecs()));
        api.setSkippedParams(o.skips());
    }

    /**
     * Whether the address asks a service for its WSDL the usual way: {@code ?wsdl} or {@code ?singleWsdl}.
     * The engine's crawler knows a WSDL only by an address ending in {@code .wsdl}, and reads those itself.
     */
    public static boolean asksForWsdl(String url) {
        int q = url == null ? -1 : url.indexOf('?');
        if (q < 0) return false;
        String query = url.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) query = query.substring(0, hash);
        for (String part : query.split("&")) {
            String name = part.contains("=") ? part.substring(0, part.indexOf('=')) : part;
            if (name.equalsIgnoreCase("wsdl") || name.equalsIgnoreCase("singleWsdl")) return part.indexOf('=') < 0 || part.endsWith("=");
        }
        return false;
    }

    /** Where a GraphQL endpoint usually is. */
    static final String[] GRAPHQL_PATHS = {"/graphql", "/api/graphql", "/v1/graphql", "/v2/graphql", "/api/v1/graphql",
            "/graphql/v1", "/graphiql", "/query", "/api/query", "/graphql.php", "/graphql/console", "/gql", "/api/gql"};

    /** After a site's crawl: the usual GraphQL addresses are asked for a schema, whether or not a page links to them. */
    private void tryGraphql(String site, ScanTask task) {
        String base = site.endsWith("/") ? site.substring(0, site.length() - 1) : site;
        for (String path : GRAPHQL_PATHS) {
            if (task.cancelled()) return;
            if (api.importGraphql(base + path)) task.log("Found a GraphQL endpoint at " + base + path + " and requested what its schema describes");
        }
    }

    /** The addresses a site map lists, in its order: the {@code loc} of each entry. */
    public static java.util.List<String> sitemapLocations(String xml) {
        java.util.List<String> out = new ArrayList<>();
        if (xml == null) return out;
        // Each entry is found by its tags, and its blanks and CDATA wrapper are
        // taken off afterwards. One pattern did all of it once, with a run of
        // blanks that several of its parts could each take: an entry left open
        // before a few hundred blanks, in a site map the site writes itself,
        // had the matcher try every way of sharing them out, for hours, and the
        // crawl it was read for never started.
        java.util.regex.Matcher open = LOC_OPEN.matcher(xml), close = LOC_CLOSE.matcher(xml);
        int from = 0;
        while (open.find(from)) {
            if (!close.find(open.end())) break;   // none is closed after this one: nothing more to read
            String u = xml.substring(open.end(), close.start()).strip();
            if (u.regionMatches(true, 0, "<![CDATA[", 0, 9)) u = u.substring(9);
            if (u.endsWith("]]>")) u = u.substring(0, u.length() - 3);
            u = u.strip().replace("&amp;", "&").replace("&apos;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">");
            if (!u.isBlank()) out.add(u);
            from = close.end();
        }
        return out;
    }

    private static final java.util.regex.Pattern LOC_OPEN = java.util.regex.Pattern.compile("(?i)<loc>"),
            LOC_CLOSE = java.util.regex.Pattern.compile("(?i)</loc>");

    /**
     * Before a site's crawl, when the configuration limits what is taken from a site map: the map is
     * fetched here, a map of maps is followed one level, and the first addresses of the site, up to the
     * limit, are requested. The crawl that follows starts from them as well as from the scan's address.
     */
    private void readSitemap(String site, ScanConfig.Options o, ScanTask task) {
        if (!o.sitemap() || o.sitemapMax() <= 0) return;
        String base = site.endsWith("/") ? site.substring(0, site.length() - 1) : site;
        try {
            String xml = api.fetchBody(base + "/sitemap.xml");
            java.util.List<String> listed = sitemapLocations(xml);
            if (xml.toLowerCase(java.util.Locale.ROOT).contains("<sitemapindex")) {
                java.util.List<String> maps = listed;
                listed = new ArrayList<>();
                for (int i = 0; i < maps.size() && i < 10 && listed.size() < o.sitemapMax(); i++) {
                    if (task.cancelled()) return;
                    if (!maps.get(i).startsWith(base + "/")) continue;
                    listed.addAll(sitemapLocations(api.fetchBody(maps.get(i))));
                    try { api.deleteSiteNode(maps.get(i)); } catch (Exception ignore) { /* as above */ }
                }
            }
            // The crawl starts from everything recorded for the site, and would read all of a map it found there.
            try { api.deleteSiteNode(base + "/sitemap.xml"); } catch (Exception ignore) { /* not recorded: nothing to take out */ }
            java.util.Set<String> taken = new java.util.LinkedHashSet<>();
            for (String u : listed) {
                if (taken.size() >= o.sitemapMax()) break;
                if (u.startsWith(base + "/") || u.equals(base)) taken.add(u);
            }
            for (String u : taken) {
                if (task.cancelled()) return;
                try { api.accessUrl(u); } catch (Exception ignore) { /* one address that does not answer */ }
            }
            if (!listed.isEmpty())
                task.log("Site map of " + base + ": requested " + taken.size() + " of the " + listed.size() + " addresses it lists (limit " + o.sitemapMax() + ")");
        } catch (Exception e) {
            task.log("The site map of " + base + " could not be read: " + e.getMessage());
        }
    }

    /** After a site's crawl: each WSDL it found by such an address is read, and its operations requested. */
    private void readWsdls(String site, ScanTask task) {
        java.util.List<String> found;
        try { found = api.urls(site); } catch (Exception e) { return; }
        int read = 0;
        for (String u : found) {
            if (!asksForWsdl(u) || task.cancelled() || read >= 20) continue;
            try {
                api.importWsdl(u);
                read++;
                task.log("Read the service description at " + u + " and requested its operations");
            } catch (Exception e) {
                task.log("The service description at " + u + " could not be read: " + e.getMessage());
            }
        }
    }

    /** A scan's timeout in seconds: its own when it sets one (0 is none), else the one in Settings > Network > Connections > Timeouts. */
    private static int timeoutFor(int own) {
        return own >= 0 ? own : globalTimeoutSecs(osertsuite.core.HttpClient.defaultConnectTimeoutMs, osertsuite.core.HttpClient.defaultReadTimeoutMs);
    }

    /** The engine has one timeout where the settings have two: the longer is taken, and 0 when either is without limit. */
    public static int globalTimeoutSecs(int connectMs, int readMs) {
        if (connectMs == Integer.MAX_VALUE || readMs == Integer.MAX_VALUE) return 0;
        return Math.max(1, (int) Math.ceil(Math.max(connectMs, readMs) / 1000.0));
    }

    /** What to say when a crawl has reached a limit of its configuration, or null while it is inside them. */
    public static String crawlCap(ScanConfig.Options o, int locations, int requests) {
        if (o.maxLocations() > 0 && locations >= o.maxLocations())
            return "Crawl stopped at its limit of " + o.maxLocations() + " unique locations";
        if (o.maxRequests() > 0 && requests >= o.maxRequests())
            return "Crawl stopped at its limit of " + o.maxRequests() + " requests";
        return null;
    }

    private int requestsTo(String site) {
        try { return api.messageCount(site); } catch (Exception e) { return 0; }
    }

    private static String label(Seed seed) {
        String url = seed.service().url();
        int i = url.indexOf("://");
        return i < 0 ? url : url.substring(i + 3);
    }

    /** The most addresses asked for again in one follow-up pass, for all sites; the rest stay for the next pass. */
    public static final int MOST_RETRIED_PER_PASS = 50;
    /** The most follow-up crawls running together: a site that has just failed to answer is not met with all of them at once. */
    static final int FOLLOW_UPS_AT_ONCE = 5;
    /** How long requests still waiting are given to be counted failed once the crawl has ended (the engine's timeout is over; the add-on adds a grace of two seconds), and how often they are looked at. */
    static final long SETTLE_MS = 5_000, SETTLE_POLL_MS = 500;

    /** Where the follow-up passes of a crawl have got to. */
    private static final class FollowUps {
        int passes;
        boolean saidOldAddon;
        /** Crawls of a pass that have not been started yet, in order: only {@link #FOLLOW_UPS_AT_ONCE} run together. */
        final java.util.ArrayDeque<Crawl> pending = new java.util.ArrayDeque<>();

        /** Whether the configuration allows another pass. */
        boolean due(ScanConfig cfg) { return passes < cfg.more().crawlRetries(); }
    }

    /**
     * Find the requests of the crawl that were not answered, as the configuration says, and line up a crawl from each
     * address for {@link #startFollowUps}, so that what lies behind a page that failed is found too. A site's follow-up
     * crawls are cut by the same limits as its own crawl, and share its time limit: they count from when it began. Only
     * sites whose crawl ended on its own, and were not skipped, are asked again. Nothing is done when the configuration
     * asks for no passes, the passes are used, nothing failed, or the engine's add-on cannot say what failed.
     *
     * @return whether crawls were lined up
     */
    private boolean planFollowUpPass(FollowUps f, List<Crawl> crawls, osertsuite.core.SiteProgress sites, ScanConfig cfg, ScanTask task) {
        if (!f.due(cfg)) return false;
        if (api.gateVersion() < ZapApi.FAILED_NEEDS_GATE) {
            if (!f.saidOldAddon) {
                f.saidOldAddon = true;
                task.log("Not asking again for requests that got no answer: the engine's add-on is older than version " + ZapApi.FAILED_NEEDS_GATE
                        + ". Update it from Settings to use follow-up passes.");
            }
            return false;
        }
        java.util.Map<String, Crawl> origins = new java.util.LinkedHashMap<>();
        for (Crawl c : crawls) {
            osertsuite.core.SiteProgress.Site mine = sites.get(c.seed.service().url());
            if (!c.followUp && c.retryable && (mine == null || !mine.skipAsked())) origins.putIfAbsent(c.seed.service().url(), c);
        }
        java.util.Map<String, List<String>> failed = failedAfterSettling(new ArrayList<>(origins.keySet()), task);
        int count = 0;
        for (java.util.Map.Entry<String, List<String>> site : failed.entrySet()) {
            Crawl origin = origins.get(site.getKey());
            for (String address : site.getValue()) {
                Crawl c = new Crawl(new Seed(origin.seed.service(), address));
                c.followUp = true;
                c.began = c.lastNew = origin.began;
                f.pending.add(c);
                count++;
            }
        }
        if (count == 0) {
            task.log(f.passes == 0 ? "No request to ask again: every request the crawl sent was answered in time"
                    : "Follow-up passes ended: no request is left without an answer");
            return false;
        }
        f.passes++;
        // The follow-up crawls are not those the engine was told to hold singly: hold the whole site when the scan is paused.
        ScanGate.running(task.number, null);
        task.log("Follow-up pass " + f.passes + " (up to " + cfg.more().crawlRetries() + "): asking again for " + count + " request"
                + (count == 1 ? "" : "s") + " that got no answer, " + FOLLOW_UPS_AT_ONCE + " crawls at a time");
        ctx.taskChanged(task);
        return true;
    }

    /** Start the lined-up follow-up crawls, as many as may run together with those running. */
    private void startFollowUps(FollowUps f, List<Crawl> crawls, String scopeContext, ScanTask task) {
        int running = 0;
        for (Crawl c : crawls) if (c.followUp && !c.over) running++;
        while (running < FOLLOW_UPS_AT_ONCE && !f.pending.isEmpty()) {
            Crawl c = f.pending.poll();
            try {
                c.sid = api.spiderScan(c.seed.url(), 0, scopeContext);
                if (c.sid == null || c.sid.isBlank()) { c.sid = null; c.error = "The engine did not start the crawl"; }
            } catch (Exception e) {
                c.error = String.valueOf(e.getMessage());
            }
            if (c.error != null) {
                // Not added to the crawls: the loop would take it for its site's own crawl failing.
                task.log("The engine did not ask again for " + c.seed.url() + ": " + c.error);
                continue;
            }
            crawls.add(c);
            running++;
        }
    }

    /**
     * Sites' crawl requests that failed (see {@link ZapApi#takeFailedRequests}), at most {@link #MOST_RETRIED_PER_PASS} in
     * all. A request the crawl gave up on is not counted failed at once, so while some are still waiting the add-on is asked
     * again, for a few seconds, and what fails meanwhile is taken too.
     */
    private java.util.Map<String, List<String>> failedAfterSettling(List<String> sites, ScanTask task) {
        java.util.Map<String, List<String>> got = new java.util.LinkedHashMap<>();
        java.util.Set<String> unasked = new java.util.HashSet<>();
        long end = System.currentTimeMillis() + SETTLE_MS;
        int taken = 0;
        try {
            while (true) {
                boolean waiting = false;
                for (String site : sites) {
                    if (taken >= MOST_RETRIED_PER_PASS || unasked.contains(site)) continue;
                    try {
                        ZapApi.Failed failed = api.takeFailedRequests(FailureWatch.hostPort(site), MOST_RETRIED_PER_PASS - taken);
                        if (!failed.addresses().isEmpty()) got.computeIfAbsent(site, k -> new ArrayList<>()).addAll(failed.addresses());
                        taken += failed.addresses().size();
                        waiting |= failed.waiting() > 0;
                    } catch (Exception e) {
                        unasked.add(site);
                        task.log("Could not ask the engine which requests to " + site + " got no answer: " + e.getMessage());
                    }
                }
                if (!waiting || taken >= MOST_RETRIED_PER_PASS || task.cancelled() || System.currentTimeMillis() >= end) return got;
                Thread.sleep(SETTLE_POLL_MS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return got;
        }
    }

    /**
     * The failures an earlier scan of these sites left in the engine's add-on are not this scan's: they are taken and
     * dropped before its crawl starts. Nothing is done when the configuration asks for no passes or the add-on is older.
     */
    private void forgetEarlierFailures(List<Seed> seeds, ScanConfig cfg) {
        if (cfg.more().crawlRetries() <= 0 || api.gateVersion() < ZapApi.FAILED_NEEDS_GATE) return;
        for (Seed seed : seeds) {
            try { api.takeFailedRequests(FailureWatch.hostPort(seed.service().url()), Integer.MAX_VALUE); } catch (Exception ignore) { /* then they may be asked for again */ }
        }
    }

    /** One site's crawl as the engine runs it. */
    /** What is crawled or audited, one site at a time, and may be watched for a site that stops answering. */
    abstract static class Watched {
        final Seed seed;
        /** Judges whether the site has stopped answering; null when the configuration sets no limit or it cannot be judged. */
        FailureWatch watch;
        long watchedAt;
        Watched(Seed seed) { this.seed = seed; }
    }

    static final class Crawl extends Watched {
        volatile String sid;        // the engine's number for it, once it has started
        volatile String error;      // why it could not be started, if it could not
        volatile long began = System.currentTimeMillis();
        volatile long lastNew = began;
        int lastLoc = -1;
        int lost;   // unreadable status readings in a row
        boolean over;
        /** This crawl asks again for an address that was not answered, in a follow-up pass; its site's crawl is already over. */
        boolean followUp;
        /** The crawl ended on its own, not at a limit: requests of it that got no answer may be asked for again. */
        boolean retryable;
        Crawl(Seed seed) { super(seed); }

        /** The crawl was held for this long: its clocks, for the time limit and for a stalled crawl, do not count it. */
        void heldFor(long millis) {
            began += millis;
            lastNew += millis;
        }
    }

    /** How often a crawl's unanswered requests are looked at, in milliseconds. */
    static final long FAILURE_POLL_MS = 2_000;
    /** What a task's note says while its crawl is paused because a site stopped answering; the site follows. */
    static final String NOT_ANSWERING = "Site not answering";

    /**
     * The watch for a site's crawl, or null when the configuration sets no limit on unanswered requests, or one cannot
     * be kept: the engine's add-on is too old, the engine has no timeout so no request can be late, or the add-on
     * could not be asked. In those cases the task's card, its log and the alerts say so, so a limit that is set is
     * never quietly absent.
     */
    private FailureWatch watchFor(String site, ScanConfig.PauseLimits limits, int timeoutSecs, boolean audit, ScanTask task) {
        if (!limits.any()) return null;
        String why;
        try {
            if (api.gateVersion() < ZapApi.OUTCOMES_NEEDS_GATE)
                why = "the engine's OSERT Suite add-on is older than version " + ZapApi.OUTCOMES_NEEDS_GATE;
            else if (timeoutFor(timeoutSecs) <= 0)
                why = "no time limit on a request is set, so none can go unanswered for too long";
            else {
                String at = FailureWatch.hostPort(site);
                FailureWatch w = new FailureWatch(limits, at, audit, ZapApi.Outcome.NONE);
                w.restart(w.read(api));
                return w;
            }
        } catch (Exception e) {
            why = String.valueOf(e.getMessage());
        }
        String what = "Not watching the " + (audit ? "audit" : "crawl") + " for requests that get no answer at " + site + ": " + why + ". The " + (audit ? "audit" : "crawl") + " will not pause if the site stops answering.";
        task.log(what);
        // Both the crawl and the audit of a site can have the same to say: the card keeps one line, the detail keeps both.
        task.setCaution("not watching for a site that stops answering", task.cautionDetail().isEmpty() ? what : task.cautionDetail() + "\n" + what);
        ctx.alert("scanner", "Scan " + task.number + ": " + what);
        return null;
    }

    /**
     * Look at how a site's crawl is faring and, when the site has stopped answering, pause the crawl and say so on the
     * task and in the alerts. The crawl loop then holds the engine as it does for any pause. A watch that cannot ask the
     * engine is dropped, once, with a line in the task's log. Returns whether it paused.
     */
    private boolean pauseIfNotAnswering(ScanTask task, Watched c, long nowMs) {
        c.watchedAt = nowMs;
        String reason;
        try {
            reason = c.watch.reason(c.watch.read(api));
        } catch (Exception e) {
            dropWatch(c, task, e);
            return false;
        }
        if (reason == null || task.state() != ScanTask.State.RUNNING) return false;
        String site = c.seed.service().url();
        String what = c.watch.what() + " of " + site + " paused: " + reason + ". The whole scan is paused: resume it from the Dashboard when the site is back, or skip the site to go on with the others. "
                + "The count starts again when you resume.";
        task.setNote(NOT_ANSWERING + ": " + site);
        task.log(what);
        ctx.alert("scanner", "Scan " + task.number + ": " + what);
        task.setState(ScanTask.State.PAUSED);   // last: whoever sees the pause finds the note and the log already there
        ctx.taskChanged(task);
        return true;
    }

    /** Judge a site from now on, after the crawl was paused for it and resumed. */
    private void restartWatch(Watched c, ScanTask task) {
        if (c.watch == null) return;
        try {
            c.watch.restart(c.watch.read(api));
        } catch (Exception e) {
            dropWatch(c, task, e);
        }
    }

    /** The engine cannot be asked how a site's requests fare: stop watching it, and say so once. */
    private static void dropWatch(Watched c, ScanTask task, Exception why) {
        c.watch = null;
        task.log("Stopped watching for requests that get no answer at " + c.seed.service().url() + ": " + why.getMessage());
    }

    /** Whether the user asked for this site to be left out; if so it is marked and said, once. */
    private boolean skipped(osertsuite.core.SiteProgress sites, String site, ScanTask task) {
        osertsuite.core.SiteProgress.Site s = sites.get(site);
        if (s == null || !s.skipAsked()) return false;
        if (s.status() != osertsuite.core.SiteProgress.Status.SKIPPED) sites.set(site, osertsuite.core.SiteProgress.Status.SKIPPED, "Skipped, as asked");
        if (saidSkipped.add(site)) {
            task.log("Skipped " + s.host() + ", as asked");
            ctx.taskChanged(task);
        }
        return true;
    }

    private final java.util.Set<String> saidSkipped = new java.util.HashSet<>();
    private int crawlThreads;

    /**
     * How many pages each site's plain crawl fetches at once when several sites are crawled together: the scan's threads, as the
     * configuration's speed allows, shared between the sites and at least one each. A slow crawl of one site has two threads; of several,
     * one each.
     */
    static int spiderThreadsPerSite(ScanConfig cfg, int threads, int sites) {
        return Math.max(1, cfg.more().pace().speed().threads(threads) / Math.max(1, sites));
    }
    /** The scan's thread setting, which sites crawled together share between them. */
    public void setCrawlThreads(int n) { crawlThreads = n; }

    private osertsuite.core.Scope scanScope;
    /**
     * The scan's own scope: its sites, with what the wizard's detailed scope
     * adds or takes away. It binds the engine and decides which requests are
     * the scan's. The project's scope plays no part: that is the user's.
     */
    public void setScanScope(osertsuite.core.Scope scope) { scanScope = scope; }

    /** The scope this scan runs in: the one it was given, or else its sites and no more. */
    private osertsuite.core.Scope scopeOf(java.util.List<Seed> seeds) {
        if (scanScope == null) {
            scanScope = new osertsuite.core.Scope();
            for (Seed seed : seeds) scanScope.includeSite(seed.service());
        }
        return scanScope;
    }

    /** Unique discovered locations across every seed host, or -1 if none known. */
    private int totalLocations(java.util.List<Seed> seeds) {
        int total = 0; boolean any = false;
        for (Seed seed : seeds) {
            int n = locations(seed.service().url());
            if (n >= 0) { total += n; any = true; }
        }
        return any ? total : -1;
    }

    /** Count issues this task has reported, across every target. */
    static final String NO_BROWSER = "JavaScript-rendered pages were not crawled: the browser sandbox is not available on"
            + " this system. To crawl them, enable \"Allow OSERT Suite's browser to run without a"
            + " sandbox\" under Settings > Tools > Browser.";
    private boolean warnedNoBrowser;

    /** The browser crawl could not run: said on the task, in its log and in the event log. */
    private void browserCrawlFailed(ScanTask crawlTask, String why) {
        String full = "The browser crawl did not run, so pages built by JavaScript were not crawled: " + why;
        crawlTask.setCaution("browser crawl did not run", full);
        crawlTask.log(full);
        ctx.alert("scanner", "Scan " + crawlTask.number + ": " + full);
        ctx.taskChanged(crawlTask);
    }

    /** A browser crawl with no time limit ends when it has found nothing new for this long. */
    static final long AJAX_IDLE_MS = 10 * 60_000L;

    /**
     * How long the browser crawl may go without discovering a new location before it is ended. A page can give the browser
     * something to click for ever (a button that opens and closes a panel, say) with nothing new behind it, and the crawl
     * then spends its whole time allowance there. With no time limit this is ten minutes; with one it is a fifth of the
     * allowance, two minutes at least and ten at most, so a scan type that gives the crawl longer also waits longer.
     */
    static long ajaxIdleMs(int limitMin) {
        if (limitMin <= 0) return AJAX_IDLE_MS;
        return Math.max(2 * 60_000L, Math.min(AJAX_IDLE_MS, limitMin * 60_000L / 5));
    }

    /** What the task log says when the browser crawl is ended for finding nothing new. */
    static String ajaxIdleNote(long idleMs) {
        long minutes = Math.max(1, idleMs / 60_000);
        return "AJAX crawl stopped: no new location was discovered in the last " + minutes + (minutes == 1 ? " minute" : " minutes");
    }

    /**
     * Give the browser crawl its pool of browsers and its way of waiting and clicking, as the configuration's pace says. They are set
     * every time, whatever they are, so that what an earlier scan asked of the engine does not stay.
     */
    void applyBrowserPace(ScanConfig cfg) throws Exception {
        CrawlPace pace = cfg.more().pace();
        api.setAjaxBrowsers(pace.speed().browsers());   // bound the headless-browser pool
        api.setAjaxWaits(pace.strategy().eventWaitMs(), pace.strategy().reloadWaitMs());
        api.setAjaxClicking(pace.strategy().clickElementsOnce(), pace.strategy().randomInputs());
    }

    /**
     * Run ZAP's AJAX spider (a real headless Chromium) over the seed, so that
     * JavaScript-rendered links and routes are discovered and fed to the audit.
     * Bounded by a time budget; absence of the add-on or a browser is not fatal.
     */
    private void runAjaxCrawl(String seedUrl, String contextId, ScanConfig cfg, ScanTask crawlTask, osertsuite.core.SiteProgress.Site own, Audits audits) {
        // The engine's browser follows the same sandbox setting as OSERT Suite's
        // own. Where the system refuses the sandbox and the setting is off, the
        // browser cannot start: say so, rather than crawl nothing in silence.
        boolean noSandbox = ctx.settings().getBool(osertsuite.proxy.BrowserFlags.NO_SANDBOX, false);
        try { api.setBrowserSandboxOff(noSandbox); } catch (Exception ignore) { }
        // The browser is part of the scan. Without it the scan is not the scan
        // that was asked for, and the task says so where it cannot be missed.
        String chrome = osertsuite.proxy.EmbeddedBrowser.findBinary(), driver = osertsuite.proxy.EmbeddedBrowser.findDriver();
        if (chrome == null || driver == null) {
            browserCrawlFailed(crawlTask, "OSERT Suite's browser is not installed.");
            return;
        }
        try { api.setBrowserPaths(chrome, driver); } catch (Exception ignore) { /* the engine was told when it started */ }
        if (!noSandbox && !osertsuite.proxy.EmbeddedBrowser.sandboxWorks()) {
            crawlTask.setCaution("browser crawl did not run", NO_BROWSER);
            crawlTask.log(NO_BROWSER);
            if (!warnedNoBrowser) {
                warnedNoBrowser = true;
                ctx.alert("scanner", "Scan " + crawlTask.number + ": " + NO_BROWSER);
            }
            ctx.taskChanged(crawlTask);
            return;
        }
        // The engine has one crawl browser: a second scan waits its turn rather than
        // be refused, or have its crawl stopped when the first scan's ends.
        boolean waited = false;
        try {
            while (!AJAX_TURN.tryLock(1, java.util.concurrent.TimeUnit.SECONDS)) {
                if (crawlTask.cancelled()) return;
                if (!waited) {
                    waited = true;
                    crawlTask.log("Waiting for another scan's browser crawl to finish");
                    ctx.taskChanged(crawlTask);
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            api.setAjaxBrowser("chrome-headless");
            try {
                applyBrowserPace(cfg);
            } catch (Exception e) {
                // The crawl goes on with what the engine has, and says so: its strategy is not the one asked for.
                String what = "The crawl strategy and speed could not be applied to the browser crawl: " + e.getMessage();
                crawlTask.log(what);
                crawlTask.setCaution("crawl strategy not applied", what);
            }
            try {
                // The engine's own limit is set a minute later than the scan's: Open
                // Suite ends the crawl at the limit itself, and so knows that it did.
                api.setAjaxMaxDuration(cfg.ajaxMaxDurationMin() > 0 ? cfg.ajaxMaxDurationMin() + 1 : 0);
                api.setAjaxMaxCrawlDepth(cfg.ajaxMaxDepth());
                api.setAjaxMaxCrawlStates(cfg.ajaxMaxStates());
                api.setAjaxClickAll(cfg.more().clickAll());
                api.setUserAgent(cfg.more().userAgent());
            } catch (Exception ignore) { /* use the engine defaults */ }
            // A crawl that was just stopped (a deleted scan, a time limit) is still
            // closing its browsers, and the engine refuses another until it has.
            awaitAjaxIdle();
            crawlTask.log("Starting AJAX crawl (headless Chromium, executes JavaScript)...");
            ctx.taskChanged(crawlTask);
            // Bound to the scope context like the traditional crawl.
            api.ajaxSpiderScan(seedUrl, contextId == null ? null : scopeContext);
            ScanGate.running(crawlTask.number, "J");

            // The time limit is kept here. Within it, or with none, the crawl ends when
            // the browser has nothing left to try, or when it has gone a good while
            // without finding anything new: a single-page application can be clicked
            // through for ever.
            boolean limited = cfg.ajaxMaxDurationMin() > 0, atLimit = false;
            long began = System.currentTimeMillis(), lastNew = began;
            long deadline = limited ? began + cfg.ajaxMaxDurationMin() * 60_000L : Long.MAX_VALUE;
            long idleMs = ajaxIdleMs(cfg.ajaxMaxDurationMin());
            int lastLoc = -1;
            String baseurl = HttpService.parse(seedUrl).url();
            while ("running".equalsIgnoreCase(api.ajaxSpiderStatus())) {
                // A deleted task stops the AJAX spider (the finally block below), and so does a site the user skips.
                if (crawlTask.cancelled()) break;
                if (own != null && own.skipAsked()) break;
                // Other sites' audits go on while this one is crawled.
                if (audits != null && !audits.poll()) break;
                drain("crawl", true, crawlTask, POLL_DRAIN_MS);
                checkLoops(baseurl, crawlTask);
                int loc = locations(baseurl);
                if (loc >= 0 && loc != lastLoc) {
                    // The task's figure is every site's; this site's is its own.
                    crawlTask.sites().locations(baseurl, loc);
                    int every = 0;
                    for (osertsuite.core.SiteProgress.Site each : crawlTask.sites().all()) every += each.locations();
                    crawlTask.setDiscoveredLocations(Math.max(loc, every));
                    crawlTask.log("Discovered " + Math.max(loc, every) + " location(s)");
                    if (loc > lastLoc) lastNew = System.currentTimeMillis();
                    lastLoc = loc;
                }
                ctx.taskChanged(crawlTask);
                long now = System.currentTimeMillis();
                if (now >= deadline) {
                    try { api.ajaxSpiderStop(); } catch (Exception ignore) { }
                    atLimit = true;
                    break;
                }
                if (now - lastNew > idleMs) {
                    crawlTask.log(ajaxIdleNote(idleMs));
                    try { api.ajaxSpiderStop(); } catch (Exception ignore) { }
                    break;
                }
                Thread.sleep(1500);
            }
            if (!crawlTask.cancelled()) {
                long now = System.currentTimeMillis();
                String cut = timeLimitNote("AJAX crawl", cfg.ajaxMaxDurationMin(), atLimit, now - lastNew);
                if (cut != null) crawlTask.log(cut);
            }
            drain("crawl", true, crawlTask);
            crawlTask.log("AJAX crawl finished");
        } catch (Exception e) {
            // Add-on missing, no browser/driver, or the engine refused: carry on
            // with whatever the traditional spider found.
            browserCrawlFailed(crawlTask, String.valueOf(e.getMessage()));
        } finally {
            // Always stop the AJAX spider so ZAP releases its headless browsers,
            // even if the crawl was interrupted or threw.
            try { api.ajaxSpiderStop(); } catch (Exception ignore) { }
            // The turn is given up only once the engine has let go of the crawl:
            // the scan waiting for it would be refused, and told its crawl did not run.
            awaitAjaxIdle();
            ScanGate.running(crawlTask.number, null);
            AJAX_TURN.unlock();
        }
        ctx.taskChanged(crawlTask);
    }

    /** How long a stopped browser crawl is given to close its browsers. */
    static final long AJAX_STOP_MS = 60_000;

    /** Wait, within a limit, until the engine reports no browser crawl running. */
    private void awaitAjaxIdle() {
        long until = System.currentTimeMillis() + AJAX_STOP_MS;
        try {
            while (System.currentTimeMillis() < until && "running".equalsIgnoreCase(api.ajaxSpiderStatus())) Thread.sleep(250);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // the engine is not answering: nothing to wait for
        }
    }

    /** A ZAP control call (stop/pause/resume) whose failure must never abort the
     *  scan loop: the engine may have already finished the scan being stopped. */
    private interface ZapCall { void run() throws Exception; }
    private static void stopQuietly(ZapCall c) {
        try { c.run(); } catch (Exception ignore) { }
    }

    /** Unique discovered locations under baseurl, or the last value on error. */
    private int locations(String baseurl) {
        try { return api.uniqueLocations(baseurl); } catch (Exception e) { return -1; }
    }

    /**
     * Fetch the engine's alerts for the target and add any this audit has not
     * seen to the issue list, then recount the task's badges from what it has
     * seen. The badges count every alert the audit found, whether or not the
     * shared issue list already held the same finding: the live passive audit
     * usually raises the header and disclosure findings first, and an audit
     * that found them too still found them.
     */
    private final Map<String, AlertFeed> feeds = new HashMap<>();   // one for each site this scan reads alerts of

    private void pullAlerts(String baseurl, ScanTask task, Map<String, Issue.Severity> seen) throws Exception {
        pullAlerts(baseurl, task, seen, false);
    }

    /**
     * @param all read every alert waiting, however many: for the last look, when the
     *            audit is over. While it runs one part is read at a time, so that a
     *            long backlog does not keep the scan from seeing a pause or a stop.
     */
    private void pullAlerts(String baseurl, ScanTask task, Map<String, Issue.Severity> seen, boolean all) throws Exception {
        String source = "Scan " + task.number;
        // One evidence cache for this listing: findings on the same message
        // share its request/response pair instead of copying it per alert.
        java.util.Map<String, Evidence> evidence = new java.util.HashMap<>();
        // Only the alerts raised since the last look are read: see AlertFeed.
        AlertFeed feed = feeds.computeIfAbsent(baseurl == null ? "" : baseurl, b -> new AlertFeed(api, b));
        do {
            for (JsonValue a : feed.next()) {
                String id = ZapApi.str(a, "id");
                if (id == null || seen.containsKey(id)) continue;
                Issue is = mapAlert(api, a, evidence, consolidatePassive);
                if (is == null) continue;
                seen.put(id, is.severity());
                is.setSource(source);
                // addIssue de-duplicates and records this task as a finder, so the
                // live passive poller getting to a finding first no longer hides it
                // from the audit's own view, and a re-run audit shows it too.
                ctx.addIssue(is);
            }
        } while (all && feed.more() && !task.cancelled());
        // The card counts are this task's de-duplicated findings by severity, not
        // the raw alert count: a site-wide finding seen on many URLs is one issue,
        // so counting raw alerts over-stated the total many times over.
        int h = 0, m = 0, l = 0, i = 0;
        for (Issue is : ctx.issues()) {
            if (!is.foundBy(source)) continue;
            switch (is.severity()) {
                case HIGH -> h++;
                case MEDIUM -> m++;
                case LOW -> l++;
                case INFORMATION -> i++;
            }
        }
        task.setCounts(h, m, l, i);
    }

    // ------------------------------------------------- alert -> Issue mapping

    /**
     * Translate one ZAP alert JSON object into an OSERT Suite {@link Issue}. When
     * {@code api} is non-null the alert's HTTP message is fetched and attached.
     */
    public static Issue mapAlert(ZapApi api, JsonValue a) {
        return mapAlert(api, a, new java.util.HashMap<String, Evidence>());
    }

    /**
     * As {@link #mapAlert(ZapApi, JsonValue)}, with the evidence cache of one
     * listing of alerts. One response commonly triggers several passive
     * alerts; with a shared cache those findings hold one request/response
     * pair instead of a copy each, which the project file then writes once
     * and a restored project holds once. The cache must not outlive its
     * listing: message ids belong to one engine process, and a restarted
     * engine reuses them for different messages.
     */
    public static Issue mapAlert(ZapApi api, JsonValue a, java.util.Map<String, Evidence> evidence) {
        // Always consolidates: a scan passes its own setting (see the overload below), and what is not a scan has none.
        return mapAlert(api, a, evidence, true);
    }

    /**
     * As {@link #mapAlert(ZapApi, JsonValue, java.util.Map)}, saying whether a passive finding, a site-wide condition found on many
     * addresses, is one issue for the host with the addresses gathered into it ({@code consolidatePassive}) or one issue for each
     * address, query string included. A finding that comes with an attack payload (told by that, not by which check raised it) is one
     * for each address and parameter whatever is said.
     */
    public static Issue mapAlert(ZapApi api, JsonValue a, java.util.Map<String, Evidence> evidence, boolean consolidatePassive) {
        return mapAlert(a, evidence, api == null ? null : api::message, consolidatePassive);
    }

    /** The engine's message records, so the mapping can be driven without an engine. */
    interface MessageSource { JsonValue message(String id) throws Exception; }

    static Issue mapAlert(JsonValue a, java.util.Map<String, Evidence> evidence, MessageSource messages) {
        return mapAlert(a, evidence, messages, true);
    }

    static Issue mapAlert(JsonValue a, java.util.Map<String, Evidence> evidence, MessageSource messages, boolean consolidatePassive) {
        String name = ZapApi.str(a, "name");
        if (name == null || name.isEmpty()) name = ZapApi.str(a, "alert");
        if (name == null || name.isEmpty()) return null;

        String url = ZapApi.str(a, "url");
        HttpService svc = (url != null) ? HttpService.parse(url) : null;
        if (svc == null) return null;

        Issue.Builder b = Issue.builder(name)
                .severity(severity(ZapApi.str(a, "risk")))
                .confidence(confidence(ZapApi.str(a, "confidence")))
                .service(svc)
                .path(pathOf(url))
                .param(nz(ZapApi.str(a, "param")))
                .detail(detail(a))
                .background(nz(ZapApi.str(a, "other")))
                .remediation(nz(ZapApi.str(a, "solution")))
                .references(nz(ZapApi.str(a, "reference")))
                .evidence(nz(ZapApi.str(a, "evidence")))
                .cwe(toInt(ZapApi.str(a, "cweid")))
                .wasc(toInt(ZapApi.str(a, "wascid")))
                .moduleId(toInt(ZapApi.str(a, "pluginId")))
                // An active-scan finding carries the payload the engine injected
                // ("attack"); it is a real injection point, so keep one per path
                // and parameter, each with its own proof. A passive finding has no
                // such payload: it is a site-wide condition (a missing header, a
                // cookie flag, a disclosed value), so keep one per host and gather
                // the affected paths into it, grouping a repeated
                // finding rather than listing it once per URL.
                .dedupe(!nz(ZapApi.str(a, "attack")).isEmpty() ? Issue.Dedupe.PARAM : consolidatePassive ? Issue.Dedupe.SITE : Issue.Dedupe.PATH);

        JsonValue tags = a.get("tags");
        if (tags != null && tags.isObject() && !tags.keys().isEmpty()) {
            b.tags(new ArrayList<>(tags.keys()));
        }

        if (messages != null) {
            String mid = ZapApi.str(a, "messageId");
            if (mid != null && !mid.isEmpty()) {
                try { attachMessage(b, mid, evidence, messages); } catch (Exception ignore) { }
            }
        }
        Issue made = b.build();
        made.setAttack(nz(ZapApi.str(a, "attack")));
        return made;
    }

    private static String detail(JsonValue a) {
        StringBuilder sb = new StringBuilder(nz(ZapApi.str(a, "description")));
        String attack = ZapApi.str(a, "attack");
        if (attack != null && !attack.isEmpty()) {
            sb.append("\n\nAttack: ").append(attack);
        }
        return sb.toString();
    }

    /** The request/response pair one engine message contributes as issue evidence. */
    static final class Evidence {
        final HttpMessage request;    // null when the engine holds no request
        final HttpMessage response;   // null when it holds no response
        Evidence(HttpMessage request, HttpMessage response) {
            this.request = request;
            this.response = response;
        }
    }

    private static void attachMessage(Issue.Builder b, String messageId,
            java.util.Map<String, Evidence> evidence, MessageSource messages) throws Exception {
        Evidence e = evidence.get(messageId);
        if (e == null) {
            JsonValue m = messages.message(messageId);
            if (m == null) return;   // nothing attached and nothing cached: a later alert retries
            e = buildEvidence(m);
            evidence.put(messageId, e);
        }
        if (e.request != null) b.request(e.request);
        if (e.response != null) b.response(e.response);
    }

    private static Evidence buildEvidence(JsonValue m) {
        return new Evidence(requestOf(m), responseOf(m));
    }

    /** An engine record's request as our message model, or null when it holds none. */
    private static HttpMessage requestOf(JsonValue m) {
        String h = osertsuite.proxy.EngineRelay.withoutOwnCredential(ZapApi.str(m, "requestHeader"));
        if (h == null || h.isEmpty()) return null;
        return new HttpMessage(Bytes.bytes(norm(toOriginForm(h)) + nz(ZapApi.str(m, "requestBody"))));
    }

    /** An engine record's response as our message model, or null when it holds none. */
    private static HttpMessage responseOf(JsonValue m) {
        String h = ZapApi.str(m, "responseHeader");
        if (h == null || h.isEmpty()) return null;
        return new HttpMessage(Bytes.bytes(norm(h) + nz(ZapApi.str(m, "responseBody"))));
    }

    // ------------------------------------------- live traffic record (logger)

    /**
     * Stream every new message the engine has recorded into our store, so the
     * logger holds a complete live record of everything the engine ran. Each
     * record is tagged by what the engine says made it: its crawlers' pages
     * become {@code crawl} entries and populate the site map; its scanner's
     * probes become {@code audit} entries and do not, to keep the site map to
     * real endpoints rather than every attack variant. Traffic the engine only
     * relayed for the proxy is left out, because the proxy has already recorded
     * it. The read position is shared across scans, so nothing is imported
     * twice. Batched so a flood of attack traffic cannot pull thousands of
     * messages in one call.
     *
     * @param phase the tool to count the batch against when a record carries
     *              no type, and the one whose entries count as this task's requests
     */
    private volatile java.util.List<String> gateSites = java.util.List.of();

    /** The servers of the requests an audit of chosen requests was given; null for a scan with a scope of its own. */
    private volatile java.util.Set<HttpService> chosen;

    /** Say which requests this audit was given: only records of their servers are taken as its own. */
    void chosenSites(java.util.List<Item> items) {
        java.util.Set<HttpService> own = new java.util.HashSet<>();
        for (Item i : items) own.add(i.service());
        chosen = own;
    }
    /** Whether a passive finding on many addresses is one issue for the host (the default), or one for each address; the scan's setting. */
    private volatile boolean consolidatePassive = true;
    private int waitingOn;

    /**
     * Say so when this scan is stopped by another scan's hold on the same
     * site, and again when it is let go. Without this it would only sit at
     * "Crawling" or "Auditing" and send nothing, with no word of why.
     */
    private void noteWaiting(ScanTask task) {
        Integer other = ScanGate.heldByOther(task.number, gateSites);
        int now = other == null ? 0 : other;
        if (now == waitingOn) return;
        waitingOn = now;
        if (now != 0) {
            task.setWaiting("Waiting for scan " + now);
            task.log("Waiting: scan " + now + " on the same site is paused or checking its session, which blocks all scan requests "
                    + "to the site. This scan continues when scan " + now + " is resumed or removed.");
        } else {
            task.setWaiting("");
            task.log("Scan requests to the site are no longer blocked: resuming");
        }
        ctx.taskChanged(task);
    }

    private void drain(String phase, boolean toSiteMap, ScanTask task) {
        drain(phase, toSiteMap, task, 0);
    }

    /** How long one pass of a polling loop takes in the engine's history before it goes back to its own checks. */
    static final long POLL_DRAIN_MS = 2000;

    /**
     * The same, giving up after {@code budgetMs} (0: none) so that a loop
     * polling a scan's status, its pause and its findings is not held while
     * several scans' traffic arrives faster than it is taken in. The rest is
     * taken at the loop's next pass, or by the last drain, which has no limit.
     */
    private void drain(String phase, boolean toSiteMap, ScanTask task, long budgetMs) {
        noteWaiting(task);
        phaseNow = phase;
        taskNow = task;
        // A polling pass that finds another scan reading leaves it to that scan, which offers this one
        // its records too; a last pass waits its turn, so the scan has everything before it ends.
        if (budgetMs > 0) { if (!history.reading.tryLock()) return; }
        else history.reading.lock();
        try {
            if (api.gateVersion() >= ZapApi.HISTORY_NEEDS_GATE) { drainAfter(budgetMs); return; }
            int total = api.numberOfMessages();
            while (history.cursor.get() < total) {
                int from = history.cursor.get();
                int want = Math.min(total - from, 500);
                java.util.List<JsonValue> batch = api.messages(from, want);
                if (batch.isEmpty()) break;
                offerRound(batch);
                history.cursor.addAndGet(batch.size());
            }
        } catch (Exception e) {
            // The scan itself already finished; this only imports the engine's
            // history into the Logger, so a failure degrades the log, not the
            // scan. Trace it so the history is not quietly incomplete.
            Debug.log("engine history import failed: " + e);
        } finally {
            history.reading.unlock();
        }
    }

    /** The phase this scan is in and the task its requests count to, as of its last pass; read by whichever scan offers it records. */
    private volatile String phaseNow = "crawl";
    private volatile ScanTask taskNow;

    /** Join the scans offered the engine's records, from now until the scan ends. */
    void reading(String phase, ScanTask task) {
        phaseNow = phase;
        taskNow = task;
        history.readers.addIfAbsent(this);
    }

    /**
     * Offer each record of a batch to every scan running, this one among them.
     * A record is kept once, as the first scan that claims it sees it, and
     * counted for each scan whose phase it is; one that no scan claims may be
     * kept by a crawl as a call its pages made to another site.
     */
    private void offerRound(java.util.List<JsonValue> batch) {
        java.util.List<ZapScanner> round = new java.util.ArrayList<>(history.readers);
        if (!round.contains(this)) round.add(this);
        int[] counted = new int[round.size()];
        for (JsonValue m : batch) {
            String reqH = ZapApi.str(m, "requestHeader");
            if (reqH == null || reqH.isEmpty()) continue;
            String target = requestTargetUrl(reqH);
            HttpService s = target != null ? HttpService.parse(target) : null;
            if (s == null) continue;
            HttpMessage req = requestOf(m);
            String type = ZapApi.str(m, "type");
            boolean kept = false, anyTool = false;
            for (int i = 0; i < round.size(); i++) {
                ZapScanner z = round.get(i);
                String phase = z.phaseNow;
                String tool = toolFor(type, phase);
                if (tool == null) continue;
                anyTool = true;
                if (!z.claims(s, req)) continue;
                if (!kept) { z.keep(m, s, req, tool, z.taskNow); kept = true; }
                if (tool.equals(phase)) counted[i]++;
            }
            if (kept || !anyTool) continue;
            for (ZapScanner z : round) if (z.scanScope != null && z.seenElsewhere(m, s, req)) break;
        }
        // Counted batch by batch, so each task's request count moves while a long backlog is taken in.
        for (int i = 0; i < round.size(); i++) {
            ScanTask t = round.get(i).taskNow;
            if (counted[i] > 0 && t != null) t.addRequests(counted[i]);
        }
    }

    private int unreadable;

    /**
     * The same import by way of OSERT Suite's add-on, which gives the requests
     * recorded since the last one taken and passes over any the engine cannot
     * read back. The cursor is then the number of the last record looked at,
     * not a count of records.
     */
    private void drainAfter(long budgetMs) throws Exception {
        long until = budgetMs > 0 ? System.nanoTime() + budgetMs * 1_000_000L : 0;
        while (true) {
            int from = history.cursor.get();
            ZapApi.History h = api.messagesAfter(from, 500);
            offerRound(h.messages());
            if (h.skipped() > 0) {
                unreadable += h.skipped();
                Debug.log("engine history: " + h.skipped() + " request(s) could not be read back and are not in the Logger (" + unreadable + " so far)");
            }
            if (h.next() <= from) break;
            history.cursor.set(h.next());
            if (!h.more()) break;
            if (until != 0 && System.nanoTime() - until > 0) break;
        }
    }

    /**
     * Which tool a record of the engine's history belongs to, from the record
     * type the engine stamps on it, or null for one that is not the engine's
     * own work. Proxied traffic is the proxy's, recorded there already.
     */
    static String toolFor(String type, String phase) {
        if (type == null || type.isEmpty()) return phase;
        return switch (type) {
            case "0" -> phase;                                               // the engine's own untyped fetches
            case "2", "9", "10", "15", "18", "19", "24", "25" -> "crawl";   // spiders, and the seed fetch
            case "3", "14" -> osertsuite.core.ProjectOptions.AUDIT_TOOL;       // active scanner
            default -> null;                                                 // proxied, hidden, internal
        };
    }

    /**
     * The source a scan's message is checked as by the custom scan checks, or null when it
     * is not checked: the engine's attack requests are not, they are not the application's own traffic.
     */
    static String checkSource(String tool, ScanTask task) {
        if (osertsuite.core.ProjectOptions.AUDIT_TOOL.equals(tool)) return null;
        return task == null ? "Scan" : "Scan " + task.number;
    }

    boolean importMessage(JsonValue m, String tool, boolean toSiteMap, ScanTask task) {
        String reqH = ZapApi.str(m, "requestHeader");
        if (reqH == null || reqH.isEmpty()) return false;
        String target = requestTargetUrl(reqH);
        HttpService s = (target != null) ? HttpService.parse(target) : null;
        if (s == null) return false;
        HttpMessage req = requestOf(m);
        if (!claims(s, req)) {
            if (scanScope != null) seenElsewhere(m, s, req);
            return false;
        }
        keep(m, s, req, tool, task);
        return true;
    }

    /** True when a request the engine recorded is this scan's. */
    private boolean claims(HttpService s, HttpMessage req) {
        if (scanScope != null) {
            // Nothing outside a scan's scope is attributed to it. The JavaScript crawl drives a real
            // browser, though, which loads each page's outside resources and calls the services its
            // scripts call: those are part of what the application talks to, and are kept for the
            // site map as things seen. The browser's own background requests are not.
            return scanScope.isInScope(s, req.path());
        }
        // An audit of chosen requests is of their servers and no other. The engine's record also holds what passes
        // through the proxy while the audit runs (the tester's own browser, and whatever that browser fetches for
        // itself), and none of that is the audit's.
        java.util.Set<HttpService> own = chosen;
        if (own != null && !own.contains(s)) return false;
        // It has no scope of its own beyond that: the project's, where one is set.
        return ctx.scope().isEmpty() || ctx.scope().isInScope(s, req.path());
    }

    /** Keep a record of this scan in the history, the site map for a crawl's, and hand it to the custom scan checks. */
    private void keep(JsonValue m, HttpService s, HttpMessage req, String tool, ScanTask task) {
        boolean toSiteMap = "crawl".equals(tool);
        LogEntry e = new LogEntry(tool, s, req);
        HttpMessage res = responseOf(m);
        if (res != null) e.setResponse(res);
        ctx.store().add(e);
        if (toSiteMap) ctx.siteMapChanged(e);
        String checkedAs = checkSource(tool, task);
        if (checkedAs != null) {
            // Custom checks may send requests for a scan's messages, but not once the scan is paused or has ended.
            ctx.scanChecks().submit(e, checkedAs, () -> task == null || task.state() == ScanTask.State.RUNNING);
        }
    }

    /** The sites outside the scan that a page of the scan was seen to call, and so may call others in turn. */
    private final java.util.Set<String> calledSites = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * True when a request to a site outside the scan was made on behalf of a
     * page of the scan: its Referer or Origin names one of the scan's sites,
     * or a site already known to be called by one (a script from one outside
     * site that loads from another). A request with neither is the browser's
     * own, such as an update check, and is nothing the application did.
     */
    static boolean calledByScan(String referer, String origin, java.util.function.Predicate<String> ofScan, java.util.Set<String> called) {
        for (String from : new String[] {referer, origin}) {
            if (from == null || from.isBlank()) continue;
            HttpService f = HttpService.parse(from.trim());
            if (f == null) continue;
            if (ofScan.test(f.url()) || called.contains(f.url())) return true;
        }
        return false;
    }

    /** True for the answer the engine gives in a site's place when the crawl's browser asks for something outside the scan. */
    static boolean refusedByEngine(HttpMessage res) {
        if (res.statusCode() != 403) return false;
        String body = res.bodyText();
        return body != null && body.contains("Out of AJAX Spider scope");
    }

    /** The kinds of content that say nothing a tester reads and only swell a project: kept as a line, without the body. */
    private static final java.util.regex.Pattern BULK = java.util.regex.Pattern.compile("(?i)^(image|font|video|audio)/.*");

    /**
     * Keep, for the site map, a request the crawl's browser made to a site
     * outside the scan. It is listed as seen, under its own host, and is never
     * tested: the audit is bound to the scan's scope.
     */
    private static final Object AUDIT_SETUP_LOCK = new Object();
    private static final java.util.concurrent.locks.ReentrantLock AJAX_TURN = new java.util.concurrent.locks.ReentrantLock(true);

    /** True when the record was a call this scan's pages made to another site, and so taken here. */
    private boolean seenElsewhere(JsonValue m, HttpService s, HttpMessage req) {
        try {
            if (!"crawl".equals(toolFor(ZapApi.str(m, "type"), "crawl"))) return false;
            final osertsuite.core.Scope scope = scanScope;
            if (!calledByScan(req.header("Referer"), req.header("Origin"), site -> {
                    HttpService f = HttpService.parse(site);
                    return f != null && scope.isInScope(f, "/");
                }, calledSites)) return false;
            calledSites.add(s.url());
            LogEntry e = new LogEntry("crawl", s, req);
            HttpMessage res = responseOf(m);
            // The engine keeps the crawl's browser inside the scan: a call to another site is answered by
            // the engine itself with a refusal and never leaves this machine. That answer is not the
            // site's, so the call is listed as seen and not requested.
            if (res == null || refusedByEngine(res)) {
                ctx.siteMapSeen(e);
                // What the page itself asked for (a script, a style, data from an API) is fetched once,
                // as the page would have fetched it. A link the crawl followed out of the scan is not.
                if (isResourceCall(req) && calledByScan(req.header("Referer"), req.header("Origin"), site -> {
                        HttpService f = HttpService.parse(site);
                        return f != null && scope.isInScope(f, "/");
                    }, java.util.Set.of())) fetchOnce(s, req, e);   // asked for by a page of the scan itself, not by an outside page
                return true;
            }
            if (res != null) {
                String type = res.header("Content-Type");
                if (type == null || !BULK.matcher(type.trim()).matches()) e.setResponse(res);
            }
            ctx.store().add(e);
            ctx.siteMapChanged(e);
            return true;
        } catch (RuntimeException ignored) {
            // A record that will not parse is not worth losing the import for.
            return false;
        }
    }

    /**
     * True for a request a page makes on its own account: a script, a style,
     * an image, or data it calls for. False for a navigation, which is the
     * browser going to another page: the browser marks those, and asks for
     * a document.
     */
    static boolean isResourceCall(HttpMessage req) {
        if (req == null) return false;
        String mode = req.header("Sec-Fetch-Mode"), dest = req.header("Sec-Fetch-Dest");
        if (mode != null && mode.trim().equalsIgnoreCase("navigate")) return false;
        if (dest != null && (dest.trim().equalsIgnoreCase("document") || dest.trim().toLowerCase(java.util.Locale.ROOT).contains("frame"))) return false;
        if (req.header("Upgrade-Insecure-Requests") != null) return false;
        String accept = req.header("Accept");
        if (accept != null && accept.trim().toLowerCase(java.util.Locale.ROOT).startsWith("text/html")) return false;
        String method = req.method();
        // Only what reads: a page's call that changes something on another party's server is not repeated.
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method);
    }

    private final java.util.Set<String> fetchedElsewhere = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int FETCH_ELSEWHERE_CAP = 300;

    /** Fetch one outside resource a page asked for, once in this scan, and list it as requested. */
    private void fetchOnce(HttpService s, HttpMessage req, LogEntry seen) {
        if (fetchedElsewhere.size() >= FETCH_ELSEWHERE_CAP) return;
        if (!fetchedElsewhere.add(req.method() + " " + s.url() + seen.pathAndQuery())) return;
        Thread t = new Thread(() -> {
            try {
                osertsuite.core.HttpClient.Options opt = new osertsuite.core.HttpClient.Options();
                osertsuite.core.HttpClient.Result r = new osertsuite.core.HttpClient().send(s, req.copy(), opt);
                if (r == null || r.response == null) return;
                LogEntry e = new LogEntry("crawl", s, req);
                String type = r.response.header("Content-Type");
                if (type == null || !BULK.matcher(type.trim()).matches()) e.setResponse(r.response);
                ctx.store().add(e);
                ctx.siteMapChanged(e);
            } catch (RuntimeException ignored) {
                // The other site did not answer: it stays listed as seen.
            }
        }, "osertsuite-fetch-elsewhere");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Rewrite a request header's start line from ZAP's absolute (proxy) form,
     * {@code POST http://host/path?q HTTP/1.1}, to the origin form the rest of the
     * tool uses, {@code POST /path?q HTTP/1.1}. Without this, "copy URL" and other
     * path logic would see an already-absolute target and double the host.
     */
    private static String toOriginForm(String requestHeader) {
        int nl = requestHeader.indexOf('\n');
        if (nl < 0) return requestHeader;
        String rawStart = requestHeader.substring(0, nl);     // may end with '\r'
        String rest = requestHeader.substring(nl + 1);
        boolean cr = rawStart.endsWith("\r");
        String start = cr ? rawStart.substring(0, rawStart.length() - 1) : rawStart;
        String[] parts = start.split(" ", 3);                 // METHOD TARGET VERSION
        if (parts.length == 3
                && (parts[1].startsWith("http://") || parts[1].startsWith("https://"))) {
            try {
                java.net.URI u = java.net.URI.create(parts[1]);
                String pq = (u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath())
                        + (u.getRawQuery() != null ? "?" + u.getRawQuery() : "");
                start = parts[0] + " " + pq + " " + parts[2];
            } catch (Exception ignore) { /* leave as-is */ }
        }
        return start + (cr ? "\r" : "") + "\n" + rest;
    }

    /** The absolute URL from a request header's start line (ZAP uses proxy form). */
    private static String requestTargetUrl(String requestHeader) {
        int nl = requestHeader.indexOf('\n');
        String start = (nl < 0) ? requestHeader : requestHeader.substring(0, nl);
        String[] parts = start.trim().split("\\s+");
        if (parts.length < 2) return null;
        String target = parts[1];
        return target.startsWith("http://") || target.startsWith("https://") ? target : null;
    }

    // --------------------------------------------------------------- helpers

    private static Issue.Severity severity(String risk) {
        if (risk == null) return Issue.Severity.INFORMATION;
        return switch (risk.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "high" -> Issue.Severity.HIGH;
            case "medium" -> Issue.Severity.MEDIUM;
            case "low" -> Issue.Severity.LOW;
            default -> Issue.Severity.INFORMATION;     // "Informational"
        };
    }

    private static Issue.Confidence confidence(String c) {
        if (c == null) return Issue.Confidence.TENTATIVE;
        return switch (c.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "high", "confirmed", "user confirmed" -> Issue.Confidence.CERTAIN;
            case "medium" -> Issue.Confidence.FIRM;
            default -> Issue.Confidence.TENTATIVE;     // "Low", "False Positive"
        };
    }

    private static String pathOf(String url) {
        try {
            java.net.URI u = java.net.URI.create(url);
            String p = u.getRawPath();
            if (p == null || p.isEmpty()) p = "/";
            if (u.getRawQuery() != null) p += "?" + u.getRawQuery();
            return p;
        } catch (Exception e) {
            return "/";
        }
    }

    private static int toInt(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return -1; }
    }

    private static String nz(String s) { return (s == null) ? "" : s; }

    /** Normalise a header block to end in a single blank line before the body. */
    private static String norm(String header) {
        return header.replaceAll("\\r?\\n+$", "") + "\r\n\r\n";
    }

    // ----------------------------------------------------------- diagnostics

    /**
     * Standalone check: attach to a running ZAP daemon and print how its alerts
     * for a base URL map into OSERT Suite issues. Not part of the app; run with
     *   java -cp build osertsuite.engine.ZapScanner http://127.0.0.1:8090 "" http://host/
     */
    public static void main(String[] args) throws Exception {
        String base = args.length > 0 ? args[0] : "http://127.0.0.1:8090";
        String key = args.length > 1 ? args[1] : "";
        String baseurl = args.length > 2 ? args[2] : "http://testaspnet.vulnweb.com/";
        ZapApi api = new ZapApi(base, key);
        System.out.println("engine version: " + api.version());
        List<JsonValue> alerts = api.alerts(baseurl, 0, 100000);
        System.out.println("raw alerts: " + alerts.size());
        java.util.Map<String, int[]> bySev = new java.util.TreeMap<>();
        java.util.Map<String, Evidence> evidence = new java.util.HashMap<>();
        Issue sample = null;
        int mapped = 0;
        for (JsonValue a : alerts) {
            Issue is = mapAlert(api, a, evidence);
            if (is == null) continue;
            mapped++;
            bySev.computeIfAbsent(is.severity().label(), k -> new int[1])[0]++;
            if (sample == null && is.severity() == Issue.Severity.HIGH) sample = is;
        }
        System.out.println("mapped issues: " + mapped);
        bySev.forEach((s, c) -> System.out.println("  " + s + ": " + c[0]));
        if (sample == null && mapped > 0) {
            // fall back to any issue for the sample
            for (JsonValue a : alerts) { Issue is = mapAlert(api, a); if (is != null) { sample = is; break; } }
        }
        if (sample != null) {
            System.out.println("\nsample mapped issue:");
            System.out.println("  title      : " + sample.title());
            System.out.println("  severity   : " + sample.severity().label() + "  confidence: " + sample.confidence().label());
            System.out.println("  host/path  : " + sample.host() + sample.path());
            System.out.println("  param      : " + sample.param());
            System.out.println("  cwe/wasc   : " + sample.cwe() + " / " + sample.wasc() + "  module: " + sample.moduleId());
            System.out.println("  evidence   : " + trunc(sample.evidence(), 80));
            System.out.println("  request?   : " + (sample.request() != null));
            System.out.println("  response?  : " + (sample.response() != null));
            System.out.println("  detail     : " + trunc(sample.detail(), 120));
        }
    }

    private static String trunc(String s, int n) {
        if (s == null) return "";
        s = s.replaceAll("\\s+", " ");
        return s.length() > n ? s.substring(0, n) + "..." : s;
    }
}
