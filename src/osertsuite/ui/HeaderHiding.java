package osertsuite.ui;

import osertsuite.core.Settings;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Headers the Pretty view of a message that is only read leaves out, so that the relevant part of the message is in view. The lists are
 * under Settings > Interface > Hide request headers and Hide response headers; the eye icon above a message switches the hiding for
 * that message's view. The lines are simply not shown: the Raw view still shows the message whole, and nothing is changed in the message.
 */
public final class HeaderHiding {

    private HeaderHiding() {}

    /** The headers hidden for a request when the list was never edited, as the settings page lists them. */
    public static final List<String> DEFAULT_REQUEST = List.of("accept", "accept-encoding", "accept-language", "if-modified-since", "if-none-match",
            "priority", "sec-ch-ua", "sec-ch-ua-arch", "sec-ch-ua-bitness", "sec-ch-ua-full-version", "sec-ch-ua-full-version-list", "sec-ch-ua-mobile",
            "sec-ch-ua-model", "sec-ch-ua-platform", "sec-ch-ua-platform-version", "sec-ch-ua-wow64", "sec-fetch-dest", "sec-fetch-mode",
            "sec-fetch-site", "sec-fetch-user", "upgrade-insecure-requests", "x-requested-with");

    /** The headers hidden for a response when the list was never edited. */
    public static final List<String> DEFAULT_RESPONSE = List.of("accept-ranges", "alt-svc", "cache-control", "cf-ray", "connection",
            "content-security-policy", "cross-origin-embedder-policy", "date", "etag", "expires", "last-modified", "nel", "p3p",
            "permissions-policy", "pragma", "referrer-policy", "report-to", "server", "set-cookie", "strict-transport-security", "vary", "via",
            "x-content-security-policy", "x-content-type-options", "x-frame-options", "x-ua-compatible", "x-xss-protection");

    /** The settings keys: whether to hide, and the list. */
    public static final String REQUEST_KEY = "editor.hideRequestHeaders", RESPONSE_KEY = "editor.hideResponseHeaders", LIST = ".list";

    /** Whether the setting says to hide by default, for requests or for responses. */
    public static boolean on(Settings settings, boolean request) {
        return settings != null && settings.getBool(request ? REQUEST_KEY : RESPONSE_KEY, false);
    }

    /** The names on the list for requests or responses, whether or not hiding is switched on: a list never edited is the default one. */
    public static Set<String> listFor(Settings settings, boolean request) {
        Set<String> out = new LinkedHashSet<>();
        String saved = settings == null ? "" : settings.get((request ? REQUEST_KEY : RESPONSE_KEY) + LIST, "");
        if (saved.isBlank()) { out.addAll(request ? DEFAULT_REQUEST : DEFAULT_RESPONSE); return out; }
        for (String n : saved.split("\n")) if (!n.isBlank()) out.add(n.strip().toLowerCase(Locale.ROOT));
        return out;
    }

    /** The names to hide in a request or a response under these settings; none when hiding is off. */
    public static Set<String> namesFor(Settings settings, boolean request) {
        return on(settings, request) ? listFor(settings, request) : new LinkedHashSet<>();
    }

    /**
     * A text as a view shows it, and the number its gutter gives each of its lines: null when the lines are numbered as they stand, and 0
     * for a line that carries no number of its own.
     */
    public record Shown(String text, int[] numbers) {}

    /** The message text with the headers of these names left out: see {@link #collapse(String, int[], Set)}. */
    public static String collapse(String text, Set<String> names) { return collapse(text, null, names).text(); }

    /**
     * The message text with the headers of these names left out of its header block. Only the header block is looked at: the first
     * line (a request or status line) stays, and so does everything from the blank line on, which is not even read. A header continued
     * on the lines after it goes with it: a line that begins with white space, or one whose number is 0. The numbers of the lines that
     * are left stay as they were, so a gutter that numbers the message's own lines shows the gap. Text with nothing to hide is returned
     * as it is.
     */
    public static Shown collapse(String text, int[] numbers, Set<String> names) {
        if (text == null || names == null || names.isEmpty()) return new Shown(text, numbers);
        StringBuilder out = new StringBuilder(text.length());
        List<Integer> kept = new ArrayList<>();
        boolean skipping = false, any = false;
        int pos = 0, line = 0;
        while (pos <= text.length()) {
            int nl = text.indexOf('\n', pos);
            String ln = nl < 0 ? text.substring(pos) : text.substring(pos, nl);
            if (line > 0 && (ln.isEmpty() || ln.equals("\r"))) break;   // the end of the header block: this line and the rest stay
            boolean keep;
            if (line == 0) keep = true;
            else if (Character.isWhitespace(ln.charAt(0)) || numbers != null && line < numbers.length && numbers[line] == 0) keep = !skipping;   // the rest of the header before it
            else {
                int colon = ln.indexOf(':');
                skipping = colon > 0 && names.contains(ln.substring(0, colon).strip().toLowerCase(Locale.ROOT));
                keep = !skipping;
            }
            if (keep) { out.append(ln); if (nl >= 0) out.append('\n'); kept.add(line); } else any = true;
            line++;
            if (nl < 0) { pos = text.length() + 1; break; }
            pos = nl + 1;
        }
        if (!any) return new Shown(text, numbers);
        if (pos <= text.length()) out.append(text, pos, text.length());
        if (numbers == null) return new Shown(out.toString(), null);
        int rest = Math.max(0, numbers.length - line);
        int[] left = new int[kept.size() + rest];
        for (int i = 0; i < kept.size(); i++) left[i] = kept.get(i) < numbers.length ? numbers[kept.get(i)] : 0;
        System.arraycopy(numbers, numbers.length - rest, left, kept.size(), rest);
        return new Shown(out.toString(), left);
    }
}
