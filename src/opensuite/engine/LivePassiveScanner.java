package opensuite.engine;

import opensuite.core.Debug;
import opensuite.core.HttpService;
import opensuite.core.Issue;
import opensuite.core.SuiteContext;
import opensuite.core.UpstreamProxy;
import opensuite.spider.Cdp.JsonValue;

import java.net.URI;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Live passive scanning of proxy traffic. When enabled, in-scope
 * requests are routed through the ZAP engine's own proxy, which passively scans
 * everything that flows through it; a background poller turns ZAP's alerts into
 * Open Suite issues. Routing is fail-safe: if the engine is not reachable the proxy
 * falls back to a direct connection, so browsing is never broken.
 */
public final class LivePassiveScanner {

    /** The source every finding the live poller raises carries. */
    public static final String SOURCE = "Live audit";

    private final SuiteContext ctx;
    private volatile boolean enabled;
    private volatile java.util.function.Supplier<ZapApi> engineApi;   // asked each poll: a restarted engine has a new one
    private volatile UpstreamProxy zapProxy;
    /** Whether the engine has the SOCKS proxy setting as it stands; a test gives its own. */
    volatile java.util.function.BooleanSupplier followsSocks = () -> true;
    private volatile Thread poller;
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    public LivePassiveScanner(SuiteContext ctx) { this.ctx = ctx; }

    public boolean isEnabled() { return enabled; }

    /** The upstream to route a request through, or null for a direct connection. */
    public UpstreamProxy routeFor(HttpService svc) {
        if (!enabled || svc == null) return null;
        UpstreamProxy p = zapProxy;
        if (p == null) return null;
        // Settings > Network > Connections > SOCKS proxy: the engine sends on through it as well. Until
        // the engine has the setting, and for a host the setting leaves out, the request goes straight
        // from the proxy, which follows the setting itself.
        if (!followsSocks.getAsBoolean()) return null;
        if (opensuite.core.NetworkConfig.socksProxy() != null && opensuite.core.NetworkConfig.socksFor(svc.host()) == null) return null;
        try {
            if (!ctx.scope().isEmpty() && !ctx.scope().isInScope(svc, "/")) return null;
        } catch (Exception ignored) {}
        return p;
    }

    /** Turn live passive scanning on or off. Starts the engine lazily on first enable. */
    public synchronized void setEnabled(boolean on) {
        enabled = on;
        // The custom scan checks read the proxy's traffic themselves, so they do not wait for the engine
        // and are not turned off when it cannot start.
        ctx.scanChecks().live(on);
        if (on && zapProxy == null) startEngine();
        // Turned on again once the engine is up: the poller the last turn-off
        // stopped is started afresh. Without this a paused and resumed Live
        // audit went on routing traffic through the engine but never read its
        // alerts again, so it raised no finding for the rest of the session.
        else if (on) startPoller();
        // Disabling stops the poller: without this it kept polling all engine
        // alerts every 3 s for the rest of the session, whether live scanning
        // was on or not.
        if (!on) stopPoller();
    }

    private void stopPoller() {
        Thread p = poller;
        poller = null;
        if (p != null) p.interrupt();
    }

    private void startEngine() {
        Thread t = new Thread(() -> {
            ZapEngine ze = ZapEngine.shared();
            if (ze == null || !ze.available()) {
                ctx.alert("scanner", "Live passive scanning requires the scan engine (run ./fetch-zap.sh); custom scan checks still run");
                enabled = false;
                return;
            }
            try {
                ze.start();
                URI u = URI.create(ze.base());   // http://127.0.0.1:<port>
                UpstreamProxy p = new UpstreamProxy();
                p.type = UpstreamProxy.Type.HTTP;
                p.host = u.getHost();
                p.port = u.getPort();
                followsSocks = ze::followsSocks;
                attach(ze::api, p);
                ctx.alert("scanner", "Live passive scanning is active (traffic routed through the engine)");
            } catch (Exception e) {
                ctx.alert("scanner", "Could not start live passive scanning: " + e.getMessage() + "; custom scan checks still run");
                enabled = false;
            }
        }, "live-passive-start");
        t.setDaemon(true);
        t.start();
    }

    /** How long the poller waits between looks at the engine's alerts. */
    long everyMs = 3000;

    /** The engine is up: route through its proxy and read its alerts. Separate from the start so a test can give an engine of its own. */
    synchronized void attach(java.util.function.Supplier<ZapApi> api, UpstreamProxy proxy) {
        engineApi = api;
        zapProxy = proxy;
        // Not while the audit is off: that poller would end at once, and a turn-on in that instant would find it still alive.
        if (enabled) startPoller();
    }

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
                java.util.function.Supplier<ZapApi> source = engineApi;
                ZapApi api = source == null ? null : source.get();
                if (api == null) continue;
                try {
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
                } catch (Exception e) {
                    // A dead or restarting engine must not kill the poller, but
                    // the failure is traced rather than dropped: with the loop
                    // running every 3 s, a permanently failing poll is the only
                    // sign the live audit quietly stopped finding anything.
                    Debug.log("live passive scan poll failed: " + e);
                }
            }
        }, "live-passive-poll");
        poller.setDaemon(true);
        poller.start();
    }
}
