package osertsuite.session;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

import static osertsuite.session.SigningSupport.*;

/** OAuth 1.0a (RFC 5849), signed with HMAC-SHA1 or HMAC-SHA256: Authorization. */
final class OAuth1Signature implements RequestSignature {

    private final boolean sha256;

    OAuth1Signature(boolean sha256) { this.sha256 = sha256; }

    @Override public SessionRule.Sign id() { return sha256 ? SessionRule.Sign.OAUTH1_SHA256 : SessionRule.Sign.OAUTH1; }
    @Override public String label() { return sha256 ? "OAuth 1.0a (HMAC-SHA256)" : "OAuth 1.0a (HMAC-SHA1)"; }
    @Override public Fields fields() { return new Fields("consumer key", "consumer secret", null, null, "access token (optional)", "token secret (optional)"); }

    /** Sign the request with OAuth 1.0a: sets Authorization, replacing one already there. */
    @Override public String sign(HttpMessage req, HttpService svc, Credentials c, Instant now, String nonce) {
        req.removeHeader("Authorization");
        String method = sha256 ? "HMAC-SHA256" : "HMAC-SHA1";
        TreeMap<String, String> oauth = new TreeMap<>();
        oauth.put("oauth_consumer_key", c.key());
        oauth.put("oauth_nonce", nonce);
        oauth.put("oauth_signature_method", method);
        oauth.put("oauth_timestamp", Long.toString(now.getEpochSecond()));
        if (!c.token().isEmpty()) oauth.put("oauth_token", c.token());
        oauth.put("oauth_version", "1.0");

        String target = req.requestTarget();
        int q = target.indexOf('?');
        List<String[]> all = pairs(q < 0 ? "" : target.substring(q + 1));
        String type = req.header("Content-Type");
        if (type != null && type.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")) all.addAll(pairs(req.bodyText()));
        oauth.forEach((k, v) -> all.add(new String[]{encode(k), encode(v)}));
        all.sort(Comparator.<String[], String>comparing(p -> p[0]).thenComparing(p -> p[1]));
        StringBuilder normalized = new StringBuilder();
        for (String[] p : all) normalized.append(normalized.length() == 0 ? "" : "&").append(p[0]).append('=').append(p[1]);

        String base = req.method().toUpperCase(Locale.ROOT) + "&" + encode(baseUrl(req, svc)) + "&" + encode(normalized.toString());
        byte[] key = (encode(c.secret()) + "&" + encode(c.tokenSecret())).getBytes(StandardCharsets.UTF_8);
        oauth.put("oauth_signature", Base64.getEncoder().encodeToString(hmac(sha256 ? "HmacSHA256" : "HmacSHA1", key, base)));

        StringBuilder header = new StringBuilder("OAuth ");
        oauth.forEach((k, v) -> header.append(header.length() > 6 ? ", " : "").append(k).append("=\"").append(encode(v)).append('"'));
        req.setHeader("Authorization", header.toString());
        return "Signed with OAuth 1.0a (" + method + ") as " + c.key();
    }

    /** scheme://host[:port]/path with the query left off, scheme and host lower-case, a default port left out. */
    private static String baseUrl(HttpMessage req, HttpService svc) {
        String t = SigningSupport.pathAndQuery(req.requestTarget());
        int q = t.indexOf('?');
        String path = q < 0 ? t : t.substring(0, q);
        String host = (req.header("Host") != null ? req.header("Host").strip() : svc.host() + ":" + svc.port()).toLowerCase(Locale.ROOT);
        String dflt = svc.secure() ? ":443" : ":80";
        if (host.endsWith(dflt)) host = host.substring(0, host.length() - dflt.length());
        return svc.protocol() + "://" + host + (path.isEmpty() ? "/" : path);
    }
}
