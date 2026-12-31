package osertsuite.session;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;

import static osertsuite.core.Digests.sha256;
import static osertsuite.session.SigningSupport.*;

/** AWS Signature Version 4: Authorization, X-Amz-Date, and for a session token or S3 the headers they imply. */
final class AwsSigV4Signature implements RequestSignature {

    private static final DateTimeFormatter AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    @Override public SessionRule.Sign id() { return SessionRule.Sign.AWS_SIGV4; }
    @Override public String label() { return "AWS Signature V4"; }
    @Override public Fields fields() { return new Fields("access key ID", "secret access key", "AWS region", "AWS service (such as s3)", "session token (optional)", null); }

    @Override public String problem(Credentials c) {
        return c.region().isBlank() || c.service().isBlank() ? "Enter the AWS region and the service to sign for." : null;
    }

    @Override public List<String> credentialHeaders() { return List.of("X-Amz-Security-Token"); }

    /** Sign the request with AWS SigV4: sets Authorization, X-Amz-Date, and for a session token or S3 the headers they imply. */
    @Override public String sign(HttpMessage req, HttpService svc, Credentials c, Instant now, String nonce) {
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
        return "Signed with AWS Signature V4 for " + c.service() + " in " + c.region() + " as " + c.key();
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
}
