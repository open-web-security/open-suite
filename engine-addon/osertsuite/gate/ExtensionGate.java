package osertsuite.gate;

import org.parosproxy.paros.control.Control;
import org.parosproxy.paros.core.scanner.HostProcess;
import org.parosproxy.paros.extension.ExtensionAdaptor;
import org.parosproxy.paros.extension.ExtensionHook;
import org.parosproxy.paros.network.HttpMessage;
import org.parosproxy.paros.network.HttpSender;
import org.zaproxy.zap.extension.ascan.ActiveScan;
import org.zaproxy.zap.extension.ascan.ExtensionActiveScan;
import org.zaproxy.zap.extension.script.ScriptVars;
import org.zaproxy.zap.network.HttpSenderListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

/**
 * Holds a scan's requests while OSERT Suite says so, and puts the scan's
 * session on the requests it lets through.
 *
 * <p><b>The hold.</b> The engine's own pause is soft: tests already under way
 * go on sending. This is a hard stop. OSERT Suite sets a variable naming the
 * sites to hold, the engine scans the hold is for, and a time to hold them
 * until; each request one of those scans is about to send to one of those
 * sites waits here until the variable is cleared or its time passes. Open
 * Suite keeps moving the time forward while it wants the hold, so a hold
 * cannot outlive OSERT Suite by more than a few seconds. A hold that names no
 * scan holds every scan of the site, as the first version of this add-on did.
 *
 * <p><b>The session.</b> OSERT Suite sets a second variable holding the
 * session's headers and cookies for a scan's sites. A crawler's request is
 * given them outright. An auditor's request is given them unless the check
 * that built the request has changed that very header or cookie: a test of
 * the session cookie has to reach the application as the test wrote it, and
 * putting the real session back over it would leave nothing tested. A value
 * counts as changed when it is neither the session's value now nor one the
 * session had earlier in the scan.
 *
 * <p><b>The rules.</b> A new audit is given a listener ({@link RuleWatch})
 * as its first request passes here, so OSERT Suite can be told which rules
 * have been started on which addresses.
 *
 * <p>The hold comes first, so a request that waited goes out with the session
 * as it is when it is let go: after a new login, the new one. Logins, manual
 * requests and proxied browsing are never touched, except that the sender a
 * browser login goes through is told to keep no cookies of its own.
 */
public class ExtensionGate extends ExtensionAdaptor implements HttpSenderListener {

    /** A hold is a variable with this prefix; its value is "untilMillis token token ...". */
    public static final String PREFIX = "osertsuite.hold.";
    /** A session is a variable with this prefix; its value is one rule to a line. */
    public static final String SESSION = "osertsuite.sess.";

    public ExtensionGate() {
        super("ExtensionOSERTSuiteGate");
    }

    @Override
    public void hook(ExtensionHook hook) {
        super.hook(hook);
        hook.addHttpSenderListener(this);
        hook.addApiImplementor(new GateApi());
    }

    /** The limits on the insertion points an audit uses; asked for through {@link GateApi}. */
    static final PointPolicy POINTS = new PointPolicy();

    @Override
    public void postInit() {
        super.postInit();
        PointLimiter.install(POINTS);
        ParamNames.register();
        NestedPoints.register();
        Relocated.register();
    }

    @Override
    public void unload() {
        PointLimiter.uninstall();
        ParamNames.unregister();
        NestedPoints.unregister();
        Relocated.unregister();
        super.unload();
    }

    @Override public boolean canUnload() { return true; }
    @Override public String getAuthor() { return "OSERT Suite"; }
    @Override public String getDescription() { return "Holds scanner requests while a scan's session is being restored or the scan is paused, applies the scan's session, reports which rules an audit has run on which addresses, and takes in copies of OSERT Suite's proxy traffic for the passive checks."; }
    @Override public String getUIName() { return "OSERT Suite gate"; }

    /** Before the header rules (order 0), so a typed header of the same name still has the last word, as it had. */
    @Override public int getListenerOrder() { return -100; }

