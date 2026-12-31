package osertsuite.gate;

import org.apache.commons.httpclient.URIException;
import org.parosproxy.paros.core.scanner.NameValuePair;
import org.parosproxy.paros.core.scanner.Variant;
import org.parosproxy.paros.network.HttpMessage;
import org.zaproxy.zap.core.scanner.InputVector;

import java.util.ArrayList;
import java.util.List;
import osertsuite.gate.Relocation.Place;

/**
 * A way of taking a request apart in which a parameter of one place is a point whose payload goes in another place: the
 * parameters of the query string, the form body or the cookies, moved to either of the other two (see {@link Relocation}).
 *
 * <p>The engine's own ways put a payload where the parameter is. These give each audit rule the parameters of a place as
 * points, and a rule that sets one takes the parameter out of its place and puts it, with the payload as its value, in the other
 * place. There are six, one for each way; which are used is the engine's setting ({@link #use}), not a scan's.
 */
public abstract class Relocated implements Variant {

    /** The bits that ask for each way, as {@link #use} takes them. */
    public static final int URL_TO_BODY = 1, URL_TO_COOKIE = 2, BODY_TO_URL = 4, BODY_TO_COOKIE = 8, COOKIE_TO_URL = 16, COOKIE_TO_BODY = 32,
            ALL = URL_TO_BODY | URL_TO_COOKIE | BODY_TO_URL | BODY_TO_COOKIE | COOKIE_TO_URL | COOKIE_TO_BODY;

    private static final String FORM = "application/x-www-form-urlencoded";

    private final Place from, to;
    private final int bit;
    private HttpMessage message;
    private List<NameValuePair> points;

    private Relocated(Place from, Place to, int bit) { this.from = from; this.to = to; this.bit = bit; }

    private static volatile int wanted;
    private static boolean registered;

    private static final List<Class<? extends Relocated>> WAYS = List.of(UrlToBody.class, UrlToCookie.class, BodyToUrl.class,
            BodyToCookie.class, CookieToUrl.class, CookieToBody.class);

    /**
     * Ask for these ways (a sum of the bits above) from now on; 0 for none. The engine's list of ways to take a request apart is
     * global and is read by running audits, so the ways are put in it once and never taken out while the engine runs; what changes
     * is whether they give any points. The setting is the engine's, not a scan's: scans running together share it, and the one that
     * starts last sets it.
     */
    static void use(int ways) { wanted = ways & ALL; }

    static synchronized void register() {
        if (registered) return;
        org.zaproxy.zap.extension.ascan.VariantFactory factory = org.parosproxy.paros.model.Model.getSingleton().getVariantFactory();
        for (Class<? extends Relocated> way : WAYS) factory.addVariant(way);
        registered = true;
    }

    static synchronized void unregister() {
        use(0);
        if (!registered) return;
        org.zaproxy.zap.extension.ascan.VariantFactory factory = org.parosproxy.paros.model.Model.getSingleton().getVariantFactory();
        for (Class<? extends Relocated> way : WAYS) factory.removeVariant(way);
        registered = false;
    }

    public static final class UrlToBody extends Relocated { public UrlToBody() { super(Place.QUERY, Place.BODY, URL_TO_BODY); } }
    public static final class UrlToCookie extends Relocated { public UrlToCookie() { super(Place.QUERY, Place.COOKIE, URL_TO_COOKIE); } }
    public static final class BodyToUrl extends Relocated { public BodyToUrl() { super(Place.BODY, Place.QUERY, BODY_TO_URL); } }
    public static final class BodyToCookie extends Relocated { public BodyToCookie() { super(Place.BODY, Place.COOKIE, BODY_TO_COOKIE); } }
    public static final class CookieToUrl extends Relocated { public CookieToUrl() { super(Place.COOKIE, Place.QUERY, COOKIE_TO_URL); } }
    public static final class CookieToBody extends Relocated { public CookieToBody() { super(Place.COOKIE, Place.BODY, COOKIE_TO_BODY); } }

    @Override
    public synchronized void setMessage(HttpMessage message) {
        this.message = message;
        points = null;
    }

