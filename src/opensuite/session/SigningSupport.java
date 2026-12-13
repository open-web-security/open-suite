package opensuite.session;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** What the request signatures have in common: percent-encoding, name=value pairs, and the hashes. */
final class SigningSupport {
    private SigningSupport() {}

    /** The name=value pairs of a query or form body, each side decoded and encoded again the way the schemes sign them. */
    static List<String[]> pairs(String s) {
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

    static String decode(String s) {
        try { return URLDecoder.decode(s, StandardCharsets.UTF_8); } catch (IllegalArgumentException e) { return s; }
    }

    /** The path and query of a request target, as an origin server sees it: an absolute-form target loses its scheme and host. */
    static String pathAndQuery(String target) {
        if (!(target.regionMatches(true, 0, "http://", 0, 7) || target.regionMatches(true, 0, "https://", 0, 8))) return target;
        int start = target.indexOf("//") + 2;
        int slash = target.indexOf('/', start), query = target.indexOf('?', start);
        if (query >= 0 && (slash < 0 || query < slash)) return "/" + target.substring(query);   // http://host?x has no path
        return slash < 0 ? "/" : target.substring(slash);
    }

    /**
     * The body the server reads: the bytes after the headers, and for a chunked message those with the chunk framing taken off.
     * Null when the message says it is chunked and the framing is not valid.
     */
    static byte[] payload(opensuite.core.HttpMessage req) {
        String coding = req.header("Transfer-Encoding");
        byte[] body = req.body();
        return coding != null && coding.toLowerCase(java.util.Locale.ROOT).contains("chunked") ? dechunk(body) : body;
    }

    /** The data of a chunked body, or null when it is not well formed. Trailers after the last chunk are ignored. */
    static byte[] dechunk(byte[] body) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int at = 0;
        while (true) {
            int eol = indexOf(body, (byte) '\n', at);
            if (eol < 0) return null;
            String line = new String(body, at, eol - at, StandardCharsets.ISO_8859_1).strip();
            int semi = line.indexOf(';');
            String hex = (semi < 0 ? line : line.substring(0, semi)).strip();
            if (hex.isEmpty() || hex.length() > 7 || !hex.chars().allMatch(c -> Character.digit(c, 16) >= 0)) return null;
            int size = Integer.parseInt(hex, 16);
            at = eol + 1;
            if (size == 0) return out.toByteArray();
            if (at + size > body.length) return null;
            out.write(body, at, size);
            at += size;
            if (at < body.length && body[at] == '\r') at++;
            if (at >= body.length || body[at] != '\n') return null;
            at++;
        }
    }

    private static int indexOf(byte[] data, byte b, int from) {
        for (int i = from; i < data.length; i++) if (data[i] == b) return i;
        return -1;
    }

    static byte[] sha256(byte[] data) {
        try { return MessageDigest.getInstance("SHA-256").digest(data); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }   // every JDK has it
    }

    static byte[] hmac(byte[] key, String data) { return hmac("HmacSHA256", key, data); }

    static byte[] hmac(String algorithm, byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance(algorithm);
            mac.init(new SecretKeySpec(key, algorithm));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
}
