package osertsuite.gate;

import org.apache.commons.httpclient.URIException;
import org.parosproxy.paros.core.scanner.NameValuePair;
import org.parosproxy.paros.core.scanner.ScannerParam;
import org.parosproxy.paros.core.scanner.Variant;
import org.parosproxy.paros.core.scanner.VariantCookie;
import org.parosproxy.paros.core.scanner.VariantDirectWebRemotingQuery;
import org.parosproxy.paros.core.scanner.VariantFormQuery;
import org.parosproxy.paros.core.scanner.VariantGWTQuery;
import org.parosproxy.paros.core.scanner.VariantJSONQuery;
import org.parosproxy.paros.core.scanner.VariantODataFilterQuery;
import org.parosproxy.paros.core.scanner.VariantODataIdQuery;
import org.parosproxy.paros.core.scanner.VariantPlainBody;
import org.parosproxy.paros.core.scanner.VariantXMLQuery;
import org.parosproxy.paros.core.scanner.VariantHeader;
import org.parosproxy.paros.core.scanner.VariantMultipartFormParameters;
import org.parosproxy.paros.core.scanner.VariantURLPath;
import org.parosproxy.paros.core.scanner.VariantURLQuery;
import org.parosproxy.paros.model.Model;
import org.parosproxy.paros.network.HttpMessage;
import org.zaproxy.zap.core.scanner.InputVector;
import org.zaproxy.zap.extension.ascan.VariantFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * The engine's source of insertion points, with the limits of a {@link PointPolicy} applied to what it gives.
 *
 * <p>Every audit rule asks the engine's {@link VariantFactory} for the ways a request can be taken apart (its query,
 * its body, its cookies, its headers, its path), and each of those lists its points. This stands in front of the
 * factory, asks it as before, and hands each rule the same ways with fewer points in them. The factory it stands in
 * front of is the one the engine had, so the points it adds (a script's, an add-on's) are still there.
 */
public final class PointLimiter extends VariantFactory {

    private static final org.apache.logging.log4j.Logger LOGGER = org.apache.logging.log4j.LogManager.getLogger(PointLimiter.class);

    private final VariantFactory engine;
    private final PointPolicy policy;

    public PointLimiter(VariantFactory engine, PointPolicy policy) {
        this.engine = engine;
        this.policy = policy;
    }

    private static final String ENGINE_FIELD = "variantFactory";
    private static PointLimiter installed;

    /**
     * Put this in front of the engine's factory. The engine has no setting for the points an audit uses and no way to
     * replace its factory, so this reaches the field where the engine keeps it. That is tied to the engine this add-on is
     * built for; where the field is not there, nothing is changed and the caller is told.
     *
     * @return whether the limits can now be applied
     */
    static synchronized boolean install(PointPolicy policy) {
        if (installed != null) return true;
        try {
            Model model = Model.getSingleton();
            java.lang.reflect.Field f = Model.class.getDeclaredField(ENGINE_FIELD);
            f.setAccessible(true);
            VariantFactory current = model.getVariantFactory();
            if (current == null) throw new IllegalStateException("the engine has no source of insertion points yet");
            PointLimiter limiter = new PointLimiter(current, policy);
            f.set(model, limiter);
            installed = limiter;
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("The limits on insertion points cannot be applied to this engine: {}", e.toString());
            return false;
        }
    }

    /** Put the engine's own factory back. */
    static synchronized void uninstall() {
        if (installed == null) return;
        try {
            java.lang.reflect.Field f = Model.class.getDeclaredField(ENGINE_FIELD);
            f.setAccessible(true);
            Model model = Model.getSingleton();
            // Another add-on may have put its own in front since; that one is not ours to remove.
            if (f.get(model) == installed) f.set(model, installed.engine);
            installed = null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("The engine's own insertion points could not be put back: {}", e.toString());
        }
    }

    /** Whether the limits can be applied: this is in front of the engine's factory. */
    static synchronized boolean installed() { return installed != null; }

    @Override public void addVariant(Class<? extends Variant> variant) { engine.addVariant(variant); }

    @Override public void removeVariant(Class<? extends Variant> variant) { engine.removeVariant(variant); }

    @Override public List<Variant> createSiteModifyingVariants() { return engine.createSiteModifyingVariants(); }

    @Override
    public List<Variant> createVariants(ScannerParam param, HttpMessage message) {
        List<Variant> all = engine.createVariants(param, message);
        if (!policy.setting().limits()) return all;
        PointPolicy.Budget budget = policy.begin(requestOf(message));
        List<Variant> out = new ArrayList<>(all.size());
        for (Variant v : all) out.add(new Limited(policy, v, budget));
        return out;
    }

    /** What names a request for the policy: its method and whole address, so the same page with other values is another request. */
    static String requestOf(HttpMessage message) {
        try {
            return message.getRequestHeader().getMethod() + " " + message.getRequestHeader().getURI();
        } catch (RuntimeException e) {
            return message.getRequestHeader().getMethod() + " " + message.getRequestHeader().getPrimeHeader();
        }
    }

