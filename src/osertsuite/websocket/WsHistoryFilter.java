package osertsuite.websocket;

import osertsuite.core.HttpService;
import osertsuite.core.Scope;
import osertsuite.core.WebSocketMessage;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** What the WebSockets history shows, as its filter window sets it. */
public final class WsHistoryFilter {
    public boolean inScopeOnly, hideOutgoing, hideIncoming;
    public String searchTerm = "";
    public boolean searchRegex, searchCaseSensitive, searchNegative;
    public boolean notesOnly, highlightedOnly;
    public String port = "";
    /** The quick search beside the filter bar. */
    public String quickSearch = "";
    public transient Scope scope;

    public WsHistoryFilter copy() {
        WsHistoryFilter c = new WsHistoryFilter();
        c.inScopeOnly = inScopeOnly; c.hideOutgoing = hideOutgoing; c.hideIncoming = hideIncoming;
        c.searchTerm = searchTerm; c.searchRegex = searchRegex; c.searchCaseSensitive = searchCaseSensitive;
        c.searchNegative = searchNegative; c.notesOnly = notesOnly; c.highlightedOnly = highlightedOnly;
        c.port = port; c.quickSearch = quickSearch; c.scope = scope;
        return c;
    }

    public void showAll() {
        inScopeOnly = hideOutgoing = hideIncoming = false;
        searchTerm = ""; searchRegex = searchCaseSensitive = searchNegative = false;
        notesOnly = highlightedOnly = false;
        port = "";
    }

    public boolean test(WebSocketMessage m) {
        if (m == null) return false;
        if (hideOutgoing && m.direction == WebSocketMessage.Direction.C2S) return false;
        if (hideIncoming && m.direction == WebSocketMessage.Direction.S2C) return false;
        if (notesOnly && m.notes().isBlank()) return false;
        if (highlightedOnly && m.highlight().isBlank()) return false;
        if (!port.isBlank() && !port.trim().equals(String.valueOf(m.listenerPort()))) return false;
        if (inScopeOnly && scope != null && !inScope(m)) return false;
        if (!quickSearch.isBlank() && !contains(m, quickSearch, false, false)) return false;
        if (!searchTerm.isEmpty()) {
            boolean hit = contains(m, searchTerm, searchRegex, searchCaseSensitive);
            if (hit == searchNegative) return false;
        }
        return true;
    }

    private boolean inScope(WebSocketMessage m) {
        try {
            java.net.URI u = java.net.URI.create(m.url());
            boolean tls = "https".equalsIgnoreCase(u.getScheme());
            int p = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
            return scope.isInScope(new HttpService(u.getHost(), p, tls), u.getRawPath() == null ? "/" : u.getRawPath());
        } catch (Exception e) {
            return false;
        }
    }

    /** Whether the message's text, or its address, holds the term. */
    private static boolean contains(WebSocketMessage m, String term, boolean regex, boolean caseSensitive) {
        return holds(new String(m.payload(), StandardCharsets.UTF_8), term, regex, caseSensitive)
                || holds(m.url(), term, regex, caseSensitive);
    }

    private static boolean holds(String text, String term, boolean regex, boolean caseSensitive) {
        if (regex) {
            // An expression that does not compile, overflows the stack on a long message or
            // takes too long counts as no match; on the event thread that is no crash and no freeze.
            osertsuite.core.GuardedPattern p = osertsuite.core.GuardedPattern.forTerm(term, caseSensitive);
            return p != null && p.find(text);
        }
        return caseSensitive ? text.contains(term) : text.toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT));
    }

    /** {@link #summary()} in the interface language; the English summary stays as it is for tests. */
    public String displaySummary() {
        if (java.util.Locale.ENGLISH.getLanguage().equals(osertsuite.i18n.I18n.locale().getLanguage())) return summary();
        List<String> parts = new ArrayList<>();
        if (inScopeOnly) parts.add(osertsuite.i18n.I18n.t("hiding out of scope items"));
        if (hideOutgoing) parts.add(osertsuite.i18n.I18n.t("hiding outgoing messages"));
        if (hideIncoming) parts.add(osertsuite.i18n.I18n.t("hiding incoming messages"));
        if (!searchTerm.isEmpty()) parts.add(osertsuite.i18n.I18n.t(searchNegative ? "hiding items matching \"{0}\"" : "showing only items matching \"{0}\"", searchTerm));
        if (notesOnly) parts.add(osertsuite.i18n.I18n.t("showing only items with notes"));
        if (highlightedOnly) parts.add(osertsuite.i18n.I18n.t("showing only highlighted items"));
        if (!port.isBlank()) parts.add(osertsuite.i18n.I18n.t("showing only port {0}", port.trim()));
        if (parts.isEmpty()) return osertsuite.i18n.I18n.t("Showing all items");
        return String.join(osertsuite.i18n.I18n.t("; "), parts);
    }

    /** The words on the filter bar after "Filter settings: ". */
    public String summary() {
        List<String> parts = new ArrayList<>();
        if (inScopeOnly) parts.add("hiding out of scope items");
        if (hideOutgoing) parts.add("hiding outgoing messages");
        if (hideIncoming) parts.add("hiding incoming messages");
        if (!searchTerm.isEmpty()) parts.add((searchNegative ? "hiding" : "showing only") + " items matching \"" + searchTerm + "\"");
        if (notesOnly) parts.add("showing only items with notes");
        if (highlightedOnly) parts.add("showing only highlighted items");
        if (!port.isBlank()) parts.add("showing only port " + port.trim());
        if (parts.isEmpty()) return "Showing all items";
        String s = String.join("; ", parts);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
