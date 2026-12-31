package osertsuite.engine;

import osertsuite.core.Debug;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.core.SuiteContext;
import osertsuite.core.JsonValue;

import java.util.ArrayDeque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Live passive scanning of proxy traffic. The proxy sends its traffic itself, so everything the user set for the network holds
 * for it, and hands this a copy of each in-scope exchange. The copies are passed on to the engine, which records them and checks
 * them passively as it would traffic through its own proxy, and a background poller turns the engine's alerts into OSERT Suite
 * issues. Neither the engine nor the copies change where the user's traffic goes or what it carries; the proxy only waits, and
 * not for long, while more copies are waiting for the engine than may be kept.
 */
public final class LivePassiveScanner {

    /** The source every finding the live poller raises carries. */
    public static final String SOURCE = "Live audit";

    /** The most the copies waiting for the engine may come to, in bytes; past it the proxy waits for room. */
    static final long WAITING_BYTES = 64L * 1024 * 1024;

    /** How long the proxy waits for room before it lets a copy go, and the most the copies may come to; a test gives its own. */
    long roomMs = 30_000, waitingLimit = WAITING_BYTES;

    private final SuiteContext ctx;
    private volatile boolean enabled;
    private volatile java.util.function.Supplier<ZapApi> engineApi;   // asked each time: a restarted engine has a new one
    private volatile Thread poller, sender;
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    /** One exchange as it went over the wire, waiting to be handed to the engine. */
    private record Copy(String url, byte[] request, byte[] response, long sent, long took) {
        long size() { return (long) request.length + response.length; }
    }

    /** The copies not yet handed over, oldest first; and the bytes they and the one being handed over come to. Guarded by itself. */
    private final ArrayDeque<Copy> waiting = new ArrayDeque<>();
    private long waitingBytes, sendingBytes;

    public LivePassiveScanner(SuiteContext ctx) { this.ctx = ctx; }

    public boolean isEnabled() { return enabled; }

    /**
     * Whether an exchange with this service is copied to the engine: the audit is on and the host is in scope (or nothing is).
     * While the engine is still starting the copies wait for it, so the traffic of the first moments is audited too.
     */
    public boolean wants(HttpService svc) {
        if (!enabled || svc == null) return false;
        try {
            if (!ctx.scope().isEmpty() && !ctx.scope().isInScope(svc, "/")) return false;
        } catch (Exception ignored) {}
        return true;
    }

    /**
     * A copy of one exchange the proxy made, for the passive checks: the request as it was sent and the response as it came
     * back. Returns at once, unless more copies are waiting for the engine than may be kept: then it waits for room, and lets
     * this one go if none comes in time. Never throws.
     */
    public void offer(HttpService svc, HttpMessage request, HttpMessage response, long sentMillis, long tookMillis) {
        try {
            if (request == null || response == null || !wants(svc)) return;
            String target = request.requestTarget();
            String url = target.startsWith("http://") || target.startsWith("https://") ? target : svc.url() + target;
            Copy c = new Copy(url, request.raw(), response.raw(), sentMillis > 0 ? sentMillis : System.currentTimeMillis(), Math.max(0, tookMillis));
            synchronized (waiting) {
                long until = System.currentTimeMillis() + roomMs;
                while (waitingBytes + sendingBytes > 0 && waitingBytes + sendingBytes + c.size() > waitingLimit) {
                    long left = until - System.currentTimeMillis();
                    // While the engine is starting nothing makes room, so the proxy is not held for it: the copy is let go at once.
                    if (left <= 0 || !enabled || engineApi == null) { Debug.log("live audit: the engine is behind; a copy of " + url + " was let go"); return; }
                    waiting.wait(left);
                }
                waiting.addLast(c);
                waitingBytes += c.size();
                waiting.notifyAll();
            }
            startSender();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            Debug.log("live audit: a copy could not be taken: " + e);
        }
    }

    /** Turn live passive scanning on or off. Starts the engine lazily on first enable. */
    public synchronized void setEnabled(boolean on) {
        enabled = on;
        // The custom scan checks read the proxy's traffic themselves, so they do not wait for the engine
        // and are not turned off when it cannot start.
        ctx.scanChecks().live(on);
        if (on && engineApi == null) engineStarter.run();
        // Turned on again once the engine is up: the poller the last turn-off
        // stopped is started afresh. Without this a paused and resumed Live
        // audit went on handing the engine traffic but never read its
        // alerts again, so it raised no finding for the rest of the session.
        else if (on) { startPoller(); startSender(); }
        // Disabling stops the poller: without this it kept polling all engine
        // alerts every 3 s for the rest of the session, whether live scanning
        // was on or not. The copies still waiting are let go with it.
        if (!on) { stopPoller(); stopSender(); }
    }

    private void stopPoller() {
        Thread p = poller;
        poller = null;
        if (p != null) p.interrupt();
    }

    private void stopSender() {
        Thread s = sender;
        sender = null;
        if (s != null) s.interrupt();
        synchronized (waiting) {
            waiting.clear();
            waitingBytes = 0;
            waiting.notifyAll();
        }
    }

    /** Starts the engine when the audit is first turned on; a test gives one that does nothing, to hold the engine back. */
    Runnable engineStarter = this::startEngine;

    /** The engine cannot be had: the copies kept for it are let go. */
    private void noEngine() {
        enabled = false;
        synchronized (waiting) {
            waiting.clear();
            waitingBytes = 0;
            waiting.notifyAll();
        }
    }

