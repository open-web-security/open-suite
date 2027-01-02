package osertsuite.gate;

import net.sf.json.JSONObject;
import org.parosproxy.paros.db.RecordAlert;
import org.parosproxy.paros.db.TableAlert;
import org.parosproxy.paros.model.Model;
import org.zaproxy.zap.extension.api.ApiAction;
import org.zaproxy.zap.extension.api.ApiException;
import org.zaproxy.zap.extension.api.ApiImplementor;
import org.zaproxy.zap.extension.api.ApiResponse;
import org.zaproxy.zap.extension.api.ApiResponseElement;
import org.zaproxy.zap.extension.api.ApiResponseSet;
import org.zaproxy.zap.extension.api.ApiView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Four views. One tells how a site's requests have fared (see {@link Outcomes}); one lists the alerts raised since a given one; one tells
 * which rules an audit has started on which addresses ({@link RuleSteps});
 * one gives the requests recorded since a given one.
 *
 * <p>The engine's own listing of its requests reads every record from the
 * first on every call, and gives up on the whole listing at the first record
 * it cannot read back. An audit rule now and then sends a request the engine
 * itself cannot read again, and from then on nothing more could be listed:
 * the scan went on, but its requests stopped being counted or logged. The
 * view here starts from the record the caller last had and passes over one
 * that cannot be read, saying how many it passed.
 *
 * <p>The engine's own listing reads every alert from the start on every call
 * and compares each with all those before it, so its cost grows with the
 * square of the number of alerts: on an application of some tens of thousands
 * of pages one call takes minutes, and it is asked for every few seconds.
 * This view names only the alerts newer than the one the caller last had,
 * which costs the same however many came before. The caller then reads each
 * new alert once, by its number.
 */
public class GateApi extends ApiImplementor {

    public static final String PREFIX = "osertsuitegate";
    private static final String VIEW_ALERT_IDS = "alertIds";
    private static final String VIEW_RULE_STEPS = "ruleSteps";
    private static final String VIEW_MESSAGES = "messages";
    private static final String VIEW_LAST_MESSAGE = "lastMessage";
    private static final String VIEW_COPIES = "copies";
    private static final String VIEW_OUTCOMES = "outcomes";
    private static final String ACTION_RECORD = "recordFile";
    private static final String ACTION_TAKE_FAILED = "takeFailed";
    /** The most addresses given in one answer; the caller asks again for the rest. */
    private static final int MOST_ADDRESSES = 500;
    private static final String ACTION_POINT_LIMITS = "pointLimits";
    private static final String ACTION_POINT_KINDS = "pointKinds";
    private static final String ACTION_NESTED = "nestedPoints";
    private static final String ACTION_RELOCATE = "relocations";
    private static final String ACTION_OOB_REGISTER = "outOfBandRegister";
    private static final String ACTION_OOB_POLL = "outOfBandPoll";
    private static final String ACTION_AUDIT_REQUEST = "auditRequest";
    private static final int MOST = 2000;
    /** The most steps given in one answer; the caller asks again for the rest. */
    private static final int STEPS = 50_000;

    public GateApi() {
        addApiView(new ApiView(VIEW_ALERT_IDS, new String[]{"after"}, new String[]{"baseurl", "count"}));
        addApiView(new ApiView(VIEW_RULE_STEPS, new String[]{"scanId"}, new String[]{"after", "names", "addresses"}));
        addApiView(new ApiView(VIEW_MESSAGES, new String[]{"after"}, new String[]{"count"}));
        addApiView(new ApiView(VIEW_LAST_MESSAGE));
        addApiView(new ApiView(VIEW_COPIES));
        addApiView(new ApiView(VIEW_OUTCOMES, new String[]{"site"}));
        addApiAction(new ApiAction(ACTION_RECORD, new String[]{"file"}));
        addApiAction(new ApiAction(ACTION_TAKE_FAILED, new String[]{"site"}, new String[]{"count"}));
        addApiAction(new ApiAction(ACTION_POINT_LIMITS, new String[]{"max", "frequentKinds", "frequentAfter"}, new String[]{"firstArrayElement"}));
        addApiAction(new ApiAction(ACTION_POINT_KINDS, new String[]{"query", "form"}));
        addApiAction(new ApiAction(ACTION_NESTED, new String[]{"query", "form"}));
        addApiAction(new ApiAction(ACTION_RELOCATE, new String[]{"ways"}));
        addApiAction(new ApiAction(ACTION_OOB_REGISTER, new String[]{}, new String[]{"fresh", "again"}));
        addApiAction(new ApiAction(ACTION_OOB_POLL));
        addApiAction(new ApiAction(ACTION_AUDIT_REQUEST, new String[]{"request"}, new String[]{"scanPolicyName"}));
    }

