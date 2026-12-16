package opensuite.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small Markdown-to-HTML renderer for notes. It knows headings (#..###),
 * paragraphs, bulleted and numbered lists, quotes, fenced code, rules, and
 * inline bold, italic, code and links.
 *
 * <p>Everything typed is HTML-escaped before any markup is added, so a note
 * can never carry a tag, a script or an attribute into the preview. A link
 * becomes clickable only for an http or https address; any other link keeps
 * its text and drops the address.
 */
public final class Markdown {

    private static final Pattern HEADING = Pattern.compile("^(#{1,3})\\s+(.*)$");
    private static final Pattern BULLET = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern NUMBER = Pattern.compile("^\\s*(\\d{1,9})[.)]\\s+(.*)$");
    private static final Pattern RULE = Pattern.compile("^\\s*([-*_])(\\s*\\1){2,}\\s*$");
    private static final Pattern QUOTE = Pattern.compile("^\\s*>\\s?(.*)$");

    // Escaped text is matched, so a '"' or '<' has already become an entity by now.
    private static final Pattern LINK = Pattern.compile("\\[([^\\]\\[]{1,300})]\\(((?:[^()\\s]|\\([^()\\s]{0,200}\\)){1,500})\\)");
    private static final Pattern CODE = Pattern.compile("`([^`]+)`");
    private static final Pattern BOLD = Pattern.compile("\\*\\*([^*]+?)\\*\\*");
    private static final Pattern ITALIC = Pattern.compile("(?<![*\\w])\\*([^*\\s](?:[^*]*[^*\\s])?)\\*(?![*\\w])");

    /** Longest note rendered; the rest is cut so a huge paste cannot stall the screen. */
    public static final int MOST_CHARS = 100_000;

    private Markdown() { }

    /** The HTML for {@code text}, or an empty string for none. */
    public static String toHtml(String text) {
        if (text == null || text.isEmpty()) return "";
        boolean cut = text.length() > MOST_CHARS;
        if (cut) text = text.substring(0, MOST_CHARS);
        StringBuilder out = new StringBuilder();
        String list = null;          // "ul" or "ol" while one is open
        boolean fenced = false;
        StringBuilder code = new StringBuilder();
        StringBuilder para = new StringBuilder();
        StringBuilder quote = new StringBuilder();

        for (String line : text.split("\r?\n", -1)) {
            String lead = line.strip();
            if (!fenced && lead.length() >= 6 && lead.startsWith("```") && lead.endsWith("```")) {
                list = closeList(out, list);
                flush(out, para); flushQuote(out, quote);
                out.append("<pre>").append(escape(lead.substring(3, lead.length() - 3).strip())).append("</pre>");
                continue;
            }
            if (lead.startsWith("```")) {
                if (fenced) {
                    out.append("<pre>").append(escape(trimEnd(code))).append("</pre>");
                    code.setLength(0);
                } else {
                    list = closeList(out, list);
                    flush(out, para); flushQuote(out, quote);
                }
                fenced = !fenced;
                continue;
            }
            if (fenced) { code.append(line).append('\n'); continue; }

            Matcher m;
            if (line.isBlank()) { list = closeList(out, list); flush(out, para); flushQuote(out, quote); continue; }
            if ((m = HEADING.matcher(line)).matches()) {
                list = closeList(out, list);
                flush(out, para); flushQuote(out, quote);
                int n = m.group(1).length();
                out.append("<h").append(n).append('>').append(inline(m.group(2))).append("</h").append(n).append('>');
            } else if (RULE.matcher(line).matches()) {
                list = closeList(out, list);
                flush(out, para); flushQuote(out, quote);
                out.append("<hr>");
            } else if ((m = BULLET.matcher(line)).matches()) {
                list = item(out, para, quote, list, "ul", "<ul>", m.group(1));
            } else if ((m = NUMBER.matcher(line)).matches()) {
                list = item(out, para, quote, list, "ol", "<ol start=\"" + Integer.parseInt(m.group(1)) + "\">", m.group(2));
            } else if ((m = QUOTE.matcher(line)).matches()) {
                list = closeList(out, list);
                flush(out, para);
                if (quote.length() > 0) quote.append("<br>");
                quote.append(inline(m.group(1)));
            } else {
                list = closeList(out, list);
                flushQuote(out, quote);
                if (para.length() > 0) para.append('\n');
                para.append(line.strip());
            }
        }
        if (fenced) out.append("<pre>").append(escape(trimEnd(code))).append("</pre>");   // an unclosed fence still shows
        closeList(out, list);
        flush(out, para); flushQuote(out, quote);
        flushQuote(out, quote);
        if (cut) out.append("<p><i>(The preview stops here: the note is longer than ").append(MOST_CHARS).append(" characters.)</i></p>");
        return out.toString();
    }

    private static String item(StringBuilder out, StringBuilder para, StringBuilder quote, String open, String kind, String openTag, String body) {
        flush(out, para); flushQuote(out, quote);
        if (!kind.equals(open)) {
            closeList(out, open);
            out.append(openTag);
        }
        out.append("<li>").append(inline(body)).append("</li>");
        return kind;
    }

    private static String closeList(StringBuilder out, String open) {
        if (open != null) out.append("</").append(open).append('>');
        return null;
    }

    private static void flushQuote(StringBuilder out, StringBuilder quote) {
        if (quote.length() == 0) return;
        out.append("<blockquote>").append(quote).append("</blockquote>");
        quote.setLength(0);
    }

    private static void flush(StringBuilder out, StringBuilder para) {
        if (para.length() == 0) return;
        out.append("<p>").append(inline(para.toString()).replace("\n", "<br>")).append("</p>");
        para.setLength(0);
    }

    private static String trimEnd(StringBuilder sb) {
        int n = sb.length();
        while (n > 0 && sb.charAt(n - 1) == '\n') n--;
        return sb.substring(0, n);
    }

    private static final Pattern HOLE = Pattern.compile("\u0000(\\d+)\u0000");

    /** Inline markup over text that is escaped first. */
    private static String inline(String raw) {
        String s = escape(raw);
        // Code spans and links are lifted out first, so their insides are not read as markup, and put back in one pass.
        java.util.List<String> held = new java.util.ArrayList<>();
        s = lift(CODE, s, held, m -> "<code>" + m.group(1) + "</code>");
        s = lift(LINK, s, held, Markdown::link);
        s = BOLD.matcher(s).replaceAll("<b>$1</b>");
        s = ITALIC.matcher(s).replaceAll("<i>$1</i>");
        Matcher h = HOLE.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (h.find()) h.appendReplacement(sb, Matcher.quoteReplacement(held.get(Integer.parseInt(h.group(1)))));
        h.appendTail(sb);
        return sb.toString();
    }

    private static String lift(Pattern p, String s, java.util.List<String> held, java.util.function.Function<Matcher, String> f) {
        return replace(p, s, m -> {
            held.add(f.apply(m));
            return "\u0000" + (held.size() - 1) + "\u0000";
        });
    }

    private static String link(Matcher m) {
        String text = m.group(1), url = m.group(2);
        // url is already escaped, so it holds no quote or angle bracket; the address is always shown beside the text.
        boolean web = url.regionMatches(true, 0, "http://", 0, 7) || url.regionMatches(true, 0, "https://", 0, 8);
        return (web ? "<a href=\"" + url + "\">" + text + "</a>" : text) + " <small>(" + url + ")</small>";
    }

    private static String replace(Pattern p, String s, java.util.function.Function<Matcher, String> f) {
        Matcher m = p.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(f.apply(m)));
        m.appendTail(sb);
        return sb.toString();
    }

    private static String escape(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                case '\u0000' -> { }   // the marker used for code spans
                default -> b.append(ch);
            }
        }
        return b.toString();
    }
}
