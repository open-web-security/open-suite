package opensuite.gate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server-side parameter pollution: when a value goes on to another request the server makes, a character in it that has
 * a meaning in a query string ends the value early ({@code #}) or adds a parameter to the request ({@code &}). That
 * cannot be seen in the response as such, only in a response that changes <em>because of</em> the character and not
 * because of the text after it.
 *
 * <p>So a probe is judged against three others: the request as it was, twice (is the page steady?), the same value with
 * plain text after it (does any change to the value change the page?) and a second probe with other text after the
 * character (does the character, and not the text, do it?). A finding needs the page steady, plain text to leave it as
 * it was, and the two probes to agree on a shape that is not the original's.
 *
 * <p>A response is compared by its <em>shape</em>, not its words: the status, the kind of content, and the keys of JSON
 * or the tags of a page with its size to the nearest doubling. What the probe put into the response (its echo) is taken
 * out first. No class of the engine is used, so that the judgement can be tried without one.
 */
public final class Pollution {

    private Pollution() {}

    /** The most keys or tags kept of one response, and the deepest JSON read: a body made to be slow to read is read to there. */
    static final int MOST_PARTS = 400, MOST_DEPTH = 64;

    /** What a response is, for the comparing of two. */
    public record Shape(int status, String type, String structure) {
        public boolean sameAs(Shape other) {
            return other != null && status == other.status && type.equals(other.type) && structure.equals(other.structure);
        }

        @Override public String toString() { return status + " " + type + " " + structure; }
    }

    /** What was found: the kind of probe and how the response differed. */
    public record Finding(String kind, String detail) {}

    /** Statuses that say a firewall or a limit refused the request, not that the server built another one. */
    private static boolean refusal(int status) { return status == 403 || status == 406 || status == 429; }

    /**
     * The response of the probe as a finding, or null.
     *
     * @param kind    "truncation" or "injection"
     * @param base    the request as it was
     * @param base2   the request as it was, once more
     * @param control the value with plain text after it
     * @param odd     the value with a character that means nothing in a query string, then text
     * @param probe   the value with the character, then text
     * @param probe2  the same, with other text
     */
    public static Finding judge(String kind, Shape base, Shape base2, Shape control, Shape odd, Shape probe, Shape probe2) {
        if (base == null || base2 == null || control == null || odd == null || probe == null || probe2 == null) return null;
        if (!base.sameAs(base2)) return null;
        if (!control.sameAs(base)) return null;
        if (!probe.sameAs(probe2)) return null;
        if (probe.sameAs(base)) return null;
        if (refusal(probe.status())) return null;
        // A page that answers any odd character this way (a form that refuses everything but letters) is not building another request.
        if (probe.sameAs(odd)) return null;
        return new Finding(kind, describe(base, probe));
    }

    /** How a shape differs from another, in a sentence. */
    public static String describe(Shape was, Shape now) {
        if (was.status() != now.status()) return "the status went from " + was.status() + " to " + now.status();
        if (!was.type().equals(now.type())) return "the content went from " + was.type() + " to " + now.type();
        return "the shape of the response changed: " + clip(was.structure()) + " became " + clip(now.structure());
    }

    private static String clip(String s) { return s.length() <= 120 ? s : s.substring(0, 117) + "..."; }

    /**
     * What a probe added to the value, and the forms it may come back in, longest first, so that what is left of the
     * page is the page: the character is taken out with the words, whether the page gave it back as it was, encoded or escaped.
     */
    public static String[] forms(String after) {
        List<String> out = new ArrayList<>();
        String encoded = after.replace("#", "%23").replace("&", "%26").replace("=", "%3D");
        String escaped = after.replace("&", "&amp;");
        for (String form : new String[] { after, encoded, escaped, after.replace("#", "").replace("&", "").replace("=", " ") }) {
            if (!form.isEmpty() && !out.contains(form)) out.add(form);
        }
        out.sort((x, y) -> y.length() - x.length());
        return out.toArray(new String[0]);
    }

    /** The shape of a response; {@code erase} is what the probe sent, wherever the page gave it back. */
    public static Shape shape(int status, String contentType, String body, String... erase) {
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        int semi = type.indexOf(';');
        type = (semi < 0 ? type : type.substring(0, semi)).trim();
        String text = body == null ? "" : body;
        for (String e : erase) if (e != null && !e.isEmpty()) text = text.replace(e, "");
        String trimmed = text.stripLeading();
        String structure;
        if (type.contains("json") || trimmed.startsWith("{") || trimmed.startsWith("[")) {
            String keys = jsonKeys(trimmed);
            structure = keys != null ? "keys " + keys : markup(text);
        } else {
            structure = markup(text);
        }
        return new Shape(status, type, structure);
    }

    private static final Pattern TAG = Pattern.compile("<([a-zA-Z][a-zA-Z0-9-]*)");

    /** The tags a page has, and its size to the nearest doubling. */
    private static String markup(String text) {
        TreeSet<String> tags = new TreeSet<>();
        Matcher m = TAG.matcher(text.length() > 400_000 ? text.substring(0, 400_000) : text);
        while (m.find() && tags.size() < MOST_PARTS) tags.add(m.group(1).toLowerCase(Locale.ROOT));
        return "tags " + String.join(",", tags) + " size " + (32 - Integer.numberOfLeadingZeros(text.length()));
    }

    /** The key paths of a JSON text, sorted and without repeats, or null when it is not read as JSON. */
    private static String jsonKeys(String s) {
        TreeSet<String> keys = new TreeSet<>();
        String[] at = new String[MOST_DEPTH + 2];     // the key last read at each depth: the path of what is inside it
        int depth = 0, n = s.length();
        boolean any = false;
        String pending = null;          // a string just read, that a colon may make a key
        for (int i = 0; i < n && keys.size() < MOST_PARTS; i++) {
            char c = s.charAt(i);
            if (c == '"') {
                int j = i + 1;
                StringBuilder sb = new StringBuilder();
                while (j < n && s.charAt(j) != '"') {
                    if (s.charAt(j) == '\\' && j + 1 < n) j++;
                    if (sb.length() < 200) sb.append(s.charAt(j));
                    j++;
                }
                if (j >= n) return any ? String.join("|", keys) : null;   // not finished: what was read is what there is
                pending = sb.toString();
                i = j;
            } else if (c == ':' && pending != null) {
                StringBuilder path = new StringBuilder();
                for (int d = 1; d < depth; d++) if (at[d] != null) path.append(at[d]).append('.');
                keys.add(path + pending);
                at[depth] = pending;
                any = true;
                pending = null;
            } else if (c == '{' || c == '[') {
                if (++depth > MOST_DEPTH) return String.join("|", keys);
                at[depth] = null;
                pending = null;
            } else if (c == '}' || c == ']') {
                at[depth] = null;
                if (depth > 0) depth--;
                pending = null;
            } else if (c == ',') {
                pending = null;
            }
        }
        return any ? String.join("|", keys) : "size " + (32 - Integer.numberOfLeadingZeros(n));
    }
}
