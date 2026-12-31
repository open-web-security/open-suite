package osertsuite.session;

import osertsuite.core.HttpService;

import java.io.Serializable;

/** One cookie in the suite-wide jar, with the scope needed to decide where it applies. */
public final class Cookie implements Serializable {
    private static final long serialVersionUID = 1L;

    public String name = "";
    public String value = "";
    public String domain = "";   // empty = explicit user override matching any host
    public boolean hostOnly;     // no Domain attribute: the host that set it alone, not its subdomains
    public String path = "/";
    public boolean secure;
    public long expires;         // epoch ms; 0 = session cookie (never expires in-memory)

    public Cookie() {}

    public Cookie(String name, String value, String domain, String path, boolean secure, long expires) {
        this.name = name == null ? "" : name;
        this.value = value == null ? "" : value;
        this.domain = domain == null ? "" : domain;
        this.path = (path == null || path.isEmpty()) ? "/" : path;
        this.secure = secure;
        this.expires = expires;
    }

    public boolean matches(HttpService svc, String reqPath) {
        if (secure && !svc.secure()) return false;
        if (expires > 0 && expires < System.currentTimeMillis()) return false;
        return domainMatches(svc.host()) && pathMatches(reqPath);
    }

    private boolean domainMatches(String host) {
        String scope = domainIdentity();
        if (scope == null) return false;
        if (scope.isEmpty()) return true;
        String identity = hostOnly ? CookieDomains.hostIdentity(host) : CookieDomains.canonical(host);
        if (identity == null) return false;
        // Re-check the boundary when sending, so an older saved jar or a
        // manually entered suffix cannot grant authority over its children.
        return identity.equals(scope)
                || (!hostOnly && identity.endsWith("." + scope) && !CookieDomains.publicSuffix(scope));
    }

    /** The same lossless scope is used for matching, storage and removal. */
    String domainIdentity() {
        if (domain == null || domain.isEmpty()) return domain;
        if (hostOnly) return CookieDomains.hostIdentity(domain);
        return CookieDomains.canonical(domain.startsWith(".") ? domain.substring(1) : domain);
    }

    private boolean pathMatches(String p) {
        if (path.equals("/")) return true;
        if (p == null || p.isEmpty()) p = "/";
        if (p.equals(path)) return true;
        return p.startsWith(path.endsWith("/") ? path : path + "/");
    }

    /** Identity for the jar: a cookie is replaced by a later one of the same name/domain/path. */
    public String key() {
        String scope = domainIdentity();
        return scope == null ? null : key(scope);
    }

    String key(String scope) { return name + "\0" + scope + "\0" + path; }

    @Override public String toString() { return name + "=" + value; }
}