    /** The kind of point a way of taking a request apart gives, as the engine names the kinds; 0 for the kinds that are not told apart. */
    static int kindOf(Variant v) {
        if (v instanceof VariantURLQuery) return ScannerParam.TARGET_QUERYSTRING;
        if (v instanceof VariantFormQuery || v instanceof VariantMultipartFormParameters || v instanceof VariantJSONQuery || v instanceof VariantXMLQuery
                || v instanceof VariantGWTQuery || v instanceof VariantDirectWebRemotingQuery || v instanceof VariantODataFilterQuery
                || v instanceof VariantODataIdQuery || v instanceof VariantPlainBody) return ScannerParam.TARGET_POSTDATA;
        if (v instanceof VariantCookie) return ScannerParam.TARGET_COOKIE;
        if (v instanceof VariantHeader) return ScannerParam.TARGET_HTTPHEADERS;
        if (v instanceof VariantURLPath) return ScannerParam.TARGET_URLPATH;
        return 0;
    }

    /** Whether the names of this way's points tell the elements of an array: a JSON body, a query, a form or a multipart body. */
    static boolean namesTellArrays(Variant v) {
        return v instanceof VariantJSONQuery || repeatedNames(v);
    }

    /**
     * Whether a name that comes again in this way's points is another element of one array: it is in a query, a form or a
     * multipart body, where a name given twice is an array to most applications, and not in a structured body, where
     * the leaves of different objects share the names of their keys.
     */
    static boolean repeatedNames(Variant v) {
        return v instanceof VariantURLQuery || v instanceof VariantFormQuery || v instanceof VariantMultipartFormParameters;
    }

    /** One way of taking a request apart, with only the points the policy allows; everything else is the engine's own. */
    private static final class Limited implements Variant {
        private final PointPolicy policy;
        private final Variant inner;
        private final PointPolicy.Budget budget;
        private final int kind;
        private List<NameValuePair> points;
        private int taken;

        Limited(PointPolicy policy, Variant inner, PointPolicy.Budget budget) {
            this.policy = policy;
            this.inner = inner;
            this.budget = budget;
            this.kind = kindOf(inner);
        }

        @Override
        public synchronized void setMessage(HttpMessage message) {
            // A way asked again for the points of another message gives back what the first took.
            budget.giveBack(taken);
            taken = 0;
            points = null;
            inner.setMessage(message);
        }

        @Override
        public synchronized List<NameValuePair> getParamList() {
            if (points != null) return points;
            // A rule is beginning on this thread: the last probe of the one before is judged, so it counts when the points are chosen.
            if (budget.tracksFailures()) policy.failures().settle();
            List<NameValuePair> all = inner.getParamList();
            if (budget.firstArrayElementOnly()) {
                List<String> everyName = new ArrayList<>(all.size());
                for (NameValuePair p : all) everyName.add(p.getName());
                List<NameValuePair> firsts = new ArrayList<>();
                for (int i : ArrayPoints.use(true, namesTellArrays(inner), repeatedNames(inner), everyName)) firsts.add(all.get(i));
                all = firsts;
            }
            List<String> names = new ArrayList<>(all.size());
            for (NameValuePair p : all) names.add(p.getName());
            List<NameValuePair> kept = new ArrayList<>();
            for (int i : budget.keep(kind, names)) kept.add(all.get(i));
            taken = kept.size();
            points = kept;
            return kept;
        }

        /** A rule is about to send this message with a payload in the point: the thread's probe before it is judged, and this one begins. */
        private void probing(HttpMessage m, NameValuePair p) {
            if (!budget.tracksFailures() || p == null) return;
            try {
                policy.failures().probe(PointFailures.key(budget.request(), kind, p.getName()), m);
            } catch (RuntimeException e) {
                // Keeping count of failures must never cost a rule its probe.
            }
        }

        @Override public String setParameter(HttpMessage m, NameValuePair p, String name, String value) {
            probing(m, p);
            return inner.setParameter(m, p, name, value);
        }
        @Override public String setEscapedParameter(HttpMessage m, NameValuePair p, String name, String value) {
            probing(m, p);
            return inner.setEscapedParameter(m, p, name, value);
        }
        @Override public void setParameters(HttpMessage m, List<InputVector> vectors) { inner.setParameters(m, vectors); }
        @Override public String getShortName() { return inner.getShortName(); }
        @Override public String getLeafName(String nodeName, HttpMessage m) { return inner.getLeafName(nodeName, m); }
        @Override public List<String> getTreePath(HttpMessage m) throws URIException { return inner.getTreePath(m); }
        @Override public void decodeResponseBody(HttpMessage m) { inner.decodeResponseBody(m); }
    }
}
