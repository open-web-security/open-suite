package opensuite.gate;

import org.parosproxy.paros.core.scanner.AbstractAppParamPlugin;
import org.parosproxy.paros.core.scanner.Alert;
import org.parosproxy.paros.core.scanner.Category;
import org.parosproxy.paros.core.scanner.Plugin;
import org.parosproxy.paros.network.HttpMessage;

import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * An audit check for server-side parameter pollution: a value that the server puts into another request of its own, to
 * a service behind it, without encoding it. See {@link Pollution} for how a response that changed because of the
 * character is told from one that changed because of a word.
 *
 * <p>Each insertion point is tried with {@code #} (which would end the value early) and, unless the audit is at its
 * lowest strength, {@code &} and a parameter of its own (which would add one), against the request as it was, the value
 * with plain text after it and the value with a harmless odd character after it (a page that refuses every odd character
 * is a form, not a server building a request). That is seven requests besides the original, five at the lowest strength,
 * and fewer when the page is not steady.
 */
public class PollutionScanRule extends AbstractAppParamPlugin {

    /** The rule's number. Outside those of the engine's own rules. */
    public static final int ID = 100100;

    @Override public int getId() { return ID; }

    @Override public String getName() { return "Possible server-side parameter pollution"; }

    @Override public String getDescription() {
        return "A value sent to the application seems to be put into another request, to a service behind it, without being encoded: "
                + "a character in it that has a meaning in a query string changed the response in a way that plain text did not. "
                + "An attacker could end the value early, or add parameters of their own, and change what the service behind is asked.";
    }

    @Override public String getSolution() {
        return "Encode every value that is put into a request to another service, with the encoding of the place it goes to, and "
                + "check it against what is expected before it is used. Never build a query string or a path by adding text together.";
    }

    @Override public String getReference() {
        return "https://owasp.org/www-project-web-security-testing-guide/latest/4-Web_Application_Security_Testing/07-Input_Validation_Testing/04-Testing_for_HTTP_Parameter_Pollution";
    }

    @Override public int getRisk() { return Alert.RISK_LOW; }

    @Override public int getCategory() { return Category.INJECTION; }

    @Override public int getCweId() { return 235; }

    @Override public int getWascId() { return 20; }

    @Override public String[] getDependency() { return null; }

    /** A word that is not in the page: eight letters, so that its echo can be taken out of what comes back. */
    private static String word() {
        StringBuilder sb = new StringBuilder("zq");
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < 8; i++) sb.append((char) ('a' + r.nextInt(26)));
        return sb.toString();
    }

    /** The response to the original request with {@code value} in the point, or null when it could not be had. */
    private Pollution.Shape send(String param, String value, HttpMessage[] kept, String... erase) {
        if (isStop()) return null;
        HttpMessage m = getNewMsg();
        setParameter(m, param, value);
        try { sendAndReceive(m, false); }
        catch (IOException e) { return null; }
        kept[0] = m;
        return Pollution.shape(m.getResponseHeader().getStatusCode(), m.getResponseHeader().getHeader("Content-Type"),
                m.getResponseBody().toString(), erase);
    }

    @Override public void scan(HttpMessage msg, String param, String value) {
        HttpMessage[] last = new HttpMessage[1];
        // The message given here is the one to be changed; the original, with its response, is the scan's.
        HttpMessage original = getBaseMsg();
        Pollution.Shape base = Pollution.shape(original.getResponseHeader().getStatusCode(), original.getResponseHeader().getHeader("Content-Type"),
                original.getResponseBody().toString());
        Pollution.Shape base2 = send(param, value, last);
        if (base2 == null || !base.sameAs(base2)) return;           // the page is not steady: nothing can be told from it
        String[] w = new String[8];
        for (int i = 0; i < w.length; i++) w[i] = word();
        Pollution.Shape control = send(param, value + w[0], last, w[0]);
        if (control == null || !control.sameAs(base)) return;       // plain text already changes it
        Pollution.Shape odd = send(param, value + "!" + w[1], last, "!" + w[1], w[1]);
        if (odd == null) return;
        Pollution.Shape[] steady = { base, base2, control, odd };
        probe(param, value, "truncation", "#", new String[] { "#" + w[2], "#" + w[3] }, steady, last);
        if (getAttackStrength() == Plugin.AttackStrength.LOW) return;
        probe(param, value, "injection", "&", new String[] { "&" + w[4] + "=" + w[5], "&" + w[6] + "=" + w[7] }, steady, last);
    }

    /** Send the two probes of one kind, and raise an alert when they are told apart from the original and the plain text. */
    private void probe(String param, String value, String kind, String mark, String[] after, Pollution.Shape[] steady, HttpMessage[] last) {
        Pollution.Shape one = send(param, value + after[0], last, concat(Pollution.forms(after[0]), Pollution.forms(after[1])));
        HttpMessage sent = last[0];
        Pollution.Shape two = send(param, value + after[1], last, concat(Pollution.forms(after[0]), Pollution.forms(after[1])));
        Pollution.Finding f = Pollution.judge(kind, steady[0], steady[1], steady[2], steady[3], one, two);
        if (f == null) return;
        newAlert().setConfidence(Alert.CONFIDENCE_LOW).setParam(param).setAttack(value + after[0])
                .setOtherInfo((kind.startsWith("i") ? "An " : "A ") + kind + " probe, with " + mark + " after the value, changed the response, and the same value with plain text after it did not: "
                        + f.detail() + ".")
                .setMessage(sent).raise();
    }

    private static String[] concat(String[] a, String[] b) {
        String[] out = new String[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        java.util.Arrays.sort(out, (x, y) -> y.length() - x.length());
        return out;
    }
}
