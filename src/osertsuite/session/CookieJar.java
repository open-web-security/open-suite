package osertsuite.session;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The suite-wide cookie jar. Every tool that sends through the session hook
 * feeds its responses here, so cookies observed in the proxy are available to
 * Repeater and Intruder without the tester copying them by hand.
 */
public final class CookieJar implements Serializable {
    private static final long serialVersionUID = 1L;

    /** What a server can put in the jar (RFC 6265 6.1 asks for at least these): cookies for one host, cookies in all, bytes in one. */
    static final int MOST_PER_HOST = 180, MOST_TOTAL = 3000, MOST_BYTES = 4096;

    private final Map<String, Cookie> cookies = new LinkedHashMap<>();

    /**
     * Keep a cookie. One with a control character in it (which would end a header line when the jar's cookies are sent) or over
     * {@link #MOST_BYTES} is refused. When a host or the jar is full, the oldest cookies of that host, or of the jar, give way.
     */
    public synchronized void set(Cookie c) {
        if (c == null || c.name == null || c.name.isEmpty() || !fits(c)) return;
        String scope = c.domainIdentity();
        if (scope == null) return;
        String key = c.key(scope);
        if (!cookies.containsKey(key)) {
            // The cookie fields cannot contain NUL. Compare the stored domain field without reparsing each cookie.
            String domainField = "\0" + scope + "\0";
            int sameHost = 0;
            for (String stored : cookies.keySet()) if (stored.contains(domainField)) sameHost++;
            for (var it = cookies.keySet().iterator(); sameHost >= MOST_PER_HOST && it.hasNext(); ) {
                if (it.next().contains(domainField)) { it.remove(); sameHost--; }
            }
            for (java.util.Iterator<Cookie> it = cookies.values().iterator(); cookies.size() >= MOST_TOTAL && it.hasNext(); ) { it.next(); it.remove(); }
        }
        cookies.put(key, c);
    }

    private static boolean fits(Cookie c) {
        if (c.name.length() + c.value.length() > MOST_BYTES) return false;
        return clean(c.name) && clean(c.value) && clean(c.domain) && clean(c.path);
    }

    private static boolean clean(String s) {
        if (s == null) return true;
        for (int i = 0; i < s.length(); i++) { char ch = s.charAt(i); if ((ch < 0x20 && ch != '\t') || ch == 0x7f) return false; }
        return true;
    }

    public synchronized void remove(Cookie c) { if (c != null) cookies.remove(c.key()); }
    public synchronized void clear() { cookies.clear(); }
    public synchronized List<Cookie> all() { return new ArrayList<>(cookies.values()); }
    public synchronized int size() { return cookies.size(); }

    /** Store every Set-Cookie from a response against the host that sent it. */
    public synchronized void updateFrom(HttpService svc, HttpMessage resp) {
        if (svc == null || resp == null) return;
        for (String line : resp.headerLines()) {
            if (line.toLowerCase(Locale.ROOT).startsWith("set-cookie:")) {
                Cookie c = parseSetCookie(line.substring("set-cookie:".length()).trim(), svc.host());
                if (c != null) set(c);
            }
        }
    }

    /**
     * Whether a response from {@code host} may set a cookie for {@code domain}:
     * the host itself, or a parent below a public suffix. An address cannot
     * name a parent. The runtime's suffix list includes private registries.
     */
    static boolean mayScopeTo(String host, String domain) {
        String h = CookieDomains.canonical(host), d = CookieDomains.canonical(domain);
        if (h == null || d == null) return false;
        if (h.equals(d)) return true;
        return !CookieDomains.address(h) && h.endsWith("." + d) && !CookieDomains.publicSuffix(d);
    }

