package osertsuite.session;

import java.util.List;

/** The request signatures a session rule offers, in the order of the list, and the checks that hold for all of them. */
final class RequestSignatures {
    private RequestSignatures() {}

    private static final List<RequestSignature> ALL = List.of(
            new AwsSigV4Signature(), new OAuth1Signature(false), new OAuth1Signature(true),
            new HawkSignature(), new EdgeGridSignature());

    /** Every signature, in the order they are listed. */
    static List<RequestSignature> all() { return ALL; }

    /** The signature a rule names, or null for none. */
    static RequestSignature of(SessionRule.Sign id) {
        for (RequestSignature s : ALL) if (s.id() == id) return s;
        return null;
    }

    /** What is missing from the credentials a rule is to sign with, or null when they are complete. */
    static String problem(SessionRule.Sign id, RequestSignature.Credentials c) {
        RequestSignature how = of(id);
        if (how == null) return null;
        RequestSignature.Fields f = how.fields();
        if (c.key().isBlank()) return "Enter the " + f.key() + " to sign with.";
        if (c.secret().isEmpty()) return "Enter the " + f.secret() + " to sign with.";
        if ((c.key() + c.secret() + c.region() + c.service() + c.token() + c.tokenSecret()).matches("(?s).*[\\r\\n].*"))
            return "A credential cannot hold a line break.";
        return how.problem(c);
    }
}
