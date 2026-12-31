package osertsuite.target;

import osertsuite.core.LogEntry;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How a scan's crawl first reached each page: each page sits under the page whose link led to it (told by the Referer the
 * crawl sent), named by that link's words. A page reached from nowhere the crawl recorded sits at the top, under its host.
 */
final class CrawlPaths {

    /** One page in the paths: its site map node, the page it was first reached from (null at the top), and the link's words. */
    record Step(SiteMap.Node node, SiteMap.Node from, String linkText) {}

    private CrawlPaths() {}

    /** The steps for these crawled pages, in the order the crawl requested them; a page's parent always comes before it. */
    static List<Step> of(List<SiteMap.Node> crawled) {
        List<SiteMap.Node> ordered = new ArrayList<>(crawled);
        ordered.removeIf(n -> n.entry == null);
        ordered.sort(java.util.Comparator.comparingInt(n -> n.entry.number()));
        Map<String, SiteMap.Node> byAddress = new HashMap<>();
        Map<SiteMap.Node, Integer> order = new IdentityHashMap<>();
        for (SiteMap.Node n : ordered) {
            byAddress.putIfAbsent(address(n.entry.url()), n);
            order.put(n, order.size());
        }
        List<Step> out = new ArrayList<>();
        for (SiteMap.Node n : ordered) {
            String referer = n.entry.request() == null ? null : n.entry.request().header("Referer");
            SiteMap.Node from = referer == null ? null : byAddress.get(address(referer));
            // Only a page requested before it can have led to it; anything else is a top-level start.
            if (from == n || from == null || order.get(from) >= order.get(n)) from = null;
            out.add(new Step(n, from, from == null ? null : linkText(from.entry, n.entry.url())));
        }
        return out;
    }

    /** An address without its fragment, for telling pages apart. */
    static String address(String url) {
        if (url == null) return "";
        int hash = url.indexOf('#');
        return hash < 0 ? url : url.substring(0, hash);
    }

    private static final Pattern ANCHOR = Pattern.compile("(?is)<a\\b[^>]*?\\bhref\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))[^>]*>(.*?)</a\\s*>");
    private static final Pattern TAG = Pattern.compile("(?s)<[^>]*>");

    /** The words of the first link on {@code page} that leads to {@code target}, or null when none does or it has no words. */
    static String linkText(LogEntry page, String target) {
        if (page == null || page.response() == null) return null;
        String want = address(target);
        URI base;
        try { base = URI.create(address(page.url())); } catch (RuntimeException e) { return null; }
        CharSequence body = osertsuite.core.DeadlineText.within(page.response().bodyText(), 250);
        try {
            for (Matcher m = ANCHOR.matcher(body); m.find(); ) {
                String href = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
                String resolved;
                try { resolved = address(base.resolve(href.strip().replace("&amp;", "&")).toString()); } catch (RuntimeException e) { continue; }
                if (!resolved.equals(want) && !resolved.toLowerCase(Locale.ROOT).equals(want.toLowerCase(Locale.ROOT))) continue;
                String words = TAG.matcher(m.group(4)).replaceAll(" ").replace("&amp;", "&").replace("&nbsp;", " ").replaceAll("\\s+", " ").strip();
                return words.isEmpty() ? null : words;
            }
        } catch (StackOverflowError | osertsuite.core.DeadlineText.TimeUp e) {
            // A page built to be slow: no words for this link.
        }
        return null;
    }
}
