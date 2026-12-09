package opensuite.session;

import opensuite.core.HttpService;

import java.io.Serializable;
import java.util.Locale;

/** One cookie in the suite-wide jar, with the scope needed to decide where it applies. */
public final class Cookie implements Serializable {
    private static final long serialVersionUID = 1L;

    public String name = "";
    public String value = "";
    public String domain = "";   // empty = matches any host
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
        if (domain.isEmpty()) return true;
        String d = domain.startsWith(".") ? domain.substring(1) : domain;
        d = d.toLowerCase(Locale.ROOT);
        host = host == null ? "" : host.toLowerCase(Locale.ROOT);
        if (hostOnly) return host.equals(d);
        return host.equals(d) || host.endsWith("." + d);
    }

    private boolean pathMatches(String p) {
        if (path.equals("/")) return true;
        if (p == null || p.isEmpty()) p = "/";
        if (p.equals(path)) return true;
        return p.startsWith(path.endsWith("/") ? path : path + "/");
    }

    /** Identity for the jar: a cookie is replaced by a later one of the same name/domain/path. */
    public String key() {
        return name + "\0" + domain.toLowerCase(Locale.ROOT) + "\0" + path;
    }

    @Override public String toString() { return name + "=" + value; }
}
