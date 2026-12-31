package osertsuite.locator;

import osertsuite.core.DeadlineText;
import osertsuite.core.HttpMessage;
import osertsuite.core.LogEntry;
import osertsuite.core.Param;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The searches of the Locator: for text in messages, and for the comments, scripts, references and
 * parameters in them. Pure: it reads the entries it is given and says what it found in each.
 */
public final class LocatorSearch {
    private LocatorSearch() {}

    public enum Type {
        TEXT("Text"), COMMENTS("Comments"), SCRIPTS("Scripts"), REFERENCES("References"), PARAMETERS("Parameters");
        private final String label;
        Type(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** Which parts of a message a text search looks in. */
    public record Parts(boolean requestHeaders, boolean requestBody, boolean responseHeaders, boolean responseBody) {
        public static final Parts ALL = new Parts(true, true, true, true);
    }

    /**
     * What to look for. {@code text} narrows a comment, script or parameter search to what holds it, names the
     * URL a reference search looks for links to, and is what a text search looks for. {@code invert} is for text
     * searches: the items that do not hold it.
     */
    public record Options(Type type, String text, boolean regex, boolean matchCase, boolean invert, Parts parts) {}

    /** An item that matched, how many times, and the first of what was found. */
    public record Hit(LogEntry entry, int count, String preview) {}

    /** How long one regular expression may take on one message's text before it counts as not found. */
    static final long REGEX_LIMIT_MS = 250;
    /** The most items one search keeps; the search says when it stopped there. */
    public static final int MAX_HITS = 10_000;

    /** The bad-regex message, or null when the options can be searched. */
    public static String problem(Options o) {
        if (o.regex() && !o.text().isEmpty()) {
            try { Pattern.compile(o.text()); } catch (PatternSyntaxException e) { return "Not a regular expression: " + e.getDescription(); }
        }
        return null;
    }

    /** Search the items; the ones outside {@code allowed} are not looked at. Stops early when {@code stop} says so or at {@link #MAX_HITS}. */
    public static List<Hit> search(List<LogEntry> items, Options o, Predicate<LogEntry> allowed, BooleanSupplier stop) {
        List<Hit> out = new ArrayList<>();
        Matcher text = matcher(o);
        for (LogEntry e : items) {
            if (stop.getAsBoolean() || out.size() >= MAX_HITS) break;
            if (!allowed.test(e)) continue;
            Hit hit = hit(e, o, text);
            if (hit != null) out.add(hit);
        }
        return out;
    }

    /** The matcher for the text of the options, or null when there is none. Not for use by two threads at once; see {@link #hit}. */
    static Matcher matcher(Options o) {
        if (o.text().isEmpty()) return null;
        int flags = o.matchCase() ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        return (o.regex() ? Pattern.compile(o.text(), flags) : Pattern.compile(Pattern.quote(o.text()), flags)).matcher("");
    }

    /** What the search finds in one item, or null when it finds nothing there (for an inverted text search, when it does find the text). {@code text} is from {@link #matcher}. */
    static Hit hit(LogEntry e, Options o, Matcher text) {
        List<String> found = findings(e, o, text);
        boolean hit = !found.isEmpty();
        if (o.type() == Type.TEXT && o.invert()) return hit ? null : new Hit(e, 0, "");
        return hit ? new Hit(e, found.size(), found.get(0)) : null;
    }

    private static List<String> findings(LogEntry e, Options o, Matcher text) {
        return switch (o.type()) {
            case TEXT -> textMatches(e, o.parts(), text);
            case COMMENTS -> narrowed(comments(e.response()), text);
            case SCRIPTS -> narrowed(scripts(e.response()), text);
            case REFERENCES -> references(e, o);
            case PARAMETERS -> narrowed(parameters(e.request()), text);
        };
    }

    // ---- text

    private static List<String> textMatches(LogEntry e, Parts p, Matcher text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        if (p.requestHeaders() && e.request() != null) scan(e.request().headerText(), text, out);
        if (p.requestBody() && e.request() != null) scan(e.request().bodyText(), text, out);
        if (p.responseHeaders() && e.response() != null) scan(e.response().headerText(), text, out);
        if (p.responseBody() && e.response() != null) scan(e.response().bodyText(), text, out);
        return out;
    }

    private static void scan(String hay, Matcher text, List<String> out) {
        try {
            Matcher m = text.reset(DeadlineText.within(hay, REGEX_LIMIT_MS));
            while (m.find() && out.size() < 1000) out.add(around(hay, m.start(), m.end()));
        } catch (StackOverflowError | DeadlineText.TimeUp e) { /* counts as no more matches */ }
    }

    /** The match with a little of what is around it, on one line. */
    private static String around(String hay, int from, int to) {
        int a = Math.max(0, from - 20), b = Math.min(hay.length(), to + 20);
        return hay.substring(a, b).replaceAll("\\s+", " ").strip();
    }

    /** What was found, kept only when it holds the text; all of it when there is no text. */
    private static List<String> narrowed(List<String> found, Matcher text) {
        if (text == null) return found;
        List<String> out = new ArrayList<>();
        for (String s : found) {
            try { if (text.reset(DeadlineText.within(s, REGEX_LIMIT_MS)).find()) out.add(s); }
            catch (StackOverflowError | DeadlineText.TimeUp e) { /* no match */ }
        }
        return out;
    }

    // ---- comments

    private static final Pattern HTML_COMMENT = Pattern.compile("<!--(.*?)-->", Pattern.DOTALL);
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*(.*?)\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("(?m)(?:^|[\\s;{}])//([^\\r\\n]*)");
    private static final Pattern CODE_BLOCK = Pattern.compile("(?is)<(script|style)\\b[^>]*>(.*?)</\\1\\s*>");

    /** The HTML and XML comments of a response, and the comments in its scripts and style sheets. */
    static List<String> comments(HttpMessage res) {
        List<String> out = new ArrayList<>();
        if (res == null) return out;
        CharSequence body = DeadlineText.within(res.bodyText(), REGEX_LIMIT_MS);
        String kind = res.mimeType();
        try {
            for (Matcher m = HTML_COMMENT.matcher(body); m.find(); ) add(out, m.group(1));
            if (kind.equals("script") || kind.equals("CSS")) {
                code(out, body, kind.equals("CSS"));
            } else {
                for (Matcher m = CODE_BLOCK.matcher(body); m.find(); ) code(out, body.subSequence(m.start(2), m.end(2)), m.group(1).equalsIgnoreCase("style"));
            }
        } catch (StackOverflowError | DeadlineText.TimeUp e) { /* a page built to be slow: what was found so far */ }
        return out;
    }

    private static void code(List<String> out, CharSequence code, boolean css) {
        for (Matcher m = BLOCK_COMMENT.matcher(code); m.find(); ) add(out, m.group(1));
        if (!css) for (Matcher m = LINE_COMMENT.matcher(code); m.find(); ) add(out, m.group(1));
    }

    private static void add(List<String> out, String s) {
        String t = s.strip();
        if (!t.isEmpty()) out.add(t);
    }

    // ---- scripts

    private static final Pattern INLINE_SCRIPT = Pattern.compile("(?is)<script\\b([^>]*)>(.*?)</script\\s*>");
    private static final Pattern SCRIPT_SRC = Pattern.compile("(?is)\\bsrc\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
    private static final Pattern HANDLER = Pattern.compile("(?is)\\bon[a-z]{3,}\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
    private static final Pattern JS_URL = Pattern.compile("(?i)javascript:[^\"'>\\s][^\"'>]*");

    /** The inline scripts, script files, event handlers and javascript: URLs of a response. */
    static List<String> scripts(HttpMessage res) {
        List<String> out = new ArrayList<>();
        if (res == null) return out;
        CharSequence body = DeadlineText.within(res.bodyText(), REGEX_LIMIT_MS);
        try {
            for (Matcher m = INLINE_SCRIPT.matcher(body); m.find(); ) {
                Matcher src = SCRIPT_SRC.matcher(m.group(1));
                if (src.find()) add(out, first(src.group(1), src.group(2), src.group(3)));
                add(out, m.group(2));
            }
            for (Matcher m = HANDLER.matcher(body); m.find(); ) add(out, first(m.group(1), m.group(2)));
            for (Matcher m = JS_URL.matcher(body); m.find(); ) add(out, m.group());
        } catch (StackOverflowError | DeadlineText.TimeUp e) { /* a page built to be slow: what was found so far */ }
        return out;
    }

    private static String first(String... parts) {
        for (String p : parts) if (p != null) return p;
        return "";
    }

    // ---- references

    private static final Pattern LINK = Pattern.compile("(?is)\\b(?:href|src|action|data-src|poster)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
    private static final Pattern ABSOLUTE = Pattern.compile("(?i)https?://[^\\s\"'<>)\\\\]+");

    /** The links of a response that lead to the URL in the options or anything beneath it; every link when there is none. */
    private static List<String> references(LogEntry e, Options o) {
        List<String> out = new ArrayList<>();
        if (e.response() == null) return out;
        CharSequence body = DeadlineText.within(e.response().bodyText(), REGEX_LIMIT_MS);
        URI base = null;
        try { base = URI.create(e.service().url() + (e.request() == null ? "/" : e.request().path())); } catch (RuntimeException ignored) { }
        List<String> links = new ArrayList<>();
        try {
            for (Matcher m = LINK.matcher(body); m.find(); ) links.add(first(m.group(1), m.group(2), m.group(3)).strip());
            for (Matcher m = ABSOLUTE.matcher(body); m.find(); ) links.add(m.group());
        } catch (StackOverflowError | DeadlineText.TimeUp ex) { /* a page built to be slow: the links found so far */ }
        osertsuite.core.GuardedPattern want = o.regex() && !o.text().isBlank()
                ? osertsuite.core.GuardedPattern.compile(o.text(), o.matchCase() ? 0 : Pattern.CASE_INSENSITIVE, REGEX_LIMIT_MS) : null;
        String prefix = o.regex() || o.text().isBlank() ? "" : (o.matchCase() ? o.text().strip() : o.text().strip().toLowerCase(Locale.ROOT));
        for (String link : new java.util.LinkedHashSet<>(links)) {
            if (link.isEmpty() || link.startsWith("#") || link.toLowerCase(Locale.ROOT).startsWith("javascript:")) continue;
            String url = link;
            try { if (base != null && !link.matches("(?i)[a-z][a-z0-9+.-]*:.*")) url = base.resolve(link).toString(); } catch (RuntimeException ignored) { }
            boolean wanted = want != null ? want.find(url)
                    : prefix.isEmpty() || (o.matchCase() ? url : url.toLowerCase(Locale.ROOT)).startsWith(prefix);
            if (wanted) out.add(url);
        }
        return out;
    }

    // ---- parameters

    /** Every parameter of a request, as "kind name=value". */
    static List<String> parameters(HttpMessage req) {
        List<String> out = new ArrayList<>();
        if (req == null) return out;
        for (Param p : req.parameters()) out.add(p.typeLabel() + " " + p.name() + "=" + p.value());
        return out;
    }
}
