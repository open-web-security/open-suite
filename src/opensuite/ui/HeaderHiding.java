package opensuite.ui;

import opensuite.core.Settings;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Headers the Pretty view of a message that is only read leaves out, as Settings > Interface > Hide request headers and Hide response
 * headers say, so that the relevant part of the message is in view. A line in their place says how many were left out and which; the
 * Raw view still shows the message whole, and nothing is changed in the message.
 */
public final class HeaderHiding {

    private HeaderHiding() {}

    /** The headers hidden for a request when the list was never edited, as the settings page lists them. */
    public static final List<String> DEFAULT_REQUEST = List.of("accept", "accept-encoding", "accept-language", "if-modified-since", "if-none-match",
            "priority", "sec-ch-ua", "sec-ch-ua-mobile", "sec-ch-ua-platform", "sec-fetch-dest", "sec-fetch-mode", "sec-fetch-site", "sec-fetch-user",
            "upgrade-insecure-requests");

    /** The headers hidden for a response when the list was never edited. */
    public static final List<String> DEFAULT_RESPONSE = List.of("accept-ranges", "alt-svc", "cache-control", "cf-ray", "connection",
            "content-security-policy", "cross-origin-embedder-policy", "cross-origin-opener-policy", "cross-origin-resource-policy", "date", "etag",
            "expires", "last-modified", "nel", "report-to", "server", "strict-transport-security", "vary", "via", "x-content-type-options",
            "x-frame-options", "x-xss-protection");

    /** The settings keys: whether to hide, and the list. */
    public static final String REQUEST_KEY = "editor.hideRequestHeaders", RESPONSE_KEY = "editor.hideResponseHeaders", LIST = ".list";

    /** The names to hide in a request or a response under these settings; none when hiding is off. A list never edited is the default one. */
    public static Set<String> namesFor(Settings settings, boolean request) {
        Set<String> out = new LinkedHashSet<>();
        if (settings == null) return out;
        String key = request ? REQUEST_KEY : RESPONSE_KEY;
        if (!settings.getBool(key, false)) return out;
        String saved = settings.get(key + LIST, "");
        if (saved.isBlank()) { for (String n : request ? DEFAULT_REQUEST : DEFAULT_RESPONSE) out.add(n); return out; }
        for (String n : saved.split("\n")) if (!n.isBlank()) out.add(n.strip().toLowerCase(Locale.ROOT));
        return out;
    }

    /**
     * The message text with the headers of these names left out of its header block and one line saying so in their place. Only the
     * header block is looked at: the first line (a request or status line) stays, and so does everything from the blank line on. A
     * header continued on the lines after it goes with it. Text with nothing to hide is returned as it is.
     */
    public static String collapse(String text, Set<String> names) {
        if (text == null || names == null || names.isEmpty()) return text;
        String[] lines = text.split("\n", -1);
        List<String> out = new ArrayList<>(lines.length);
        List<String> hidden = new ArrayList<>();
        boolean inHeaders = false, skipping = false, placed = false;
        int at = -1;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i == 0) { out.add(line); inHeaders = true; continue; }
            if (!inHeaders) { out.add(line); continue; }
            if (line.isEmpty() || line.equals("\r")) { inHeaders = false; out.add(line); continue; }
            if (Character.isWhitespace(line.charAt(0))) {   // the rest of the header before it
                if (!skipping) out.add(line);
                continue;
            }
            int colon = line.indexOf(':');
            String name = (colon < 0 ? line : line.substring(0, colon)).strip().toLowerCase(Locale.ROOT);
            skipping = colon > 0 && names.contains(name);
            if (skipping) {
                if (!hidden.contains(name)) hidden.add(name);
                if (!placed) { placed = true; at = out.size(); out.add(""); }   // where the note goes
                continue;
            }
            out.add(line);
        }
        if (!placed) return text;
        out.set(at, "(" + count(hidden) + " hidden: " + String.join(", ", hidden) + ". The Raw view shows them.)");
        return String.join("\n", out);
    }

    private static String count(List<String> hidden) { return hidden.size() + (hidden.size() == 1 ? " header" : " headers"); }
}