    private void startEngine() {
        Thread t = new Thread(() -> {
            ZapEngine ze = ZapEngine.shared();
            if (ze == null || !ze.available()) {
                ctx.alert("scanner", "Live passive scanning requires the scan engine (run ./fetch-zap.sh); custom scan checks still run");
                noEngine();
                return;
            }
            try {
                ze.start();
                attach(ze::api);
                ctx.alert("scanner", "Live passive scanning is active (the engine checks a copy of the proxy's traffic)");
            } catch (Exception e) {
                ctx.alert("scanner", "Could not start live passive scanning: " + e.getMessage() + "; custom scan checks still run");
                noEngine();
            }
        }, "live-passive-start");
        t.setDaemon(true);
        t.start();
    }

    /** How long the poller waits between looks at the engine's alerts. */
    long everyMs = 3000;

    /** The engine is up: hand it copies and read its alerts. Separate from the start so a test can give an engine of its own. */
    synchronized void attach(java.util.function.Supplier<ZapApi> api) {
        engineApi = api;
        // Not while the audit is off: those threads would end at once, and a turn-on in that instant would find them still alive.
        if (enabled) { startPoller(); startSender(); }
    }

    /** Hands the waiting copies to the engine, one at a time, oldest first. */
    private synchronized void startSender() {
        if (!enabled || engineApi == null || (sender != null && sender.isAlive())) return;
        sender = new Thread(() -> {
            ZapApi able = null;   // the engine last found able to take copies
            ZapApi told = null;   // the engine the user was last told cannot
            while (enabled && sender == Thread.currentThread()) {
                Copy c;
                synchronized (waiting) {
                    if (waiting.isEmpty()) {
                        try { waiting.wait(1000); } catch (InterruptedException e) { return; }
                        continue;
                    }
                    c = waiting.pollFirst();
                    waitingBytes -= c.size();
                    sendingBytes = c.size();
                }
                try {
                    java.util.function.Supplier<ZapApi> source = engineApi;
                    ZapApi api = source == null ? null : source.get();
                    if (api == null) continue;
                    if (api != able) {
                        int v = api.gateVersion();
                        if (v > 0 && v < ZapApi.RECORD_NEEDS_GATE) {
                            if (told != api) {
                                told = api;
                                ctx.alert("scanner", "Live passive scanning needs the engine's OSERT Suite add-on version " + ZapApi.RECORD_NEEDS_GATE
                                        + " or later, and this engine has version " + v + "; custom scan checks still run");
                            }
                            continue;
                        }
                        if (v > 0) able = api;
                    }
                    api.record(c.url(), c.request(), c.response(), c.sent(), c.took());
                } catch (Exception e) {
                    // A dead or restarting engine must not end the copies; the failure is traced rather than dropped.
                    Debug.log("live audit: the engine did not take a copy of " + c.url() + ": " + e);
                } finally {
                    synchronized (waiting) {
                        sendingBytes = 0;
                        waiting.notifyAll();
                    }
                }
            }
        }, "live-passive-copies");
        sender.setDaemon(true);
        sender.start();
    }

    private volatile boolean errorTold;   // the user was told once that an error hit the poller
    private AlertFeed feed;     // read by the poller only
    private ZapApi feedOf;

    private synchronized void startPoller() {
        // One that has ended (it stops when the audit is off) is replaced, not taken for one still running.
        if (poller != null && poller.isAlive()) return;
        poller = new Thread(() -> {
            // Only the latest poller goes on: one stopped while it waited on the
            // engine, and replaced since, ends instead of reading beside the new one.
            while (enabled && poller == Thread.currentThread()) {
                try { Thread.sleep(everyMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                try {
                    java.util.function.Supplier<ZapApi> source = engineApi;
                    ZapApi api = source == null ? null : source.get();
                    if (api == null) continue;
                    // One cache per poll: findings the engine raised on one
                    // message share its evidence, and the cache never outlives
                    // the listing it was built from.
                    java.util.Map<String, ZapScanner.Evidence> evidence = new java.util.HashMap<>();
                    // Only the alerts raised since the last look are read: see AlertFeed.
                    // A new engine numbers its alerts from the start again.
                    if (feed == null || feedOf != api) { feed = new AlertFeed(api, ""); feedOf = api; seen.clear(); }
                    do {
                        for (JsonValue a : feed.next()) {
                            String id = ZapApi.str(a, "id");
                            if (id != null && !seen.add(id)) continue;   // already mapped
                            Issue is = ZapScanner.mapAlert(api, a, evidence);
                            if (is != null) { is.setSource(SOURCE); ctx.addIssue(is); }
                        }
                    } while (feed.more() && enabled);
                } catch (Throwable e) {
                    // A dead or restarting engine must not kill the poller, but
                    // the failure is traced rather than dropped: with the loop
                    // running every 3 s, a permanently failing poll is the only
                    // sign the live audit quietly stopped finding anything.
                    // An Error (out of memory reading a very large alert) is caught too: the thread
                    // ending would stop the live audit for the rest of the session with nothing said.
                    // The user is told once; the next look starts from what the engine still holds.
                    Debug.log("live passive scan poll failed: " + e);
                    if (e instanceof Error && !errorTold) {
                        errorTold = true;
                        ctx.alert("scanner", "Live passive scanning ran out of memory (or hit a system error) reading the engine's findings: "
                                + e + ". It carries on, but some findings may be missing.");
                    }
                }
            }
        }, "live-passive-poll");
        poller.setDaemon(true);
        poller.start();
    }
}
