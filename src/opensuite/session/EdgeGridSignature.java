package opensuite.session;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import static opensuite.session.SigningSupport.hmac;
import static opensuite.session.SigningSupport.sha256;

/**
 * Akamai EdgeGrid (EG1-HMAC-SHA256): Authorization carrying the client and access tokens, a timestamp, a nonce and a signature over the
 * method, scheme, host, path and query, the chosen headers, and for a POST a hash of the first part of its body.
 */
final class EdgeGridSignature implements RequestSignature {

    /** How much of a POST body is hashed, as EdgeGrid's own default says. */
    static final int DEFAULT_MAX_BODY = 131_072;

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HH:mm:ss'+0000'").withZone(ZoneOffset.UTC);

    @Override public SessionRule.Sign id() { return SessionRule.Sign.EDGEGRID; }
    @Override public String label() { return "Akamai EdgeGrid"; }
    @Override public Fields fields() { return new Fields("client token", "client secret", null, "headers to sign (optional, comma-separated)", "access token", null); }

    /** The access token is part of the header, and what is inside the header is separated by semicolons. */
    @Override public String problem(Credentials c) {
        if (c.token().isBlank()) return "Enter the access token to sign with.";
        if (c.key().indexOf(';') >= 0 || c.token().indexOf(';') >= 0) return "The client token and the access token cannot hold a semicolon.";
        return null;
    }

    @Override public String sign(HttpMessage req, HttpService svc, Credentials c, Instant now, String nonce) {
        return sign(req, svc, c, now, nonce, DEFAULT_MAX_BODY);
    }

    /** As {@link #sign(HttpMessage, HttpService, Credentials, Instant, String)}, hashing at most {@code maxBody} bytes of a POST body. */
    String sign(HttpMessage req, HttpService svc, Credentials c, Instant now, String nonce, int maxBody) {
        req.removeHeader("Authorization");
        String timestamp = TIMESTAMP.format(now);
        String unsigned = "EG1-HMAC-SHA256 client_token=" + c.key() + ";access_token=" + c.token() + ";timestamp=" + timestamp + ";nonce=" + nonce + ";";
        String signingKey = Base64.getEncoder().encodeToString(hmac(c.secret().getBytes(StandardCharsets.UTF_8), timestamp));
        String host = req.header("Host") != null ? req.header("Host").strip() : svc.host() + (svc.defaultPort() ? "" : ":" + svc.port());
        String toSign = String.join("\t", req.method().toUpperCase(Locale.ROOT), svc.secure() ? "https" : "http", host,
                SigningSupport.pathAndQuery(req.requestTarget()), canonicalHeaders(req, c.service()), contentHash(req, maxBody), unsigned);
        String signature = Base64.getEncoder().encodeToString(hmac(signingKey.getBytes(StandardCharsets.UTF_8), toSign));
        req.setHeader("Authorization", unsigned + "signature=" + signature);
        return "Signed with Akamai EdgeGrid as " + c.key();
    }

    /** The chosen headers that the request has, in the order they were chosen: lower-case name, a colon, the value with its white space made single spaces. */
    private static String canonicalHeaders(HttpMessage req, String chosen) {
        List<String> out = new ArrayList<>();
        for (String name : chosen.split(",")) {
            String n = name.strip();
            String value = n.isEmpty() ? null : req.header(n);
            if (value != null) out.add(n.toLowerCase(Locale.ROOT) + ":" + value.strip().replaceAll("\\s+", " "));
        }
        return String.join("\t", out);
    }

    /** The hash of a POST body, cut to {@code maxBody} bytes; nothing for an empty body or any other method, which EdgeGrid does not hash. */
    private static String contentHash(HttpMessage req, int maxBody) {
        byte[] body = req.method().equalsIgnoreCase("POST") ? SigningSupport.payload(req) : null;
        if (body == null || body.length == 0) return "";
        return Base64.getEncoder().encodeToString(sha256(Arrays.copyOf(body, Math.min(body.length, maxBody))));
    }
}
