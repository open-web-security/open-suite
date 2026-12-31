package osertsuite.session;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.time.Instant;
import java.util.List;

/**
 * A request signature a session rule can compute. Each scheme is one implementation, listed in {@link RequestSignatures},
 * so a new scheme is a class and a line there (and a name in {@link SessionRule.Sign}), with no change to the rule editor or to how rules run.
 * Pure: the time and the nonce come in as arguments, so the same input gives the same output, and a request signed again
 * has its earlier signature replaced, never added to.
 */
interface RequestSignature {

    /** The keys a rule holds for signing. Blank parts are left out of a signature that does not use them. */
    record Credentials(String key, String secret, String token, String tokenSecret, String region, String service) {}

    /**
     * What each of a rule's signing fields means for a scheme, worded to read in the middle of a sentence ("Enter the access key ID")
     * and capitalised where it is a label; null when the scheme does not use the field. A scheme uses the six fields the rule has,
     * under its own names: Hawk keeps its ext data in the service field.
     */
    record Fields(String key, String secret, String region, String service, String token, String tokenSecret) {}

    /** The name stored in a saved rule. */
    SessionRule.Sign id();

    /** The text in the list of signatures. */
    String label();

    Fields fields();

    /** What is wrong with credentials beyond a missing key or secret, which every scheme needs; null when nothing is. */
    default String problem(Credentials c) { return null; }

    /**
     * Sign the request as it now stands, replacing a signature it already has. The credentials passed the checks of
     * {@link #problem} and hold no line break.
     *
     * @return what was done, with no secret in it, for the rule's trace
     */
    String sign(HttpMessage req, HttpService svc, Credentials c, Instant now, String nonce);

    /** Headers this scheme puts credentials in, whose values must not follow a request to another host. */
    default List<String> credentialHeaders() { return List.of(); }
}
