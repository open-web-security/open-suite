package opensuite.gate;

import org.parosproxy.paros.core.scanner.AbstractAppParamPlugin;
import org.parosproxy.paros.core.scanner.Alert;
import org.parosproxy.paros.core.scanner.Category;
import org.parosproxy.paros.core.scanner.NameValuePair;
import org.parosproxy.paros.network.HttpMessage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * An audit check for suspicious input transformation, in what a page gives back. See {@link Transformation} for why a
 * word, an escaped character and another word are enough to tell a page that read the escape from one that did not.
 *
 * <p>A value that the page does not give back at all is left after one request. One that it does is sent three or four
 * more times, once for each way of writing a character that its own format does not already read.
 */
public class TransformationScanRule extends AbstractAppParamPlugin {

    /** The rule's number. Outside those of the engine's own rules. */
    public static final int ID = 100101;

    @Override public int getId() { return ID; }

    @Override public String getName() { return "Suspicious input transformation"; }

    @Override public String getDescription() {
        return "A value sent to the application came back as another one: a character written as an escape (a hex or unicode escape, "
                + "a second URL encoding or an HTML entity) was read as the character before the value was used. That is not a "
                + "vulnerability by itself, but what is decoded late is often decoded after it was checked, so a filter that looks at the "
                + "value as it arrived can be passed by writing the same value another way.";
    }

    @Override public String getSolution() {
        return "Decode a value once, as early as there is a reason to, and check and use the decoded value. Do not read escapes in a value "
                + "that is only to be stored or shown.";
    }

    @Override public String getReference() {
        return "https://owasp.org/www-community/Double_Encoding";
    }

    @Override public int getRisk() { return Alert.RISK_INFO; }

    @Override public int getCategory() { return Category.INJECTION; }

    @Override public int getCweId() { return 20; }

    @Override public int getWascId() { return 20; }

    @Override public String[] getDependency() { return null; }

    private static String word() {
        StringBuilder sb = new StringBuilder("zq");
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < 8; i++) sb.append((char) ('a' + r.nextInt(26)));
        return sb.toString();
    }

    /** Where the value was found, as far as what its own format reads. */
    static Transformation.Where whereOf(int type) {
        return switch (type) {
            case NameValuePair.TYPE_QUERY_STRING, NameValuePair.TYPE_POST_DATA, NameValuePair.TYPE_MULTIPART_DATA_PARAM,
                 NameValuePair.TYPE_URL_PATH -> Transformation.Where.FORM;
            case NameValuePair.TYPE_COOKIE, NameValuePair.TYPE_HEADER -> Transformation.Where.HEADER;
            case NameValuePair.TYPE_JSON, NameValuePair.TYPE_GRAPHQL_INLINE -> Transformation.Where.JSON;
            default -> Transformation.Where.OTHER;
        };
    }

    /** The body that comes back with {@code value} in the point, and the message it came with, or null when it could not be had. */
    private HttpMessage send(String param, String value) {
        if (isStop()) return null;
        HttpMessage m = getNewMsg();
        setParameter(m, param, value);
        try { sendAndReceive(m, false); }
        catch (IOException e) { return null; }
        return m;
    }

    @Override public void scan(HttpMessage msg, NameValuePair originalPair) {
        String param = originalPair.getName(), value = originalPair.getValue() == null ? "" : originalPair.getValue();
        String before = word(), after = word();
        HttpMessage plain = send(param, value + before);
        if (plain == null || !Transformation.reflects(plain.getResponseBody().toString(), before)) return;
        List<String> found = new ArrayList<>();
        HttpMessage first = null;
        String attack = null, evidence = null;
        for (Transformation.Probe p : Transformation.probes(before, after, whereOf(originalPair.getType()))) {
            HttpMessage m = send(param, value + p.sent());
            if (m == null) continue;                    // one probe that got no answer does not discard what the others found
            Transformation.Finding f = Transformation.judge(p, m.getResponseBody().toString());
            if (f == null) continue;
            found.add(f.detail());
            if (first == null) { first = m; attack = value + p.sent(); evidence = p.expected(); }
        }
        if (found.isEmpty()) return;
        newAlert().setConfidence(Alert.CONFIDENCE_LOW).setParam(param).setAttack(attack).setEvidence(evidence)
                .setOtherInfo(String.join("; ", found) + ".").setMessage(first).raise();
    }
}
