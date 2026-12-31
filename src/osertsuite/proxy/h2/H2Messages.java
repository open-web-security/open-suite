package osertsuite.proxy.h2;

import osertsuite.core.Chunked;
import osertsuite.core.HttpMessage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The translation between HTTP/2 messages and the HTTP/1.1 form the rest of the proxy works in.
 *
 * <p>A request is checked against the rules of RFC 9113 section 8 as it is turned into a head: a field
 * that could not be written into an HTTP/1.1 head without changing its meaning (a line break in a
 * value, a space in the path) is refused, never repaired. A response loses the fields that only
 * HTTP/1.1 connections use.
 */
final class H2Messages {
    private H2Messages() {}

    /** Fields that describe an HTTP/1.1 connection and have no meaning on an HTTP/2 one (RFC 9113 section 8.2.2). */
    private static final Set<String> CONNECTION_FIELDS =
            Set.of("connection", "keep-alive", "proxy-connection", "transfer-encoding", "upgrade");

    /** Request methods whose body is announced even when it is empty. */
    private static final Set<String> BODY_METHODS = Set.of("POST", "PUT", "PATCH");

    /** A response ready for HTTP/2: the status, the fields in lower case, and the body with no framing. */
    record Reply(int status, List<String[]> fields, byte[] body) {}