    @Override
    public void onHttpRequestSend(HttpMessage msg, int initiator, HttpSender sender) {
        if (initiator == HttpSender.AUTHENTICATION_HELPER_INITIATOR) { browserKeepsCookies(sender); return; }
        if (initiator != HttpSender.ACTIVE_SCANNER_INITIATOR && initiator != HttpSender.SPIDER_INITIATOR
                && initiator != HttpSender.AJAX_SPIDER_INITIATOR) return;
        // An audit probes the site before its first rule runs: its first request is in time to start listening to it.
        if (initiator == HttpSender.ACTIVE_SCANNER_INITIATOR) RuleWatch.watchNew();
        String site, url;
        try {
            org.apache.commons.httpclient.URI u = msg.getRequestHeader().getURI();
            int port = u.getPort();
            if (port < 0) port = "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
            site = u.getHost().toLowerCase(java.util.Locale.ROOT) + ":" + port;
            url = u.toString();
        } catch (Exception e) {
            return;
        }
        try {
            while (held(site, ScriptVars.getGlobalVars(), System.currentTimeMillis(), initiator, sender, Thread.currentThread().getName()))
                Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            applySessions(msg, url, initiator == HttpSender.ACTIVE_SCANNER_INITIATOR, ScriptVars.getGlobalVars());
        } catch (RuntimeException e) {
            // A request is never lost to a fault here: it goes out as it was.
        }
        if (initiator == HttpSender.ACTIVE_SCANNER_INITIATOR) POINTS.failures().sent(msg);
        if (initiator != HttpSender.AJAX_SPIDER_INITIATOR)
            OUTCOMES.sent(outcomeKey(initiator, site), msg, retryable(msg, url), System.nanoTime(), allowedNanos());
    }

    @Override
    public void onHttpResponseReceive(HttpMessage msg, int initiator, HttpSender sender) {
        if (initiator == HttpSender.ACTIVE_SCANNER_INITIATOR) POINTS.failures().answered(msg);
        if (initiator == HttpSender.ACTIVE_SCANNER_INITIATOR || initiator == HttpSender.SPIDER_INITIATOR) OUTCOMES.answered(msg);
    }

    /** How long past the engine's own timeout an answer is waited for before it counts as failed: the engine reads a body after its timeout has been met. */
    static final long GRACE_NANOS = 2_000_000_000L;

    /** How long a request sent now may take: the engine's timeout and a grace, or zero when the engine has no timeout. */
    static long allowedNanos() {
        int secs = org.parosproxy.paros.model.Model.getSingleton().getOptionsParam().getConnectionParam().getTimeoutInSecs();
        return secs <= 0 ? 0 : secs * 1_000_000_000L + GRACE_NANOS;
    }

    /** The address to ask for again if this request fails: that of a plain GET, which asking again repeats; null for any other request. */
    static String retryable(HttpMessage msg, String url) {
        return "GET".equalsIgnoreCase(msg.getRequestHeader().getMethod()) ? url : null;
    }

    /** How the crawl's and the audit's requests have fared, by {@link #outcomeKey}; asked for by {@link GateApi}. */
    static final Outcomes OUTCOMES = new Outcomes();

    /** The key a request is counted under: what sent it, "crawl" or "audit", and the site as host:port. */
    static String outcomeKey(int initiator, String site) {
        return (initiator == HttpSender.ACTIVE_SCANNER_INITIATOR ? "audit " : "crawl ") + site;
    }

