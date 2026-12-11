package opensuite.session;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/**
 * The request signatures a session rule can compute: AWS Signature Version 4 and OAuth 1.0a (RFC 5849).
 * Pure: the time and the nonce come in as arguments, so the output is the same for the same input, and a
 * request signed again has its earlier signature replaced, never added to.
 */
final class RequestSigner {
    private RequestSigner() {}

    private static final DateTimeFormatter AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    /** A signing identity: the keys, and the AWS region and service. Blank parts are left out. */
    record Credentials(String key, String secret, String token, String tokenSecret, String region, String service) {}

    // ---- AWS Signature Version 4 ----

    /** Sign the request with AWS SigV4: sets Authorization, X-Amz-Date, and for a session token or S3 the headers they imply. */
    static void aws(HttpMessage req, HttpService svc, Credentials c, Instant now) {
        for (String h : new String[]{"Authorization", "X-Amz-Date", "X-Amz-Security-Token", "X-Amz-Content-Sha256"}) req.removeHeader(h);
        String amzDate = AMZ_DATE.format(now), day = amzDate.substring(0, 8);
        boolean s3 = c.service().equals("s3");
        String bodyHash = Bytes.toHex(sha256(req.body()));
        String host = req.header("Host") != null ? req.header("Host").strip() : svc.host() + (svc.defaultPort() ? "" : ":" + svc.port());

        TreeMap<String, String> signed = new TreeMap<>();   // lower-case name -> trimmed value, in the order they are signed
        signed.put("host", host);
        if (req.header("Content-Type") != null) signed.put("content-type", req.header("Content-Type").strip());
        signed.put("x-amz-date", amzDate);
        if (!c.token().isEmpty()) signed.put("x-amz-security-token", c.token());
        if (s3) signed.put("x-amz-content-sha256", bodyHash);

        StringBuilder headers = new StringBuilder();
        signed.forEach((k, v) -> headers.append(k).append(':').append(v.replaceAll("\\s+", " ")).append('\n'));
        String names = String.join(";", signed.keySet());
        String target = req.requestTarget();
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q), query = q < 0 ? "" : target.substring(q + 1);
        String canonical = req.method() + "\n" + canonicalPath(path, s3) + "\n" + canonicalQuery(query) + "\n"
                + headers + "\n" + names + "\n" + bodyHash;

        String scope = day + "/" + c.region() + "/" + c.service() + "/aws4_request";
        String toSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n" + Bytes.toHex(sha256(canonical.getBytes(StandardCharsets.UTF_8)));
        byte[] key = hmac(("AWS4" + c.secret()).getBytes(StandardCharsets.UTF_8), day);
        key = hmac(key, c.region());
        key = hmac(key, c.service());
        key = hmac(key, "aws4_request");
        String signature = Bytes.toHex(hmac(key, toSign));

        req.setHeader("X-Amz-Date", amzDate);
        if (!c.token().isEmpty()) req.setHeader("X-Amz-Security-Token", c.token());
        if (s3) req.setHeader("X-Amz-Content-Sha256", bodyHash);
        req.setHeader("Authorization", "AWS4-HMAC-SHA256 Credential=" + c.key() + "/" + scope + ", SignedHeaders=" + names + ", Signature=" + signature);
    }

    /** The path encoded as SigV4 wants it: each segment decoded and encoded again, and for services other than S3 encoded a second time. */
    private static String canonicalPath(String path, boolean s3) {
        if (path.isEmpty()) return "/";
        StringBuilder out = new StringBuilder();
        String[] segs = path.split("/", -1);
        for (int i = path.startsWith("/") ? 1 : 0; i < segs.length; i++) {
            String once = encode(decode(segs[i]));
            out.append('/').append(s3 ? once : encode(once));
        }
        return out.toString();
    }

    private static String canonicalQuery(String query) {
        List<String[]> pairs = pairs(query);
        pairs.sort(Comparator.<String[], String>comparing(p -> p[0]).thenComparing(p -> p[1]));
        StringBuilder sb = new StringBuilder();
        for (String[] p : pairs) sb.append(sb.length() == 0 ? "" : "&").append(p[0]).append('=').append(p[1]);
        return sb.toString();
    }

    // ---- OAuth 1.0a ----

    /** Sign the request with OAuth 1.0a, HMAC-SHA1 or HMAC-SHA256: sets Authorization, replacing one already there. */
    static void oauth1(HttpMessage req, HttpService svc, Credentials c, boolean sha256, Instant now, String nonce) {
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
    }

    /** scheme://host[:port]/path with the query left off, scheme and host lower-case, a default port left out. */
    private static String baseUrl(HttpMessage req, HttpService svc) {
        String t = req.requestTarget();
        int q = t.indexOf('?');
        String path = q < 0 ? t : t.substring(0, q);
        if (path.regionMatches(true, 0, "http://", 0, 7) || path.regionMatches(true, 0, "https://", 0, 8)) {
            int slash = path.indexOf('/', path.indexOf("//") + 2);
            path = slash < 0 ? "/" : path.substring(slash);
        }
        String host = (req.header("Host") != null ? req.header("Host").strip() : svc.host() + ":" + svc.port()).toLowerCase(Locale.ROOT);
        String dflt = svc.secure() ? ":443" : ":80";
        if (host.endsWith(dflt)) host = host.substring(0, host.length() - dflt.length());
        return svc.protocol() + "://" + host + (path.isEmpty() ? "/" : path);
    }

    // ---- shared ----

    /** The name=value pairs of a query or form body, each side decoded and encoded again the way both schemes sign them. */
    private static List<String[]> pairs(String s) {
        List<String[]> out = new ArrayList<>();
        for (String pair : s.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            out.add(new String[]{encode(decode(eq < 0 ? pair : pair.substring(0, eq))), encode(eq < 0 ? "" : decode(pair.substring(eq + 1)))});
        }
        return out;
    }

    /** RFC 3986 percent-encoding: only letters, digits and - . _ ~ stay as they are. */
    static String encode(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            char ch = (char) (b & 0xff);
            if (ch < 128 && (Character.isLetterOrDigit(ch) || ch == '-' || ch == '.' || ch == '_' || ch == '~')) sb.append(ch);
            else sb.append('%').append(String.format("%02X", b & 0xff));
        }
        return sb.toString();
    }

    private static String decode(String s) {
        try { return URLDecoder.decode(s, StandardCharsets.UTF_8); } catch (IllegalArgumentException e) { return s; }
    }

    private static byte[] sha256(byte[] data) {
        try { return MessageDigest.getInstance("SHA-256").digest(data); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }   // every JDK has it
    }

    private static byte[] hmac(byte[] key, String data) { return hmac("HmacSHA256", key, data); }

    private static byte[] hmac(String alg, byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance(alg);
            mac.init(new SecretKeySpec(key, alg));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
}
