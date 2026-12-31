package osertsuite.discovery;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the addresses a response points at, so content discovery can follow
 * them the way a browser would. Pure functions of the response: nothing here
 * sends a request.
 *
 * <p>Only addresses on the same host and port are returned, as paths. The query
 * string and fragment are dropped, so a page reached with a hundred different
 * queries is one path. What is read: HTML attributes ({@code href}, {@code src},
 * {@code action} and a few more) and script blocks, scripts, sitemaps, a robots
 * file, and the {@code Location} of a redirect.
 */
public final class LinkExtractor {
    private LinkExtractor() {}

    /** The most of a response body that is read; the rest is ignored. */
    public static final int MAX_BODY = 1 << 20;

    private static final Pattern ATTRIBUTE = Pattern.compile(
            "(?i)\\b(?:href|src|action|formaction|data-src|poster|cite)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    private static final Pattern QUOTED_PATH = Pattern.compile("[\"'`](/[A-Za-z0-9_\\-][\\w\\-./~%@+]*)[\"'`]");
    private static final Pattern ROBOTS_RULE = Pattern.compile("(?im)^[ \\t]*(?:allow|disallow|sitemap)[ \\t]*:[ \\t]*(\\S+)");

    /**
     * The same-site paths {@code response} links to, in order of appearance and
     * each once. {@code path} is the path the response came from, which relative
     * links are resolved against.
     */
    public static List<String> links(HttpMessage response, String path, HttpService site) {
        Set<String> out = new LinkedHashSet<>();
        int status = response.statusCode();
        if (status >= 300 && status < 400) add(out, response.header("Location"), path, site);
        String mime = response.contentType().toLowerCase(Locale.ROOT);
        String body = status >= 200 && status < 300 ? text(response) : "";
        if (mime.contains("html")) {
            each(ATTRIBUTE, body, m -> add(out, first(m), path, site));
            for (String script : between(body, "<script", ">", "</script")) scriptStrings(out, script, path, site);
        } else if (mime.contains("javascript") || mime.contains("ecmascript")) {
            scriptStrings(out, body, path, site);
        } else if (mime.contains("xml")) {
            for (String loc : between(body, "<loc>", "", "</loc>")) add(out, loc, path, site);
        } else if (mime.startsWith("text/plain") && path.endsWith("/robots.txt")) {
            each(ROBOTS_RULE, body, m -> add(out, m.group(1).replaceAll("[*$].*$", ""), path, site));
        }
        return new ArrayList<>(out);
    }

    private static String text(HttpMessage response) {
        byte[] body = response.body();
        int n = Math.min(body.length, MAX_BODY);
        return new String(body, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /**
     * The text of each element that opens with {@code open} (then, when
     * {@code openEnd} is given, up to that character) and ends at {@code close}.
     * Found with index searches, not a pattern, so a page of unclosed tags costs
     * one pass rather than one per tag.
     */
    private static List<String> between(String text, String open, String openEnd, String close) {
        List<String> out = new ArrayList<>();
        String lower = text.toLowerCase(Locale.ROOT);
        int at = 0;
        while ((at = lower.indexOf(open, at)) >= 0) {
            int from = at + open.length();
            if (!openEnd.isEmpty()) {
                int end = lower.indexOf(openEnd, from);
                if (end < 0) break;
                from = end + openEnd.length();
            }
            int to = lower.indexOf(close, from);
            if (to < 0) break;
            out.add(text.substring(from, to));
            at = to + close.length();
        }
        return out;
    }

    private static String first(Matcher m) {
        return m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
    }

    private static void scriptStrings(Set<String> out, String script, String path, HttpService site) {
        each(QUOTED_PATH, script, m -> add(out, m.group(1), path, site));
    }

    private static void each(Pattern p, String text, java.util.function.Consumer<Matcher> action) {
        Matcher m = p.matcher(text);
        while (m.find()) action.accept(m);
    }

    private static void add(Set<String> out, String ref, String path, HttpService site) {
        String p = resolve(ref, path, site);
        if (p != null) out.add(p);
    }

    /** The path {@code ref} names on {@code site} when read from {@code from}, or null when it names something else. */
    static String resolve(String ref, String from, HttpService site) {
        if (ref == null) return null;
        String r = ref.trim().replace(" ", "%20");
        if (r.isEmpty() || r.startsWith("#")) return null;
        try {
            String origin = site.host().contains(":")
                    ? site.protocol() + "://[" + site.host() + "]" + (site.defaultPort() ? "" : ":" + site.port())
                    : site.url();
            URI target = URI.create(origin + escape(from.startsWith("/") ? from : "/" + from)).resolve(r);
            String scheme = target.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
            String host = target.getHost() == null ? null : target.getHost().replaceAll("^\\[|\\]$", "");
            if (host == null || !host.equalsIgnoreCase(site.host())) return null;
            int port = target.getPort() != -1 ? target.getPort() : scheme.equalsIgnoreCase("https") ? 443 : 80;
            if (port != site.port()) return null;
            String p = target.getRawPath();
            if (p == null) return "/";
            // Java leaves ".." segments that climb above the root; a server reads them as the root.
            while (p.startsWith("/../")) p = p.substring(3);
            return p.equals("/..") || p.isEmpty() ? "/" : p;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Percent-encode what a path may not hold, leaving existing escapes alone. */
    private static String escape(String path) {
        StringBuilder sb = new StringBuilder();
        for (byte b : path.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xff);
            if (c < 128 && (Character.isLetterOrDigit(c) || "-._~!$&'()*+,;=:@/%".indexOf(c) >= 0)) sb.append(c);
            else sb.append('%').append(String.format("%02X", b & 0xff));
        }
        return sb.toString();
    }
}
