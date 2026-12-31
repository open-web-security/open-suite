package osertsuite.engine;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Settings;
import osertsuite.core.JsonValue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Logs in with a username and a password by having the scan engine fill in
 * the login page in a browser without a window, the way a person would. That
 * copes with logins a plain request cannot do: fields found on the page
 * itself, forms spread over several pages, tokens set by script.
 *
 * <p>The engine says a login ran to its end whether or not the application
 * accepted it, so its word is not taken. What the browser sent after the login
 * is read back and the cookies and tokens it carried become the scanner's
 * headers. Whether those make a valid session is not judged here: that is
 * for the session check, by the text the user marked. The pages the browser
 * fetched after logging in are handed back to be offered for that check.
 */
public final class EngineLogin {
    private EngineLogin() {}

    /**
     * The start of the name of a login's context in the engine. Each login has its own, so logins that run at the
     * same time do not remove or overwrite one another's.
     */
    static final String CONTEXT = "OSERT Suite login";

    /** Held while a login runs in the engine. */
    private static final java.util.concurrent.locks.ReentrantLock ONE_AT_A_TIME = new java.util.concurrent.locks.ReentrantLock(true);

    /** A context name for one login, not shared with any other. */
    static String contextName() {
        return CONTEXT + " " + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
    /**
     * The login add-on's own passive checks. They report on how a login works,
     * not on a weakness of the target, so they are switched off when the
     * engine starts.
     */
    static final String OWN_CHECKS = "10111,10112,10113";

    /**
     * What a login gave: the session's headers, and the requests the browser
     * made with them, to offer for a session check. {@code ok} says only that
     * a session was received.
     */
    public record Result(boolean ok, List<ScanAuth.Header> headers, List<ScanAuth.Check> checks, String detail) {
        static Result failed(String why) { return new Result(false, List.of(), List.of(), why); }
    }

    /** One request the browser made while logging in, and how it was answered. */
    record Seen(HttpService service, HttpMessage request, int status, String body) {}

    public static Result login(ZapApi api, Settings settings, Collection<String> sites, String loginUrl,
                               String username, String password) {
        // Said at once: without a browser the engine would only wait until it gave up.
        if (osertsuite.proxy.EmbeddedBrowser.findBinary() == null || osertsuite.proxy.EmbeddedBrowser.findDriver() == null)
            return Result.failed("no browser is installed for the scan login. Open the browser once from the toolbar "
                    + "to download it, or use the browser's session instead");
        boolean noSandbox = settings != null && settings.getBool(osertsuite.proxy.BrowserFlags.NO_SANDBOX, false);
        if (!noSandbox && !osertsuite.proxy.EmbeddedBrowser.sandboxWorks())
            return Result.failed("the browser sandbox is not available on this system, so the login page cannot be opened. "
                    + "Enable \"Allow OSERT Suite's browser to run without a sandbox\" under Settings > Tools > Browser, "
                    + "or use the browser's session instead");
        Set<String> all = new LinkedHashSet<>(sites);
        HttpService page = loginUrl == null ? null : HttpService.parse(loginUrl);
        if (page == null) return Result.failed("\"" + loginUrl + "\" is not a URL that a browser can open");
        all.add(page.url());
        List<Seen> seen = new ArrayList<>();
        String name = contextName();
        boolean made = false;
        // One login at a time: the engine's browser login does not run several at once (started together, all but
        // one end without opening the page), and a login's own requests are then the only ones in its window.
        try { ONE_AT_A_TIME.lockInterruptibly(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return Result.failed("the login was stopped before it began"); }
        try {
            if (!api.canBrowserLogin()) return Result.failed("this scan engine does not support browser-based login");
            api.setBrowserSandboxOff(noSandbox);
            String ctx = api.newContext(name);
            made = true;
            for (String site : all) api.includeInContext(name, SessionGuard.regex(site) + "(/.*)?");
            api.setBrowserLogin(ctx, loginUrl);
            String user = api.newUser(ctx, username, password);
            Mark mark = mark(api, all);
            api.authenticateAsUser(ctx, user);
            if (api.lastLogin(ctx, user) == 0)
                return Result.failed("the browser could not be started to open the login page");
            seen.addAll(since(api, all, mark));
        } catch (Exception e) {
            return Result.failed("the scan engine could not run the login (" + e.getMessage() + ")");
        } finally {
            if (made) try { api.removeContext(name); } catch (Exception ignore) { }
            ONE_AT_A_TIME.unlock();
        }
        return judge(seen, username, password);
    }

    /**
     * Where the engine's record of requests stands, to read later only what
     * came after: the number of the last request by way of OSERT Suite's
     * add-on, or with an older add-on how many requests each site has.
     */
    record Mark(boolean byAddOn, int last, java.util.Map<String, Integer> counts) {}

    static Mark mark(ZapApi api, Collection<String> sites) throws Exception {
        if (api.gateVersion() >= ZapApi.LAST_MESSAGE_NEEDS_GATE) return new Mark(true, Math.max(0, api.lastMessage()), java.util.Map.of());
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (String site : sites) counts.put(site, Math.max(0, api.messageCount(site)));
        return new Mark(false, 0, counts);
    }

    /**
     * What the login's browser sent to these sites since the mark. A crawl or
     * an audit may be running against the same site: only the login's own
     * requests are taken.
     *
     * <p>OSERT Suite's add-on is asked where it can be. The engine's own listing
     * fails as a whole once the engine holds one request it cannot read back,
     * which an audit that tests malformed headers leaves behind; the login
     * would then seem to have sent nothing.
     */
    static List<Seen> since(ZapApi api, Collection<String> sites, Mark mark) throws Exception {
        List<Seen> seen = new ArrayList<>();
        if (mark.byAddOn()) {
            for (int from = mark.last(), batch = 0; batch < 200; batch++) {
                ZapApi.History h = api.messagesAfter(from, 500);
                for (JsonValue m : h.messages()) {
                    if (!ZapApi.LOGIN_TRAFFIC.equals(ZapApi.str(m, "type"))) continue;
                    Seen s = seen(new ZapApi.Recorded(ZapApi.str(m, "type"), osertsuite.proxy.EngineRelay.withoutOwnCredential(ZapApi.str(m, "requestHeader")), ZapApi.str(m, "requestBody"),
                            ZapApi.str(m, "responseHeader"), ZapApi.str(m, "responseBody")));
                    if (s != null && sites.contains(s.service().url())) seen.add(s);
                }
                if (h.next() <= from || !h.more()) break;
                from = h.next();
            }
            return seen;
        }
        for (String site : sites) {
            int from = mark.counts().getOrDefault(site, 0);
            for (int batch = 0; batch < 10; batch++) {
                List<ZapApi.Recorded> got = api.messagesAfter(site, from, 500);
                for (ZapApi.Recorded r : got) {
                    if (!ZapApi.LOGIN_TRAFFIC.equals(r.type())) continue;
                    Seen s = seen(r);
                    if (s != null) seen.add(s);
                }
                if (got.size() < 500) break;
                from += got.size();
            }
        }
        return seen;
    }

    /** Work out from what the browser did whether the login was accepted, and what the session is. */
    static Result judge(List<Seen> seen, String username, String password) {
        if (seen.isEmpty()) return Result.failed("the browser opened the login page but no request was sent");
        // Only what came after the password was sent belongs to the session. The last request that carried it is the
        // login; a page may also post things of its own as it loads (policy reports, beacons) that are not.
        int sent = -1;
        for (int i = 0; i < seen.size(); i++) if (carries(seen.get(i).request(), password)) sent = i;
        if (sent < 0) {
            // The password is nowhere to be read as sent (encoded by script, say): the last form or body the page sent.
            for (int i = 0; i < seen.size(); i++) {
                HttpMessage r = seen.get(i).request();
                if (!"GET".equals(r.method()) && r.body().length > 0 && !report(r)) sent = i;
            }
        }
        if (sent < 0) return Result.failed("no username and password fields were found on the login page");
        List<Seen> after = seen.subList(sent, seen.size());
        List<ScanAuth.Header> headers = ScanAuth.captureFrom(after.subList(Math.min(1, after.size()), after.size()));
        String last = "";
        for (Seen s : after) if (s.status() == 200 && s.body() != null && s.body().contains("<")) last = s.body();
        boolean formBack = LoginFlow.asksForPassword(last);
        if (headers.isEmpty())
            return Result.failed(formBack ? "the login form was displayed again, so the username or password was not accepted"
                    : "the login produced no session cookie or token");
        List<ScanAuth.Check> candidates = new ArrayList<>(ScanAuth.candidatesFrom(after, 40));
        // Offered first: a page that names the user, the likeliest to have text worth marking.
        candidates.sort((a, b) -> Boolean.compare(names(b, after, username), names(a, after, username)));
        return new Result(true, headers, candidates, "a session was received");
    }

    /** Whether the request's body carries the password: as typed, form-encoded or written into JSON. */
    static boolean carries(HttpMessage request, String password) {
        if (password == null || password.isEmpty() || "GET".equals(request.method()) || request.body().length == 0) return false;
        String body = request.bodyText();
        String form = java.net.URLEncoder.encode(password, java.nio.charset.StandardCharsets.UTF_8);
        String json = password.replace("\\", "\\\\").replace("\"", "\\\"");
        return body.contains(password) || body.contains(form) || body.contains(form.replace("+", "%20")) || body.contains(json);
    }

    /** A report the browser sends by itself as a page loads: a policy violation, a network error and the like. */
    static boolean report(HttpMessage request) {
        String type = request.header("Content-Type");
        if (type == null) return false;
        type = type.toLowerCase(java.util.Locale.ROOT);
        return type.startsWith("application/csp-report") || type.startsWith("application/reports+json")
                || type.startsWith("application/expect-ct-report+json");
    }

    private static boolean names(ScanAuth.Check c, List<Seen> seen, String username) {
        if (username == null || username.isEmpty()) return false;
        for (Seen s : seen)
            if (s.request().requestTarget().equals(c.request.requestTarget()) && s.service().url().equals(c.service.url()))
                return s.body() != null && s.body().contains(username);
        return false;
    }

    /** An exchange as the engine records it, as a request to a service; null when it cannot be read. */
    static Seen seen(ZapApi.Recorded r) {
        try {
            String head = r.requestHeader();
            int eol = head.indexOf("\r\n");
            String[] first = head.substring(0, eol).split(" ");
            if (first.length < 3 || !first[1].startsWith("http")) return null;
            HttpService svc = HttpService.parse(first[1]);
            if (svc == null) return null;
            java.net.URI u = java.net.URI.create(first[1]);
            String target = (u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath())
                    + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
            String raw = first[0] + " " + target + " " + first[2] + head.substring(eol);
            if (!raw.endsWith("\r\n\r\n")) raw = raw.stripTrailing() + "\r\n\r\n";
            HttpMessage req = new HttpMessage(Bytes.bytes(raw + (r.requestBody() == null ? "" : r.requestBody())));
            int status = 0;
            String[] st = r.responseHeader() == null ? new String[0] : r.responseHeader().split(" ", 3);
            if (st.length >= 2) try { status = Integer.parseInt(st[1].trim()); } catch (NumberFormatException ignore) { }
            return new Seen(svc, req, status, r.responseBody());
        } catch (RuntimeException e) {
            return null;
        }
    }
}
