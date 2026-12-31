package osertsuite.gate;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Moving a parameter from one place of a request to another with a payload as its value: from the query string, the form
 * body or the cookies, to either of the other two.
 *
 * <p>An application often reads a parameter from more than one place, and a filter that guards one place may not guard the
 * others. Each audit rule puts its payloads in the places a request has; this lets the same payloads be put in the other
 * places too: the parameter {@code id=7} of a query becomes a body parameter {@code id=<payload>}, the query no longer
 * having it. What is not moved stays exactly as it was written: a parameter with no value stays without one, and nothing
 * else is reordered or normalised.
 *
 * <p>This class knows nothing of the engine: a request is given as the three texts that hold parameters ({@link Parts}), and
 * the answer is the three texts of the request with the parameter moved.
 */
public final class Relocation {

    private Relocation() {}

    /** The places a parameter can be in. */
    public enum Place { QUERY, BODY, COOKIE }

    /** One parameter: its name and its value, as written in the place it is in (escaped as that place escapes). */
    public record Pair(String name, String value) {}

    /**
     * What holds a request's parameters: the query string as written (without the {@code ?}), the body, and the value of the
     * {@code Cookie} header. {@code bodyIsForm} says the body is a form ({@code application/x-www-form-urlencoded}) or can
     * become one: a request with no body that has a method with a body.
     */
    public record Parts(String query, String body, String cookie, boolean bodyIsForm) {
        public Parts with(Place place, String text) {
            return switch (place) {
                case QUERY -> new Parts(text, body, cookie, bodyIsForm);
                case BODY -> new Parts(query, text, cookie, bodyIsForm);
                case COOKIE -> new Parts(query, body, text, bodyIsForm);
            };
        }

        String of(Place place) {
            String text = switch (place) { case QUERY -> query; case BODY -> bodyIsForm ? body : ""; case COOKIE -> cookie; };
            return text == null ? "" : text;
        }
    }

    /** The most parameters a place may have for any of them to be moved: a request with more has none moved, so a huge body is not made into thousands of points. */
    public static final int MOST_PAIRS = 200;

    /**
     * Whether a request's body is a form to read and write, or can become one: it says it is ({@code application/x-www-form-urlencoded})
     * and has content or a method that has a body, or it says nothing, is empty and has a method that has a body (POST, PUT, PATCH). A body
     * that is encoded (compressed) is never one.
     */
    public static boolean formBody(String contentType, boolean encoded, String method, boolean bodyEmpty) {
        if (encoded) return false;
        boolean canHoldBody = "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method);
        if (contentType == null) return bodyEmpty && canHoldBody;
        return contentType.strip().toLowerCase(java.util.Locale.ROOT).startsWith("application/x-www-form-urlencoded") && (!bodyEmpty || canHoldBody);
    }

    /** Whether a parameter can be moved to a place: the body only when it is a form, or can become one. */
    public static boolean accepts(Parts parts, Place to) { return to != Place.BODY || parts.bodyIsForm(); }

    private static String separator(Place place) { return place == Place.COOKIE ? "; " : "&"; }

    /** The pieces of a place as written, in order, without the blank ones. */
    private static List<String> pieces(Parts parts, Place place) {
        List<String> out = new ArrayList<>();
        String text = parts.of(place);
        if (text.isEmpty()) return out;
        for (String piece : text.split(place == Place.COOKIE ? ";" : "&")) {
            String p = place == Place.COOKIE ? piece.strip() : piece;
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    private static String nameOf(String piece) {
        int eq = piece.indexOf('=');
        return eq < 0 ? piece : piece.substring(0, eq);
    }

    private static Pair pairOf(String piece) {
        int eq = piece.indexOf('=');
        return eq < 0 ? new Pair(piece, "") : new Pair(piece.substring(0, eq), piece.substring(eq + 1));
    }

    /**
     * The parameters of a place, in order: those with a name. Empty when the place has more than {@link #MOST_PAIRS}, whose
     * parameters are not moved.
     */
    public static List<Pair> read(Parts parts, Place place) {
        List<Pair> out = new ArrayList<>();
        List<String> pieces = pieces(parts, place);
        if (pieces.size() > MOST_PAIRS) return out;
        for (String piece : pieces) if (!nameOf(piece).isEmpty()) out.add(pairOf(piece));
        return out;
    }

    /**
     * The request's parts with the {@code index}th parameter of {@code from} (as {@link #read} lists them) taken out of it and put at
     * the end of {@code to} with the payload as its value, or {@code null} when that cannot be done: no such parameter, the same
     * place, a body that cannot hold a form, or a place with too many parameters. A parameter of the destination with the same name
     * is replaced by it. Everything else is as it was written.
     *
     * @param payload the payload as the destination writes a value: {@link #forForm} for the query and the form body, {@link
     *                #forCookie} for a cookie
     */
    public static Parts move(Parts parts, Place from, Place to, int index, String payload) {
        if (from == to || !accepts(parts, to)) return null;
        List<String> source = pieces(parts, from), target = pieces(parts, to);
        if (source.size() > MOST_PAIRS || target.size() > MOST_PAIRS) return null;
        int at = -1;
        for (int i = 0, seen = 0; i < source.size(); i++) {
            if (nameOf(source.get(i)).isEmpty()) continue;
            if (seen++ == index) { at = i; break; }
        }
        if (at < 0) return null;
        String name = nameOf(source.remove(at));
        // A name keeps its meaning where it goes: a cookie's is text, a query's or a form's is escaped.
        String written = to == Place.COOKIE ? forCookie(decode(name)) : from == Place.COOKIE ? forForm(name) : name;
        String wanted = to == Place.COOKIE ? decode(name) : from == Place.COOKIE ? name : decode(name);
        target.removeIf(piece -> (to == Place.COOKIE ? nameOf(piece) : decode(nameOf(piece))).equals(wanted));
        target.add(written + "=" + payload);
        return parts.with(from, String.join(separator(from), source)).with(to, String.join(separator(to), target));
    }

    /** A value as a query string or a form body holds it. */
    public static String forForm(String raw) { return URLEncoder.encode(raw, StandardCharsets.UTF_8); }

    /**
     * A value as a cookie holds it: what would end the cookie or break the header (a semicolon, a control character, a byte
     * outside ASCII) is written as an escape, and nothing else is changed, so that a payload reaches the application as it is.
     */
    public static String forCookie(String raw) {
        StringBuilder b = new StringBuilder(raw.length());
        for (byte c : raw.getBytes(StandardCharsets.UTF_8)) {
            int v = c & 0xff;
            if (v < 0x20 || v >= 0x7f || v == ';') b.append('%').append(HEX[v >> 4]).append(HEX[v & 15]);
            else b.append((char) v);
        }
        return b.toString();
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    /** A value or a name as the place held it, with its escapes resolved; text that is not a valid escape is as it was. */
    public static String decode(String escaped) {
        try { return URLDecoder.decode(escaped, StandardCharsets.UTF_8); }
        catch (IllegalArgumentException e) { return escaped; }
    }
}