    private static Cookie parseSetCookie(String v, String host) {
        String[] parts = v.split(";");
        if (parts.length == 0) return null;
        int eq = parts[0].indexOf('=');
        if (eq < 0) return null;
        // A cookie belongs to the host that set it; with no host there is nothing to tie it to.
        host = CookieDomains.hostIdentity(host);
        if (host == null) return null;
        Cookie c = new Cookie();
        c.name = parts[0].substring(0, eq).trim();
        c.value = parts[0].substring(eq + 1).trim();
        c.domain = host;
        c.hostOnly = true;   // no Domain attribute: sent back to that host alone (RFC 6265 5.3)
        c.path = "/";
        for (int i = 1; i < parts.length; i++) {
            String a = parts[i].trim();
            String al = a.toLowerCase(Locale.ROOT);
            if (al.startsWith("domain=")) {
                // RFC 6265 5.3: an empty Domain is ignored, and a cookie whose Domain
                // the host does not domain-match is refused, so one site cannot set
                // cookies for another or for every site.
                String d = a.substring(7).trim();
                if (d.startsWith(".")) d = d.substring(1);
                if (d.isEmpty()) continue;
                d = CookieDomains.canonical(d);
                if (d == null) return null;
                if (!mayScopeTo(host, d)) return null;
                c.domain = d;
                // RFC 6265 5.3: an exact public-suffix host may keep a cookie,
                // but that Domain attribute cannot make it a domain cookie.
                c.hostOnly = CookieDomains.address(host) || CookieDomains.publicSuffix(d);
            }
            else if (al.startsWith("path=")) c.path = a.substring(5).trim();
            else if (al.equals("secure")) c.secure = true;
            else if (al.startsWith("max-age=")) {
                try { c.expires = System.currentTimeMillis() + Long.parseLong(a.substring(8).trim()) * 1000L; }
                catch (Exception ignored) {}
            } else if (al.startsWith("expires=")) {
                try {
                    c.expires = java.time.ZonedDateTime.parse(a.substring(8).trim(),
                            java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                } catch (Exception ignored) {}
            }
        }
        return c.name.isEmpty() ? null : c;
    }

    /**
     * The Cookie header value for a request: jar cookies that match the host and path, merged over any cookies
     * already on the request (jar wins on a clash: every cookie of that name on the request gives way to the jar's).
     * The jar's cookies go in RFC 6265 5.4 order, the longer path first, so cookies of one name set for different paths
     * are all sent; they stand where the request had its first clashing cookie, or at the end. The request's own
     * cookies keep their order and are never merged with each other.
     * Returns null when nothing from the jar applies and the request had none.
     */
    public synchronized String headerFor(HttpService svc, HttpMessage req, String existingCookie) {
        String path = req == null ? "/" : req.path();
        List<Cookie> fromJar = new ArrayList<>();
        for (Cookie c : cookies.values()) if (c.matches(svc, path)) fromJar.add(c);
        if (fromJar.isEmpty() && existingCookie == null) return null;
        // Longer paths first; for an equal path the jar's own order, which is the order they were first set.
        fromJar.sort(java.util.Comparator.comparingInt((Cookie c) -> c.path == null ? 0 : c.path.length()).reversed());
        java.util.Set<String> jarNames = new java.util.HashSet<>();
        List<String> jarPairs = new ArrayList<>();
        for (Cookie c : fromJar) { jarNames.add(c.name); jarPairs.add(c.name + "=" + c.value); }

        List<String> out = new ArrayList<>();
        boolean placed = false;
        if (existingCookie != null) {
            for (String p : existingCookie.split(";")) {
                String t = p.trim();
                if (t.isEmpty()) continue;
                int eq = t.indexOf('=');
                String name = eq < 0 ? t : t.substring(0, eq).trim();
                if (!jarNames.contains(name)) out.add(eq < 0 ? t : name + "=" + t.substring(eq + 1).trim());
                else if (!placed) { out.addAll(jarPairs); placed = true; }   // the jar's cookies stand where the first clash was
            }
        }
        if (!placed) out.addAll(jarPairs);
        return String.join("; ", out);
    }
}