    @Override public String getPrefix() { return PREFIX; }

    /**
     * Take in a copy of one exchange of OSERT Suite's proxy for the passive checks (see {@link Copies}): the name of the file
     * OSERT Suite put it in, in the folder the view {@code copies} gives.
     */
    @Override
    public ApiResponse handleApiAction(String name, JSONObject params) throws ApiException {
        if (ACTION_TAKE_FAILED.equals(name)) return takeFailed(params);
        if (ACTION_POINT_LIMITS.equals(name)) return pointLimits(params);
        if (ACTION_POINT_KINDS.equals(name)) return pointKinds(params);
        if (ACTION_NESTED.equals(name)) return nestedPoints(params);
        if (ACTION_RELOCATE.equals(name)) return relocations(params);
        // The engine's out-of-band client (see OutOfBandBridge): the answer is empty when it was done, or else says why not.
        if (ACTION_OOB_REGISTER.equals(name) && "1".equals(params.optString("again", "0"))) return new ApiResponseElement("failed", OutOfBandBridge.again());
        if (ACTION_OOB_REGISTER.equals(name)) return new ApiResponseElement("failed", OutOfBandBridge.register("1".equals(params.optString("fresh", "0"))));
        if (ACTION_OOB_POLL.equals(name)) return new ApiResponseElement("failed", OutOfBandBridge.poll());
        if (ACTION_AUDIT_REQUEST.equals(name)) return auditRequest(params);
        if (!ACTION_RECORD.equals(name)) throw new ApiException(ApiException.Type.BAD_ACTION);
        try {
            return new ApiResponseElement("recorded", String.valueOf(Copies.recordFile(params.getString("file"))));
        } catch (IllegalArgumentException e) {
            throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, "file");
        } catch (Exception e) {
            throw new ApiException(ApiException.Type.INTERNAL_ERROR, String.valueOf(e));
        }
    }

    /**
     * Audit one request the engine already holds, and nothing under it: the request is given whole, as it was sent, and the
     * audit's number is the answer. The engine's own action is told an address, a method and a body, and looks for the
     * request by the name it works out from those three alone; a request is filed under a name worked out from all of it,
     * its content type too, so the two can differ (a JSON body sent as a form, say) and the request is then not found.
     * Here the name is worked out from the request itself, as it was when the request was filed.
     */
    private ApiResponse auditRequest(JSONObject params) throws ApiException {
        String raw = params.getString("request");
        String policyName = params.optString("scanPolicyName", "");
        try {
            int cut = raw.indexOf("\r\n\r\n");
            String head = cut < 0 ? raw : raw.substring(0, cut + 4);
            byte[] body = cut < 0 ? new byte[0] : raw.substring(cut + 4).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            org.zaproxy.zap.network.HttpRequestBody sent = new org.zaproxy.zap.network.HttpRequestBody();
            sent.setBody(body);
            org.parosproxy.paros.network.HttpMessage msg = new org.parosproxy.paros.network.HttpMessage(
                    new org.parosproxy.paros.network.HttpRequestHeader(head), sent);
            org.zaproxy.zap.model.StructuralNode node = org.zaproxy.zap.model.SessionStructure.find(Model.getSingleton(), msg);
            if (node == null) throw new ApiException(ApiException.Type.URL_NOT_FOUND);
            org.zaproxy.zap.model.Target target = new org.zaproxy.zap.model.Target(node);
            target.setRecurse(false);
            target.setInScopeOnly(false);
            org.zaproxy.zap.extension.ascan.ExtensionActiveScan ascan = org.parosproxy.paros.control.Control.getSingleton()
                    .getExtensionLoader().getExtension(org.zaproxy.zap.extension.ascan.ExtensionActiveScan.class);
            if (ascan == null) throw new ApiException(ApiException.Type.INTERNAL_ERROR, "the engine has no active scanner");
            Object[] with = new Object[0];
            if (!policyName.isEmpty()) {
                org.zaproxy.zap.extension.ascan.ScanPolicy policy = ascan.getPolicyManager().getPolicy(policyName);
                if (policy == null) throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, "scanPolicyName");
                with = new Object[]{ policy };
            }
            return new ApiResponseElement("scan", String.valueOf(ascan.startScan(target, null, with)));
        } catch (ApiException e) {
            throw e;
        } catch (org.parosproxy.paros.network.HttpMalformedHeaderException e) {
            throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, "request");
        } catch (Exception e) {
            throw new ApiException(ApiException.Type.INTERNAL_ERROR, String.valueOf(e));
        }
    }

    /**
     * The addresses of the crawl's requests to a site, given as host:port, that failed (see {@link #outcomes}) since they
     * were last taken, one to a line, in the order their answers were due: at most {@code count}, and never more than the add-on keeps. They are
     * given once, so that the caller can ask for them again and be told of those that fail the next time. The answer also
     * says how many requests to the site are still waiting, as one of those may yet fail: a request counts as failed only
     * some time after the engine's own timeout.
     */
    private ApiResponse takeFailed(JSONObject params) throws ApiException {
        String site = params.containsKey("site") ? params.getString("site").trim() : "";
        if (site.isEmpty()) throw new ApiException(ApiException.Type.MISSING_PARAMETER, "site");
        int most = number(params, "count");
        if (most <= 0 || most > MOST_ADDRESSES) most = MOST_ADDRESSES;   // never more than this in one answer: the caller asks again for the rest
        String key = ExtensionGate.outcomeKey(org.parosproxy.paros.network.HttpSender.SPIDER_INITIATOR, site.toLowerCase(java.util.Locale.ROOT));
        List<String> taken = ExtensionGate.OUTCOMES.takeFailed(key, System.nanoTime(), most);
        Map<String, String> out = new LinkedHashMap<>();
        out.put("addresses", String.join("\n", taken));
        out.put("waiting", String.valueOf(ExtensionGate.OUTCOMES.waiting(key)));
        return new ApiResponseSet<>(ACTION_TAKE_FAILED, out);
    }

    /**
     * Ask for the limits on the insertion points an audit uses (see {@link PointPolicy}); all of them zero ends any limit. What was
     * learnt of the points met so far is forgotten, so ask once as a scan starts. The answer says whether the limits can be applied.
     */
    private static ApiResponse pointLimits(JSONObject params) throws ApiException {
        PointPolicy.Setting s;
        try {
            int first = number(params, "firstArrayElement");
            if (first != 0 && first != 1) throw new IllegalArgumentException("firstArrayElement");
            s = PointPolicy.Setting.checked(number(params, "max"), number(params, "frequentKinds"), number(params, "frequentAfter"), first == 1,
                    number(params, "failChecks"));
        } catch (IllegalArgumentException e) {
            throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, e.getMessage());
        }
        ExtensionGate.POINTS.set(s);
        return new ApiResponseElement("applicable", String.valueOf(!s.limits() || PointLimiter.installed()));
    }

    /**
     * Ask for the kinds of insertion point beyond the engine's own: for now the names of query parameters and of form
     * parameters ({@link ParamNames}), each {@code true} or {@code false}. The answer says what is now asked for.
     */
    private static ApiResponse pointKinds(JSONObject params) throws ApiException {
        boolean query = flag(params, "query"), form = flag(params, "form");
        ParamNames.use(query, form);
        return new ApiResponseElement("names", "query=" + query + ",form=" + form);
    }

    /**
     * Ask for the leaves of the JSON that query parameters and form parameters carry as insertion points ({@link NestedPoints}), each
     * {@code true} or {@code false}. The answer says what is now asked for.
     */
    private static ApiResponse nestedPoints(JSONObject params) throws ApiException {
        boolean query = flag(params, "query"), form = flag(params, "form");
        NestedPoints.use(query, form);
        return new ApiResponseElement("nested", "query=" + query + ",form=" + form);
    }

    /**
     * Ask for the places a parameter is moved to as insertion points ({@link Relocated}): a sum of its bits, 0 for none. The answer says
     * what is now asked for.
     */
    private static ApiResponse relocations(JSONObject params) throws ApiException {
        int ways = number(params, "ways");
        if (ways < 0 || (ways & ~Relocated.ALL) != 0) throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, "ways");
        Relocated.use(ways);
        return new ApiResponseElement("ways", String.valueOf(ways));
    }

    private static boolean flag(JSONObject params, String name) throws ApiException {
        String v = params.containsKey(name) ? params.getString(name).trim() : "";
        if (!v.equals("true") && !v.equals("false")) throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, name);
        return v.equals("true");
    }

    @Override
    public ApiResponse handleApiView(String name, JSONObject params) throws ApiException {
        if (VIEW_RULE_STEPS.equals(name)) return ruleSteps(params);
        if (VIEW_MESSAGES.equals(name)) return messages(params);
        if (VIEW_OUTCOMES.equals(name)) return outcomes(params);
        if (VIEW_COPIES.equals(name)) {
            // Where OSERT Suite puts the copies of its traffic, and the most of a body the engine keeps.
            Map<String, String> out = new LinkedHashMap<>();
            try { out.put("dir", Copies.folder().toString()); }
            catch (java.io.IOException e) { throw new ApiException(ApiException.Type.INTERNAL_ERROR, String.valueOf(e)); }
            out.put("requestBodySize", String.valueOf(Copies.requestLimit()));
            out.put("responseBodySize", String.valueOf(Copies.responseLimit()));
            return new ApiResponseSet<>(VIEW_COPIES, out);
        }
        if (VIEW_LAST_MESSAGE.equals(name)) {
            // The number of the last request recorded, to ask later for the ones after it.
            Map<String, String> out = new LinkedHashMap<>();
            out.put("last", String.valueOf(Model.getSingleton().getDb().getTableHistory().lastIndex()));
            return new ApiResponseSet<>(VIEW_LAST_MESSAGE, out);
        }
        if (!VIEW_ALERT_IDS.equals(name)) throw new ApiException(ApiException.Type.BAD_VIEW);
        int after, most;
        try {
            after = Integer.parseInt(params.getString("after").trim());
            most = params.containsKey("count") && !params.getString("count").isBlank()
                    ? Integer.parseInt(params.getString("count").trim()) : MOST;
        } catch (RuntimeException e) {
            throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, "after");
        }
        String baseurl = params.containsKey("baseurl") ? params.getString("baseurl") : "";
        try {
            TableAlert table = Model.getSingleton().getDb().getTableAlert();
            List<Integer> all = table.getAlertList();
            GateRules.Newer newer = GateRules.newer(all, after, most, baseurl.isEmpty() ? null : id -> {
                try {
                    RecordAlert r = table.read(id);
                    return r != null && r.getUri() != null && r.getUri().startsWith(baseurl);
                } catch (Exception e) {
                    return false;
                }
            });
            Map<String, String> out = new LinkedHashMap<>();
            out.put("ids", newer.idList());
            out.put("last", String.valueOf(newer.last()));
            out.put("top", String.valueOf(newer.top()));
            return new ApiResponseSet<>(VIEW_ALERT_IDS, out);
        } catch (Exception e) {
            throw new ApiException(ApiException.Type.INTERNAL_ERROR, e.getMessage());
        }
    }

    /**
     * How the requests the crawl and the audit sent to one site, given as host:port, have fared: how many went out,
     * how many were answered, how many failed, and how many failed in a row (see {@link Outcomes}). A request is
     * failed when it was still waiting for its answer after the engine's timeout and a grace.
     */
    private ApiResponse outcomes(JSONObject params) throws ApiException {
        String site = params.containsKey("site") ? params.getString("site").trim() : "";
        if (site.isEmpty()) throw new ApiException(ApiException.Type.MISSING_PARAMETER, "site");
        site = site.toLowerCase(java.util.Locale.ROOT);
        long now = System.nanoTime();
        Map<String, String> out = new LinkedHashMap<>();
        for (String what : new String[]{"crawl", "audit"}) {
            Outcomes.Count c = ExtensionGate.OUTCOMES.of(what + " " + site, now);
            out.put(what + ".sent", String.valueOf(c.sent()));
            out.put(what + ".answered", String.valueOf(c.answered()));
            out.put(what + ".failed", String.valueOf(c.failed()));
            out.put(what + ".streak", String.valueOf(c.streak()));
        }
        return new ApiResponseSet<>(VIEW_OUTCOMES, out);
    }

    private static int number(JSONObject params, String key) throws ApiException {
        try {
            return params.containsKey(key) && !params.getString(key).isBlank() ? Integer.parseInt(params.getString(key).trim()) : 0;
        } catch (RuntimeException e) {
            throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, key);
        }
    }

    /**
     * The rules of a scan as they stand, and the steps, rule names and
     * addresses the caller has not had: it says how many of each it holds.
     */
    private ApiResponse ruleSteps(JSONObject params) throws ApiException {
        int id;
        try {
            id = Integer.parseInt(params.getString("scanId").trim());
        } catch (RuntimeException e) {
            throw new ApiException(ApiException.Type.ILLEGAL_PARAMETER, "scanId");
        }
        org.zaproxy.zap.extension.ascan.ExtensionActiveScan ext = org.parosproxy.paros.control.Control.getSingleton()
                .getExtensionLoader().getExtension(org.zaproxy.zap.extension.ascan.ExtensionActiveScan.class);
        org.zaproxy.zap.extension.ascan.ActiveScan scan = ext == null ? null : ext.getScan(id);
        if (scan == null) throw new ApiException(ApiException.Type.DOES_NOT_EXIST, "scanId");
        try {
            RuleWatch watch = RuleWatch.of(scan);
            RuleSteps.Batch b = watch.steps.after(number(params, "after"), number(params, "names"), number(params, "addresses"), STEPS);
            Map<String, String> out = new LinkedHashMap<>();
            out.put("rules", watch.rules(scan));
            out.put("steps", b.steps());
            out.put("names", b.names());
            out.put("addresses", b.addresses());
            out.put("next", String.valueOf(b.next()));
            out.put("more", b.more() ? "1" : "0");
            return new ApiResponseSet<>(VIEW_RULE_STEPS, out);
        } catch (RuntimeException e) {
            throw new ApiException(ApiException.Type.INTERNAL_ERROR, String.valueOf(e));
        }
    }

    /**
     * The requests recorded after the one numbered {@code after}, oldest
     * first, at most {@code count} of them, each as the engine's own listing
     * gives it. The last item is not a request: it says where the caller is
     * now ("next", the number of the last record looked at), how many records
     * could not be read and were passed over ("skipped"), and whether there
     * are more to ask for ("more").
     */
    private ApiResponse messages(JSONObject params) throws ApiException {
        int after = number(params, "after");
        int most = number(params, "count");
        if (most <= 0) most = 500;
        try {
            org.parosproxy.paros.db.TableHistory table = Model.getSingleton().getDb().getTableHistory();
            long session = Model.getSingleton().getSession().getSessionId();
            // By number, one read each: the engine's listing of the numbers left names all of them every time (see RecordWalk).
            RecordWalk.Walk<ApiResponse> walk = RecordWalk.after(after, table.lastIndex(), most, id -> {
                org.parosproxy.paros.db.RecordHistory r = table.read(id);
                if (r == null || r.getSessionId() != session) return null;
                return org.zaproxy.zap.extension.api.ApiResponseConversionUtils.httpMessageToSet(id, r.getHistoryType(), r.getHttpMessage());
            });
            org.zaproxy.zap.extension.api.ApiResponseList out = new org.zaproxy.zap.extension.api.ApiResponseList(VIEW_MESSAGES);
            for (ApiResponse item : walk.found()) out.addItem(item);
            int next = walk.next(), skipped = walk.skipped();
            boolean more = walk.more();
            Map<String, String> mark = new LinkedHashMap<>();
            mark.put("next", String.valueOf(next));
            mark.put("skipped", String.valueOf(skipped));
            mark.put("more", more ? "1" : "0");
            out.addItem(new ApiResponseSet<>("mark", mark));
            return out;
        } catch (Exception e) {
            throw new ApiException(ApiException.Type.INTERNAL_ERROR, String.valueOf(e));
        }
    }
}