    /**
     * The HTTP/1.1 head of a request, ending in the blank line.
     *
     * @param fields     the decoded header block, pseudo-header fields first
     * @param bodyLength how many bytes the request's body came to
     * @param stream     the stream, for the error that refuses a malformed request
     */
    static byte[] requestHead(List<String[]> fields, long bodyLength, int stream) throws H2Exception {
        String method = null, scheme = null, authority = null, path = null, contentLength = null, host = null;
        List<String[]> regular = new ArrayList<>();
        List<String> cookies = new ArrayList<>();
        int cookieAt = -1;
        boolean pseudoDone = false;
        for (String[] f : fields) {
            String name = f[0], value = f[1];
            checkValue(name, value, stream);
            if (name.startsWith(":")) {
                if (pseudoDone) throw malformed(stream, "a pseudo-header field " + name + " after a regular one");
                switch (name) {
                    case ":method" -> { if (method != null) throw duplicate(stream, name); method = value; }
                    case ":scheme" -> { if (scheme != null) throw duplicate(stream, name); scheme = value; }
                    case ":authority" -> { if (authority != null) throw duplicate(stream, name); authority = value; }
                    case ":path" -> { if (path != null) throw duplicate(stream, name); path = value; }
                    default -> throw malformed(stream, "the request pseudo-header field " + name + " does not exist");
                }
                continue;
            }
            pseudoDone = true;
            checkName(name, stream);
            switch (name) {
                case "cookie" -> { cookies.add(value); if (cookieAt < 0) { cookieAt = regular.size(); regular.add(null); } }
                case "host" -> host = value;
                case "content-length" -> {
                    if (contentLength != null) throw duplicate(stream, name);
                    contentLength = value;
                }
                case "te" -> { if (!"trailers".equalsIgnoreCase(value.strip())) throw malformed(stream, "te is only allowed to say trailers"); }
                default -> {
                    if (CONNECTION_FIELDS.contains(name)) throw malformed(stream, "the connection-specific field " + name);
                    regular.add(new String[]{name, value});
                }
            }
        }
        if (method == null || scheme == null || path == null) throw malformed(stream, "a request needs :method, :scheme and :path");
        if (authority == null) authority = host;
        if (authority == null || authority.isEmpty()) throw malformed(stream, "a request needs :authority or Host");
        checkToken(method, "the method", stream);
        if (method.equals("CONNECT")) throw H2Exception.stream(H2Frames.REFUSED_STREAM, stream, "CONNECT over HTTP/2 is not supported");
        if (!scheme.equals("https")) throw malformed(stream, "the scheme " + scheme + " on a TLS connection");
        if (path.isEmpty()) throw malformed(stream, "an empty :path");
        checkNoSpace(path, "the path", stream);
        // Origin-form only: a path that names a host (absolute-form) would route the request somewhere the tunnel was not opened to.
        if (!path.startsWith("/") && !(path.equals("*") && method.equals("OPTIONS"))) throw malformed(stream, "a :path that is not an origin-form target");
        checkNoSpace(authority, "the authority", stream);
        if (authority.indexOf('@') >= 0) throw malformed(stream, "user information in the authority");
        if (contentLength != null && !sameLength(contentLength, bodyLength)) {
            throw malformed(stream, "content-length " + contentLength + " but " + bodyLength + " bytes of body");
        }

        StringBuilder head = new StringBuilder(256);
        head.append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: ").append(authority).append("\r\n");
        for (String[] f : regular) {
            if (f == null) head.append("Cookie: ").append(String.join("; ", cookies)).append("\r\n");
            else head.append(f[0]).append(": ").append(f[1]).append("\r\n");
        }
        if (bodyLength > 0 || contentLength != null || BODY_METHODS.contains(method)) {
            head.append("Content-Length: ").append(bodyLength).append("\r\n");
        }
        head.append("\r\n");
        return head.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static boolean sameLength(String declared, long actual) {
        if (declared.isEmpty() || declared.length() > 18) return false;
        for (int i = 0; i < declared.length(); i++) if (declared.charAt(i) < '0' || declared.charAt(i) > '9') return false;
        return Long.parseLong(declared) == actual;
    }

    /**
     * An HTTP/1.1 response turned into what HTTP/2 sends.
     *
     * @param raw       the response as the proxy would have written it to an HTTP/1.1 browser
     * @param noBody    true when the request was a HEAD, whose answer carries no body
     */
    static Reply reply(byte[] raw, boolean noBody) throws IOException {
        HttpMessage message = new HttpMessage(raw);
        String line = message.startLine();
        if (!line.startsWith("HTTP/") || line.length() < 12 || line.charAt(8) != ' ') {
            throw new IOException("the answer has no status line");
        }
        int status;
        try { status = Integer.parseInt(line.substring(9, 12)); }
        catch (NumberFormatException e) { throw new IOException("the answer has no status code"); }
        if (status < 200 || status > 999) throw new IOException("the status " + status + " is not a final one");

        List<String> named = new ArrayList<>();
        String connection = message.header("Connection");
        if (connection != null) for (String t : connection.split(",")) named.add(t.strip().toLowerCase(Locale.ROOT));

        List<String[]> fields = new ArrayList<>();
        boolean chunked = false;
        for (String h : message.headerLines()) {
            int colon = h.indexOf(':');
            if (colon <= 0) continue;
            String name = h.substring(0, colon).strip().toLowerCase(Locale.ROOT);
            String value = h.substring(colon + 1).strip();
            if (name.equals("transfer-encoding") && value.toLowerCase(Locale.ROOT).contains("chunked")) chunked = true;
            if (CONNECTION_FIELDS.contains(name) || named.contains(name) || name.equals("te") || name.equals("trailer")) continue;
            if (!isToken(name) || !carryable(value)) continue;
            fields.add(new String[]{name, value});
        }

        byte[] body = message.body();
        if (chunked) {
            body = Chunked.decode(body);
            if (body == null) throw new IOException("the answer's chunked body is malformed");
        }
        if (noBody || status == 204 || status == 304) return new Reply(status, fields, new byte[0]);
        // The data sent must be as long as the length announced, or the browser resets the stream. What the proxy holds is what
        // is sent, and it may differ from what the server announced: an edited response, a rule that changed it, a body cut at the limit.
        String length = String.valueOf(body.length);
        boolean announced = false;
        for (java.util.Iterator<String[]> it = fields.iterator(); it.hasNext(); ) {
            String[] f = it.next();
            if (!f[0].equals("content-length")) continue;
            if (announced) it.remove();   // one length only
            else { f[1] = length; announced = true; }
        }
        if (!announced && chunked) fields.add(new String[]{"content-length", length});
        return new Reply(status, fields, body);
    }

    // ---- checks ----

    private static H2Exception malformed(int stream, String what) {
        return H2Exception.stream(H2Frames.PROTOCOL_ERROR, stream, "malformed request: " + what);
    }

    private static H2Exception duplicate(int stream, String name) { return malformed(stream, name + " twice"); }

    private static void checkValue(String name, String value, int stream) throws H2Exception {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == 0 || c == '\r' || c == '\n') throw malformed(stream, "a line break or NUL in " + name);
        }
    }

    private static void checkName(String name, int stream) throws H2Exception {
        if (!isToken(name)) throw malformed(stream, "the field name '" + name + "' is not valid");
        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) >= 'A' && name.charAt(i) <= 'Z') throw malformed(stream, "the field name " + name + " is not lower case");
        }
    }

    private static void checkToken(String value, String what, int stream) throws H2Exception {
        if (!isToken(value)) throw malformed(stream, what + " is not valid");
    }

    private static void checkNoSpace(String value, String what, int stream) throws H2Exception {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7f) throw malformed(stream, "a space or control character in " + what);
        }
    }

    /** Whether HPACK can carry the value: it may hold no NUL and no line break. */
    private static boolean carryable(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == 0 || c == '\r' || c == '\n') return false;
        }
        return true;
    }

    private static boolean isToken(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
            if (!ok) return false;
        }
        return true;
    }
}
