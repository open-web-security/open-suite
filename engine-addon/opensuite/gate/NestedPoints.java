package opensuite.gate;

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
 * Insertion points inside the value of a parameter: the leaves of the JSON that a query or form parameter carries.
 *
 * <p>The engine's own ways take such a value for one string, so a payload replaces all of it and the application's JSON
 * parser never sees the leaf. This stands on the engine's way for query or form parameters, finds the parameters whose
 * value is a JSON object or array ({@link NestedJson}), and gives each audit rule a point for every leaf, named after its
 * parameter and its place ({@code filter.user.id}). A rule that sets the point puts its payload, as a JSON string, in the
 * place of the leaf (so a number or a flag becomes a string, and a payload meant for a number is tested as text); the rest of the
 * value, and the escaping of the whole, are as the request had them. A parameter the audit is told to leave alone gives no points.
 */
public abstract class NestedPoints implements Variant {

    private final Variant engine;
    /** For each point given out, the parameter it is in, the text of that parameter's value, and the leaf. */
    private final Map<NameValuePair, Inside> inside = new IdentityHashMap<>();
    private List<NameValuePair> points;
    private HttpMessage message;

    private record Inside(NameValuePair outer, String text, NestedJson.Leaf leaf) {}

    private NestedPoints(Variant engine) { this.engine = engine; }

    private static volatile boolean inQuery, inForm;
    private static boolean registered;

    /**
     * Ask for the leaves of nested values as insertion points, or not, from now on. The engine's list of ways to take a
     * request apart is global and is read by running audits, so the ways are put in it once and never taken out while the
     * engine runs; what changes is whether they give any points. The setting is the engine's, not a scan's.
     */
    static void use(boolean query, boolean form) {
        inQuery = query;
        inForm = form;
    }

    abstract boolean wanted();

    static synchronized void register() {
        if (registered) return;
        org.zaproxy.zap.extension.ascan.VariantFactory factory = org.parosproxy.paros.model.Model.getSingleton().getVariantFactory();
        factory.addVariant(InQuery.class);
        factory.addVariant(InForm.class);
        registered = true;
    }

    static synchronized void unregister() {
        use(false, false);
        if (!registered) return;
        org.zaproxy.zap.extension.ascan.VariantFactory factory = org.parosproxy.paros.model.Model.getSingleton().getVariantFactory();
        factory.removeVariant(InQuery.class);
        factory.removeVariant(InForm.class);
        registered = false;
    }

    /** The leaves of JSON in the parameters of a query string. */
    public static final class InQuery extends NestedPoints {
        public InQuery() { super(new VariantURLQuery()); }
        @Override boolean wanted() { return inQuery; }
    }

    /** The leaves of JSON in the parameters of a form body ({@code application/x-www-form-urlencoded}). */
    public static final class InForm extends NestedPoints {
        public InForm() { super(new VariantFormQuery()); }
        @Override boolean wanted() { return inForm; }
    }

    /**
     * Whether the parameter is one the audit is told to leave alone. The leaves are named after their place, so a name in the list
     * would not match them: the whole parameter is left out. A list that cannot be read leaves every parameter out: the user's word
     * that one is to be left alone is not to be lost to a fault.
     */
    private boolean excluded(NameValuePair p) {
        try {
            org.parosproxy.paros.core.scanner.ScannerParam options = org.parosproxy.paros.model.Model.getSingleton().getOptionsParam()
                    .getParamSet(org.parosproxy.paros.core.scanner.ScannerParam.class);
            for (org.parosproxy.paros.core.scanner.ScannerParamFilter f : options.getExcludedParamList()) if (f.isToExclude(message, p)) return true;
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    @Override
    public synchronized void setMessage(HttpMessage message) {
        this.message = message;
        engine.setMessage(message);
        inside.clear();
        points = null;
    }

    @Override
    public synchronized List<NameValuePair> getParamList() {
        if (points != null) return points;
        List<NameValuePair> out = new ArrayList<>();
        if (!wanted()) return out;   // not asked for: no points, and not remembered, so a later ask is heard
        int position = 0;
        for (NameValuePair p : engine.getParamList()) {
            String name = p.getName(), text = p.getValue();
            if (name == null || name.isEmpty() || text == null || excluded(p)) continue;
            for (NestedJson.Leaf leaf : NestedJson.leaves(text)) {
                // A path that starts with a bracket follows the name as the engine writes its own array points: filter[0].
                NameValuePair point = new NameValuePair(p.getType(), name + (leaf.path().startsWith("[") ? "" : ".") + leaf.path(), leaf.value(), position++);
                inside.put(point, new Inside(p, text, leaf));
                out.add(point);
            }
        }
        points = out;
        return out;
    }

    @Override
    public synchronized String setParameter(HttpMessage m, NameValuePair p, String name, String payload) {
        Inside in = of(p);
        return engine.setParameter(m, in.outer(), in.outer().getName(), NestedJson.put(in.text(), in.leaf(), payload));
    }

    @Override
    public synchronized String setEscapedParameter(HttpMessage m, NameValuePair p, String name, String payload) {
        Inside in = of(p);
        // The payload arrives escaped for the address or the form; the JSON carries it as it says, and the whole goes back escaped.
        String raw;
        try {
            raw = java.net.URLDecoder.decode(payload, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            raw = payload;   // a '%' that is no escape (100%, %zz): the payload is as it was written
        }
        String json = NestedJson.put(in.text(), in.leaf(), raw);
        return engine.setEscapedParameter(m, in.outer(), in.outer().getName(), java.net.URLEncoder.encode(json, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** What a point this gave out is in. A point not from here is an error, not a request sent unchanged. */
    private Inside of(NameValuePair p) {
        Inside in = inside.get(p);
        if (in != null) return in;
        for (Map.Entry<NameValuePair, Inside> e : inside.entrySet())
            if (e.getKey().getPosition() == p.getPosition() && e.getKey().getName().equals(p.getName())) return e.getValue();
        throw new IllegalArgumentException("not a point of this request: " + p.getName());
    }

    @Override public void setParameters(HttpMessage m, List<InputVector> vectors) { engine.setParameters(m, vectors); }
    @Override public String getShortName() { return "nested values of " + engine.getShortName(); }
    @Override public String getLeafName(String nodeName, HttpMessage m) { return engine.getLeafName(nodeName, m); }
    @Override public List<String> getTreePath(HttpMessage m) throws URIException { return engine.getTreePath(m); }
    @Override public void decodeResponseBody(HttpMessage m) { engine.decodeResponseBody(m); }
}