    @Override
    public synchronized List<NameValuePair> getParamList() {
        if (points != null) return points;
        List<NameValuePair> out = new ArrayList<>();
        if ((wanted & bit) == 0 || message == null) return out;   // not asked for: no points, and not remembered, so a later ask is heard
        Relocation.Parts parts = partsOf(message);
        if (parts != null && Relocation.accepts(parts, to)) {
            int i = 0;
            for (Relocation.Pair pair : Relocation.read(parts, from)) {
                int position = i++;
                // A cookie is not escaped as an address or a form is: its name and value are what it says.
                String name = from == Place.COOKIE ? pair.name() : Relocation.decode(pair.name());
                String value = from == Place.COOKIE ? pair.value() : Relocation.decode(pair.value());
                // The parameter the audit is told to leave alone is asked about as it is in its place, and not moved.
                if (Excluded.of(message, new NameValuePair(typeOf(from), name, value, position))) continue;
                // The name says where the payload goes, so that a finding is not taken for the parameter's own.
                out.add(new NameValuePair(typeOf(from), name + " (moved to " + to.name().toLowerCase(java.util.Locale.ROOT) + ")", value, position));
            }
        }
        points = out;
        return out;
    }

    @Override
    public synchronized String setParameter(HttpMessage m, NameValuePair p, String name, String payload) {
        return relocate(m, p, to == Place.COOKIE ? Relocation.forCookie(payload) : Relocation.forForm(payload));
    }

    @Override
    public synchronized String setEscapedParameter(HttpMessage m, NameValuePair p, String name, String payload) {
        // The payload arrives escaped for an address or a form: a cookie holds it unescaped, and writes what it cannot hold as an escape.
        return relocate(m, p, to == Place.COOKIE ? Relocation.forCookie(Relocation.decode(payload)) : payload);
    }

    /** The name the rule passes is not used: a point of this way is told by its position in its place. */
    private String relocate(HttpMessage m, NameValuePair p, String value) {
        Relocation.Parts parts = partsOf(m);
        Relocation.Parts moved = parts == null ? null : Relocation.move(parts, from, to, p.getPosition(), value);
        if (moved == null) throw new IllegalArgumentException("not a parameter that can be moved: " + p.getName());
        try {
            write(m, parts, moved);
        } catch (URIException e) {
            throw new IllegalArgumentException("the request could not be changed: " + e.getMessage(), e);
        }
        return value;
    }

    private static int typeOf(Place place) {
        return switch (place) { case QUERY -> NameValuePair.TYPE_QUERY_STRING; case BODY -> NameValuePair.TYPE_POST_DATA; case COOKIE -> NameValuePair.TYPE_COOKIE; };
    }

    /** What holds a request's parameters, or null when the request cannot be read. */
    private static Relocation.Parts partsOf(HttpMessage m) {
        try {
            String query = m.getRequestHeader().getURI().getEscapedQuery();
            String type = m.getRequestHeader().getHeader("Content-Type");
            String body = m.getRequestBody().toString();
            String method = m.getRequestHeader().getMethod();
            boolean form = Relocation.formBody(type, m.getRequestHeader().getHeader("Content-Encoding") != null, method, body.isEmpty());
            List<String> cookies = m.getRequestHeader().getHeaderValues("Cookie");
            return new Relocation.Parts(query == null ? "" : query, body, cookies == null ? "" : String.join("; ", cookies), form);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Writes back what changed, and only that: an untouched query, body or cookie header is left as the request had it. */
    private void write(HttpMessage m, Relocation.Parts was, Relocation.Parts parts) throws URIException {
        if (!parts.query().equals(was.query())) m.getRequestHeader().getURI().setEscapedQuery(parts.query().isEmpty() ? null : parts.query());
        if (!parts.body().equals(was.body())) {
            m.getRequestBody().setBody(parts.body());
            if (m.getRequestHeader().getHeader("Content-Type") == null && !parts.body().isEmpty()) m.getRequestHeader().setHeader("Content-Type", FORM);
            m.getRequestHeader().setContentLength(m.getRequestBody().length());
        }
        // Every Cookie header is put in one: the cookies as they are now.
        if (!parts.cookie().equals(was.cookie())) m.getRequestHeader().setHeader("Cookie", parts.cookie().isEmpty() ? null : parts.cookie());
    }

    @Override public void setParameters(HttpMessage m, List<InputVector> vectors) { /* the points here are not vectors of a script */ }
    @Override public String getShortName() { return "parameters moved from " + from.name().toLowerCase(java.util.Locale.ROOT) + " to " + to.name().toLowerCase(java.util.Locale.ROOT); }
    // Null, not a name: the engine asks every way of taking a request apart to name a request's node in its site tree and takes the first
    // name it is given. A name here put every request to one path in one node, whatever its method and parameters, and an audit
    // attacks a node's last request only: the others were never audited.
    @Override public String getLeafName(String nodeName, HttpMessage m) { return null; }
    @Override public List<String> getTreePath(HttpMessage m) { return null; }
    @Override public void decodeResponseBody(HttpMessage m) { /* nothing is decoded */ }
}