    /** The login senders already told to keep no cookies. */
    private static final java.util.Set<HttpSender> NO_COOKIES = java.util.Collections.synchronizedSet(
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    /**
     * A browser login's requests reach the site through one sender that the engine's login add-on keeps for every
     * login. Left to keep cookies, it remembers what each login was sent and puts it on the next login's requests to
     * the same host name, whatever the port, so one application's session reaches another's login page. The browser
     * keeps its own cookies for the login it is doing, so the sender is told to keep none. The first request of the
     * first login comes here before the sender has kept anything.
     */
    static void browserKeepsCookies(HttpSender sender) {
        if (sender == null || !NO_COOKIES.add(sender)) return;
        try { sender.setUseCookies(false); } catch (RuntimeException e) { NO_COOKIES.remove(sender); }
    }

    // ------------------------------------------------------------- the hold

    /** Whether any hold that has not run out names this site and, where it names scans, the scan sending this request. */
    private static boolean held(String site, Map<String, String> vars, long now, int initiator, HttpSender sender, String thread) {
        for (Map.Entry<String, String> v : vars.entrySet()) {
            if (!v.getKey().startsWith(PREFIX) || v.getValue() == null) continue;
            String[] parts = v.getValue().trim().split("\\s+");
            if (!GateRules.holds(parts, site, now)) continue;
            List<String> scans = GateRules.scansOf(parts);
            if (scans.isEmpty()) return true;   // a hold on the site, whoever is scanning it
            for (String scan : scans) if (isScan(scan, initiator, sender, thread)) return true;
        }
        return false;
    }

    private static boolean isScan(String scan, int initiator, HttpSender sender, String thread) {
        if (scan.equals("J")) return initiator == HttpSender.AJAX_SPIDER_INITIATOR;
        if (scan.startsWith("S")) return initiator == HttpSender.SPIDER_INITIATOR && GateRules.crawlThread(thread, scan.substring(1));
        if (scan.startsWith("A")) return initiator == HttpSender.ACTIVE_SCANNER_INITIATOR && auditSender(scan.substring(1), sender);
        return false;
    }

    /** An audit sends through senders of its own, one for each host it is auditing. */
    private static boolean auditSender(String id, HttpSender sender) {
        try {
            ExtensionActiveScan ext = Control.getSingleton().getExtensionLoader().getExtension(ExtensionActiveScan.class);
            ActiveScan scan = ext == null ? null : ext.getScan(Integer.parseInt(id));
            if (scan == null) return false;
            for (HostProcess hp : scan.getHostProcesses()) if (hp.getHttpSender() == sender) return true;
            return false;
        } catch (RuntimeException e) {
            return true;   // cannot tell: hold, which is what the hold was asked for
        }
    }

    // ---------------------------------------------------------- the session

    private static volatile String parsedFrom = "";
    private static volatile List<GateRules.Rule> parsed = List.of();

    /** The rules of every session variable, read again only when one has changed. */
    private static List<GateRules.Rule> rules(Map<String, String> vars) {
        StringBuilder all = new StringBuilder();
        for (Map.Entry<String, String> v : new java.util.TreeMap<>(vars).entrySet())
            if (v.getKey().startsWith(SESSION) && v.getValue() != null) all.append(v.getValue()).append('\n');
        String text = all.toString();
        if (text.equals(parsedFrom)) return parsed;
        List<GateRules.Rule> out = GateRules.parse(text);
        parsed = out;
        parsedFrom = text;
        return out;
    }

    private static void applySessions(HttpMessage msg, String url, boolean audit, Map<String, String> vars) {
        List<GateRules.Rule> rules = rules(vars);
        if (rules.isEmpty()) return;
        List<GateRules.Rule> here = new ArrayList<>();
        for (GateRules.Rule r : rules) { Matcher m = r.url().matcher(url); if (m.matches()) here.add(r); }
        if (here.isEmpty()) return;
        boolean cookies = false;
        for (GateRules.Rule r : here) {
            if (r.cookie()) { cookies = true; continue; }
            String now = msg.getRequestHeader().getHeader(r.name());
            String put = GateRules.headerToSend(now, r, audit);
            if (put != null) msg.getRequestHeader().setHeader(r.name(), put);
        }
        if (cookies) {
            String now = msg.getRequestHeader().getHeader("Cookie");
            String put = GateRules.cookiesToSend(now, here, audit);
            if (put != null && !put.equals(now)) msg.getRequestHeader().setHeader("Cookie", put);
        }
    }

}
