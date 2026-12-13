package opensuite.session;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;

import static opensuite.session.SigningSupport.hmac;
import static opensuite.session.SigningSupport.sha256;

/**
 * Hawk (HTTP holder-of-key), version 1, with the SHA-256 algorithm: Authorization carrying the key id, a timestamp, a nonce, a hash
 * of the body when there is one, the optional ext data, and a MAC over the request's method, resource, host and port.
 */
final class HawkSignature implements RequestSignature {

    @Override public SessionRule.Sign id() { return SessionRule.Sign.HAWK_SHA256; }
    @Override public String label() { return "Hawk (HMAC-SHA256)"; }
    @Override public Fields fields() { return new Fields("Hawk key ID", "Hawk key", null, "ext data (optional)", null, null); }

    /** The key id and the ext data go between quotes in a header, so neither may hold a quote or a backslash. */
    @Override public String problem(Credentials c) {
        if (hasQuoteOrBackslash(c.key())) return "The Hawk key ID cannot hold a quote or a backslash.";
        if (hasQuoteOrBackslash(c.service())) return "The ext data cannot hold a quote or a backslash.";
        return null;
    }

    private static boolean hasQuoteOrBackslash(String s) { return s.indexOf('"') >= 0 || s.indexOf('\\') >= 0; }

    @Override public String sign(HttpMessage req, HttpService svc, Credentials c, Instant now, String nonce) {
        req.removeHeader("Authorization");
        String ts = Long.toString(now.getEpochSecond());
        String[] hostAndPort = hostAndPort(req, svc);
        byte[] body = SigningSupport.payload(req);
        // A body is hashed; so is an empty one when the method has a body, as a server that checks the payload expects it. A chunked
        // body that cannot be read is left out of the signature, and the trace says so.
        boolean carriesBody = !req.method().equalsIgnoreCase("GET") && !req.method().equalsIgnoreCase("HEAD");
        String hash = body == null || (body.length == 0 && !carriesBody) ? "" : payloadHash(req.header("Content-Type"), body);
        String normalized = "hawk.1.header\n" + ts + "\n" + nonce + "\n" + req.method().toUpperCase(Locale.ROOT) + "\n" + SigningSupport.pathAndQuery(req.requestTarget()) + "\n"
                + hostAndPort[0] + "\n" + hostAndPort[1] + "\n" + hash + "\n" + c.service() + "\n";
        String mac = Base64.getEncoder().encodeToString(hmac(c.secret().getBytes(StandardCharsets.UTF_8), normalized));

        StringBuilder header = new StringBuilder("Hawk id=\"").append(c.key()).append("\", ts=\"").append(ts).append("\", nonce=\"").append(nonce).append('"');
        if (!hash.isEmpty()) header.append(", hash=\"").append(hash).append('"');
        if (!c.service().isEmpty()) header.append(", ext=\"").append(c.service()).append('"');
        header.append(", mac=\"").append(mac).append('"');
        req.setHeader("Authorization", header.toString());
        return "Signed with Hawk as " + c.key() + (body == null ? " (the chunked body could not be read, so it is not hashed)" : "");
    }

    /** The hash of the body as Hawk makes it: SHA-256 over "hawk.1.payload", the content type without its parameters in lower case, and the body, each followed by a line feed. */
    static String payloadHash(String contentType, byte[] body) {
        String type = contentType == null ? "" : contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        in.writeBytes(("hawk.1.payload\n" + type + "\n").getBytes(StandardCharsets.UTF_8));
        in.writeBytes(body);
        in.write('\n');
        return Base64.getEncoder().encodeToString(sha256(in.toByteArray()));
    }

    /** The host in lower case and its port, from the Host header, or from the service when there is none; the port of the scheme when the header has none. */
    private static String[] hostAndPort(HttpMessage req, HttpService svc) {
        String header = req.header("Host");
        String host = header != null ? header.strip() : svc.host() + ":" + svc.port();
        String port = svc.secure() ? "443" : "80";
        int colon = host.lastIndexOf(':');
        boolean ipv6WithoutBrackets = host.indexOf(':') != colon && !host.startsWith("[");   // ::1 has no port: the last group is not one
        if (!ipv6WithoutBrackets && colon > host.lastIndexOf(']') && colon + 1 < host.length() && host.substring(colon + 1).chars().allMatch(Character::isDigit)) {
            port = host.substring(colon + 1);
            host = host.substring(0, colon);
        }
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);   // Hawk names an IPv6 host without its brackets
        return new String[]{host.toLowerCase(Locale.ROOT), port};
    }
}
