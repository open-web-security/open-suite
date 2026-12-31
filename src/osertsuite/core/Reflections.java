package osertsuite.core;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The request values that come back in the response, for the editor's "Show reflections". A value of the request's query,
 * cookies or body (form, JSON, XML, multipart) is reflected when the response holds it as sent, URL-decoded, or HTML-escaped,
 * the form a page prints it in. Request headers are not parameters and are not looked at. Matching is case-sensitive, and a
 * value under {@value #MIN_LENGTH} characters is left out: a one or two character value is found in every page.
 */
public final class Reflections {
    private Reflections() {}

    public static final int MIN_LENGTH = 3;
    /** The most values reported, and so the most the editor searches for. */
    public static final int MOST_VALUES = 100;
    /** The most parameters looked at; a request with more is read as far as this. */
    public static final int MOST_PARAMETERS = 500;
    /** JSON leaves that every JSON response holds. */
    private static final Set<String> NOISE = Set.of("true", "false", "null");
    /** A value longer than this is not looked for. */
    public static final int MOST_VALUE_LENGTH = 2000;

    /**
     * @return the distinct values found in the response, in the order the request holds them; empty when either message is
     *         missing or empty. Never throws.
     */
    public static List<String> of(HttpMessage request, HttpMessage response) { return of(request, response, StandardCharsets.UTF_8); }

    /**
     * Like {@link #of(HttpMessage, HttpMessage)}, reading the response in the character set the editor shows it in, so that
     * what is reported is what is on the screen.
     */
    public static List<String> of(HttpMessage request, HttpMessage response, java.nio.charset.Charset shownIn) {
        if (request == null || response == null || request.raw().length == 0 || response.raw().length == 0) return List.of();
        List<Param> params;
        try { params = request.parameters(); } catch (RuntimeException e) { return List.of(); }
        if (params.isEmpty()) return List.of();
        String text = new String(response.raw(), shownIn == null ? StandardCharsets.UTF_8 : shownIn);
        Set<String> found = new LinkedHashSet<>();
        int looked = 0;
        for (Param p : params) {
            if (p.type() == Param.Type.HEADER || p.value() == null) continue;
            if (++looked > MOST_PARAMETERS) break;
            if (p.type() == Param.Type.JSON && NOISE.contains(p.value())) continue;
            for (String form : forms(p)) {
                if (found.size() >= MOST_VALUES) return new ArrayList<>(found);
                if (form.length() >= MIN_LENGTH && form.length() <= MOST_VALUE_LENGTH && form.indexOf('\uFFFD') < 0 && text.contains(form)) found.add(form);
            }
        }
        return new ArrayList<>(found);
    }

    /**
     * The forms of a piece of text (such as text selected in the request) that the response holds: as it is, URL-decoded, and
     * HTML-escaped. Empty when the text is shorter than {@value #MIN_LENGTH} characters or longer than {@value #MOST_VALUE_LENGTH}.
     */
    public static List<String> textFound(String value, HttpMessage response, java.nio.charset.Charset shownIn) {
        if (value == null || response == null || response.raw().length == 0) return List.of();
        String text = new String(response.raw(), shownIn == null ? StandardCharsets.UTF_8 : shownIn);
        Set<String> found = new LinkedHashSet<>();
        String decoded = value;
        try { decoded = URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8); }
        catch (IllegalArgumentException badEscape) { decoded = value; }
        for (String form : List.of(value, decoded, escape(decoded)))
            if (form.length() >= MIN_LENGTH && form.length() <= MOST_VALUE_LENGTH && text.contains(form)) found.add(form);
        return new ArrayList<>(found);
    }

    /** The ways a page may print a parameter's value: as sent, decoded, and the decoded value HTML-escaped. */
    private static List<String> forms(Param p) {
        String sent = utf8(p.value());
        List<String> out = new ArrayList<>(4);
        out.add(sent);
        if (p.type() == Param.Type.MULTIPART) sent = sent.replaceAll("[\\r\\n]+$", "");
        else if (p.type() == Param.Type.COOKIE && sent.length() > 1 && sent.startsWith("\"") && sent.endsWith("\"")) sent = sent.substring(1, sent.length() - 1);
        else if (p.type() == Param.Type.JSON) sent = jsonUnescape(sent);
        else if (p.type() == Param.Type.XML) sent = xmlUnescape(sent);
        if (!sent.equals(out.get(0))) out.add(sent);
        String decoded = sent;
        boolean form = p.type() == Param.Type.URL || p.type() == Param.Type.BODY;
        if (form || p.type() == Param.Type.COOKIE) {
            try { decoded = URLDecoder.decode(form ? sent : sent.replace("+", "%2B"), StandardCharsets.UTF_8); }   // a plus is a space in a form, and only there
            catch (IllegalArgumentException badEscape) { decoded = sent; }   // kept as sent
            if (!decoded.equals(sent)) out.add(decoded);
        }
        String escaped = escape(decoded);
        if (!escaped.equals(decoded)) out.add(escaped);
        return out;
    }

    /** A parameter value is read from the message bytes one byte to a character; read as UTF-8 it is what a page shows. */
    private static String utf8(String latin1) {
        for (int i = 0; i < latin1.length(); i++) if (latin1.charAt(i) > 0xFF) return latin1;
        return new String(latin1.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }

    /** A JSON string as the page prints it: the common escapes and \\uXXXX turned into their characters. */
    private static String jsonUnescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) { b.append(c); continue; }
            char n = s.charAt(++i);
            switch (n) {
                case 'n' -> b.append('\n');
                case 't' -> b.append('\t');
                case 'r' -> b.append('\r');
                case 'b' -> b.append('\b');
                case 'f' -> b.append('\f');
                case 'u' -> {
                    try { b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; }
                    catch (RuntimeException e) { b.append("\\u"); }
                }
                default -> b.append(n);   // \" \\ \/
            }
        }
        return b.toString();
    }

    /** XML text or an attribute as the page prints it: the five named entities and numeric ones turned into characters. */
    private static String xmlUnescape(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int semi = c == '&' ? s.indexOf(';', i) : -1;
            if (semi < 0 || semi - i > 10) { b.append(c); continue; }
            String e = s.substring(i + 1, semi);
            String r = switch (e) { case "amp" -> "&"; case "lt" -> "<"; case "gt" -> ">"; case "quot" -> "\""; case "apos" -> "'"; default -> null; };
            if (r == null && e.startsWith("#")) {
                try {
                    int cp = e.startsWith("#x") || e.startsWith("#X") ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
                    r = new String(Character.toChars(cp));
                } catch (RuntimeException bad) { r = null; }
            }
            if (r == null) { b.append(c); continue; }
            b.append(r);
            i = semi;
        }
        return b.toString();
    }

    private static String escape(String s) {
        StringBuilder b = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            String r = switch (c) { case '&' -> "&amp;"; case '<' -> "&lt;"; case '>' -> "&gt;"; case '"' -> "&quot;"; case '\'' -> "&#39;"; default -> null; };
            if (r != null && b == null) { b = new StringBuilder(s.length() + 16); b.append(s, 0, i); }
            if (b != null) { if (r != null) b.append(r); else b.append(c); }
        }
        return b == null ? s : b.toString();
    }
}
