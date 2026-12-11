package opensuite.session;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.StringJoiner;

/**
 * The "apply authentication" action of a session rule: puts a rule's credentials on a request, replacing
 * what the request already had under the same header or parameter. Pure: it knows nothing of rules' hosts or tools.
 */
final class Authentication {
    private Authentication() {}

    /** Put the credentials on the request. Returns what was done, secret masked, for the tracer; null when the rule applies none. */
    static String apply(HttpMessage req, HttpService svc, SessionRule r) {
        String user = text(r.authUser), secret = text(r.authSecret), name = text(r.authName).strip();
        SessionRule.Auth how = r.auth();
        if (how == SessionRule.Auth.NONE) return null;
        if (secret.isEmpty()) return "Authentication not applied: no " + (how == SessionRule.Auth.BASIC ? "password" : "token or key") + " is set";
        if (hasBreak(user) || hasBreak(secret) || hasBreak(name)) return "Authentication not applied: a credential holds a line break";
        switch (how) {
            case BASIC -> {
                req.setHeader("Authorization", "Basic " + Base64.getEncoder().encodeToString((user + ":" + secret).getBytes(StandardCharsets.UTF_8)));
                return "Set Authorization: Basic for user '" + user + "'";
            }
            case BEARER -> {
                req.setHeader("Authorization", "Bearer " + secret.strip());
                return "Set Authorization: Bearer ****";
            }
            case API_KEY_HEADER -> {
                if (name.isEmpty()) return "Authentication not applied: no header name is set";
                req.setHeader(name, secret);
                return "Set header " + name + ": ****";
            }
            case API_KEY_QUERY -> {
                if (name.isEmpty()) return "Authentication not applied: no parameter name is set";
                req.setRequestTarget(withParameter(req.requestTarget(), name, secret));
                return "Set query parameter " + name + "=****";
            }
            default -> { return null; }
        }
    }

    /**
     * The "sign request" action of a session rule: computes the rule's signature over the request as it now stands
     * and puts it on, replacing an earlier one. Returns what was done, secret masked, for the tracer; null when the rule signs nothing.
     */
    static String sign(HttpMessage req, HttpService svc, SessionRule r) {
        SessionRule.Sign how = r.sign();
        if (how == SessionRule.Sign.NONE) return null;
        String key = text(r.signKey).strip(), secret = text(r.signSecret), region = text(r.signRegion).strip(), service = text(r.signService).strip(),
                token = text(r.signToken).strip(), tokenSecret = text(r.signTokenSecret).strip();
        if (secret.isEmpty()) return "Signature not applied: no secret is set";
        if (hasBreak(key) || hasBreak(secret) || hasBreak(region) || hasBreak(service) || hasBreak(token) || hasBreak(tokenSecret))
            return "Signature not applied: a credential holds a line break";
        if (how == SessionRule.Sign.AWS_SIGV4) {
            if (key.isEmpty() || region.isEmpty() || service.isEmpty()) return "Signature not applied: the access key, region and service are all needed";
            RequestSigner.aws(req, svc, new RequestSigner.Credentials(key, secret, token, "", region, service), Instant.now());
            return "Signed with AWS Signature V4 for " + service + " in " + region + " as " + key;
        }
        if (key.isEmpty()) return "Signature not applied: the consumer key is needed";
        RequestSigner.oauth1(req, svc, new RequestSigner.Credentials(key, secret, token, tokenSecret, "", ""),
                how == SessionRule.Sign.OAUTH1_SHA256, Instant.now(), UUID.randomUUID().toString().replace("-", ""));
        return "Signed with OAuth 1.0a as " + key;
    }

    /** The target with the parameter set to the value: one of that name already there is replaced, all other pairs stay as written. */
    static String withParameter(String target, String name, String value) {
        int hash = target.indexOf('#');
        String tail = hash < 0 ? "" : target.substring(hash);
        String t = hash < 0 ? target : target.substring(0, hash);
        int q = t.indexOf('?');
        String path = q < 0 ? t : t.substring(0, q), query = q < 0 ? "" : t.substring(q + 1);
        StringJoiner pairs = new StringJoiner("&");
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (!decode(eq < 0 ? pair : pair.substring(0, eq)).equals(name)) pairs.add(pair);
        }
        pairs.add(encode(name) + "=" + encode(value));
        return path + "?" + pairs + tail;
    }

    private static String encode(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }

    private static String decode(String s) {
        try { return URLDecoder.decode(s, StandardCharsets.UTF_8); } catch (IllegalArgumentException e) { return s; }
    }

    private static boolean hasBreak(String s) { return s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0; }

    /** A project saved before these fields existed reads them back as null. */
    private static String text(String s) { return s == null ? "" : s; }
}
