package opensuite.engine;

import opensuite.core.HttpService;
import opensuite.spider.Cdp.JsonValue;

import java.util.ArrayList;
import java.util.List;

/**
 * The engine's alerts as they are raised, each read once.
 *
 * <p>The engine's own listing starts from the first alert on every call and
 * compares each alert with all those before it. Asked every few seconds on an
 * application of some tens of thousands of pages, one call comes to take
 * minutes, and the scan waiting on the engine stops with it. This reads only
 * what is new: Open Suite's add-on names the alerts raised since the last one
 * read, and each is then fetched by its number.
 *
 * <p>An engine whose add-on is older than that is read the old way, the whole
 * listing each time; the caller already passes over the alerts it has had.
 */
public final class AlertFeed {

    /** The add-on version that can name the alerts raised since a given one. */
    public static final int NEEDS_GATE = 3;
    private static final int WHOLE = 100000;

    private final ZapApi api;
    private final String baseurl;
    private int last = -1;
    private boolean more;

    /** @param baseurl the alerts wanted are those on this site; empty for all */
    public AlertFeed(ZapApi api, String baseurl) {
        this.api = api;
        this.baseurl = baseurl == null ? "" : baseurl;
    }

    /**
     * Whether an alert's URL is on this site. A site's address is not a prefix
     * of another's: the alerts of http://10.0.0.10 are not those of
     * http://10.0.0.1, though one address begins with the other, and a
     * neighbour on another port is another site too. The engine names its
     * alerts by the beginning of their addresses, so those it names for a
     * site are told apart here. Where the caller named an address under a
     * site, and not the site itself, the address is matched as it was.
     */
    static boolean onSite(String url, String baseurl) {
        if (baseurl.isEmpty()) return true;
        HttpService site = HttpService.parse(baseurl);
        if (site == null) return true;   // not an address to compare with: left as it was
        if (!namesSite(baseurl)) return url != null && url.startsWith(baseurl);
        return site.equals(url == null ? null : HttpService.parse(url));
    }

    /** Whether the address is a site itself: a host and port, and no path of its own. */
    private static boolean namesSite(String address) {
        int scheme = address.indexOf("://");
        int path = address.indexOf('/', scheme < 0 ? 0 : scheme + 3);
        return path < 0 || path == address.length() - 1;
    }

    /**
     * The next alerts not yet given, oldest first. Where {@link #more()} is
     * then true there are others waiting: call again.
     */
    public synchronized List<JsonValue> next() throws Exception {
        more = false;
        List<JsonValue> out = new ArrayList<>();
        if (api.gateVersion() < NEEDS_GATE) {
            for (JsonValue a : api.alerts(baseurl, 0, WHOLE))
                if (onSite(ZapApi.str(a, "url"), baseurl)) out.add(a);
            return out;
        }
        ZapApi.NewAlerts found = api.alertIdsAfter(last, baseurl);
        if (found.top() < last) {
            // The engine has fewer alerts than were read: it began again. So does this.
            last = -1;
            found = api.alertIdsAfter(last, baseurl);
        }
        for (int id : found.ids()) {
            JsonValue a = api.alert(id);
            // One deleted since it was named is not there to read; one on a
            // neighbour of the site is not the site's, however it was named.
            if (a != null && onSite(ZapApi.str(a, "url"), baseurl)) out.add(a);
        }
        // Moved on only now, so a call that failed part way is made again in full.
        more = found.last() > last && found.last() < found.top();
        last = Math.max(last, found.last());
        return out;
    }

    /** Whether the last call left alerts unread. */
    public synchronized boolean more() { return more; }
}
