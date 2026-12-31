package osertsuite.gate;

import org.apache.commons.httpclient.URIException;
import org.parosproxy.paros.core.scanner.NameValuePair;
import org.parosproxy.paros.core.scanner.Variant;
import org.parosproxy.paros.core.scanner.VariantFormQuery;
import org.parosproxy.paros.core.scanner.VariantURLQuery;
import org.parosproxy.paros.network.HttpMessage;
import org.zaproxy.zap.core.scanner.InputVector;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The names of a request's parameters as insertion points: a way of taking a request apart in which each parameter's
 * <em>name</em> is what a payload replaces, and its value is left as it was.
 *
 * <p>The engine's own ways put payloads in values only. This stands on one of them, asks it for the parameters, and gives
 * each audit rule the same parameters with their names in the place of their values: a rule that sets "the parameter" to
 * a payload renames it, and one that adds to the original adds to the name. Setting a parameter is done by the engine's
 * way, so the escaping, the order of the parameters and the rest of the request are the engine's.
 */
public abstract class ParamNames implements Variant {

    private final Variant engine;
    private final Map<NameValuePair, NameValuePair> original = new IdentityHashMap<>();
    private List<NameValuePair> points;

    private ParamNames(Variant engine) { this.engine = engine; }

    /** Whether this way of taking a request apart gives any points: the names of query parameters, or of form parameters. */
    private static volatile boolean inQuery, inForm;
    private static boolean registered;

    /**
     * Ask for the names of query parameters and of form parameters as insertion points, or not, from now on. The engine's
     * list of ways to take a request apart is global and is read by running audits, so the ways are put in it once and never
     * taken out while the engine runs; what changes is whether they give any points. The setting is the engine's, not a scan's.
     */
    static void use(boolean query, boolean form) {
        inQuery = query;
        inForm = form;
    }

    /** Put the two ways in the engine's list, once. */
    static synchronized void register() {
        if (registered) return;
        org.zaproxy.zap.extension.ascan.VariantFactory factory = org.parosproxy.paros.model.Model.getSingleton().getVariantFactory();
        factory.addVariant(InQuery.class);
        factory.addVariant(InForm.class);
        registered = true;
    }

    /** Take them out again, when the add-on is taken away. */
    static synchronized void unregister() {
        use(false, false);
        if (!registered) return;
        org.zaproxy.zap.extension.ascan.VariantFactory factory = org.parosproxy.paros.model.Model.getSingleton().getVariantFactory();
        factory.removeVariant(InQuery.class);
        factory.removeVariant(InForm.class);
        registered = false;
    }

    abstract boolean wanted();

    /** The names of the parameters of a query string. */
    public static final class InQuery extends ParamNames {
        public InQuery() { super(new VariantURLQuery()); }
        @Override boolean wanted() { return inQuery; }
    }

    /** The names of the parameters of a form body ({@code application/x-www-form-urlencoded}). */
    public static final class InForm extends ParamNames {
        public InForm() { super(new VariantFormQuery()); }
        @Override boolean wanted() { return inForm; }
    }

    @Override
    public synchronized void setMessage(HttpMessage message) {
        engine.setMessage(message);
        original.clear();
        points = null;
    }

    @Override
    public synchronized List<NameValuePair> getParamList() {
        if (points != null) return points;
        List<NameValuePair> out = new ArrayList<>();
        if (!wanted()) return out;   // not asked for: no points, and not remembered, so a later ask is heard
        for (NameValuePair p : engine.getParamList()) {
            String name = p.getName();
            if (name == null || name.isEmpty()) continue;   // a value with no name has none to replace
            NameValuePair named = new NameValuePair(p.getType(), name, name, p.getPosition());
            original.put(named, p);
            out.add(named);
        }
        points = out;
        return out;
    }

    /** The payload is the new name; the value stays what it was. */
    @Override
    public synchronized String setParameter(HttpMessage m, NameValuePair p, String name, String payload) {
        NameValuePair was = original(p);
        return engine.setParameter(m, was, payload, was.getValue());
    }

    @Override
    public synchronized String setEscapedParameter(HttpMessage m, NameValuePair p, String name, String payload) {
        NameValuePair was = original(p);
        // The value is kept as the request had it, so it goes back escaped.
        String value = was.getValue() == null ? "" : java.net.URLEncoder.encode(was.getValue(), java.nio.charset.StandardCharsets.UTF_8);
        // The engine escapes a name whichever way it is set, so a payload that arrives escaped is taken back to what it says.
        String newName = java.net.URLDecoder.decode(payload, java.nio.charset.StandardCharsets.UTF_8);
        return engine.setEscapedParameter(m, was, newName, value);
    }

    /** The engine's own parameter for one this gave out: the same one, or failing that the one at its position. A parameter not from here is an error, not a request sent unchanged. */
    private NameValuePair original(NameValuePair p) {
        NameValuePair was = original.get(p);
        if (was != null) return was;
        for (Map.Entry<NameValuePair, NameValuePair> e : original.entrySet())
            if (e.getKey().getPosition() == p.getPosition() && e.getKey().getName().equals(p.getName())) return e.getValue();
        throw new IllegalArgumentException("not a parameter of this request: " + p.getName());
    }

    @Override public void setParameters(HttpMessage m, List<InputVector> vectors) { engine.setParameters(m, vectors); }
    @Override public String getShortName() { return "names of " + engine.getShortName(); }
    @Override public String getLeafName(String nodeName, HttpMessage m) { return engine.getLeafName(nodeName, m); }
    @Override public List<String> getTreePath(HttpMessage m) throws URIException { return engine.getTreePath(m); }
    @Override public void decodeResponseBody(HttpMessage m) { engine.decodeResponseBody(m); }
}
