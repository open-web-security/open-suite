package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.LogEntry;
import osertsuite.core.Scope;

import java.io.Serializable;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The display filter applied to a history or site-map table.
 *
 * <p>It holds two independent searches, each for its own job:
 *
 * <ul>
 *   <li>{@link #urlSearch} is the fast one. It matches the URL only, so typing in
 *       the quick box beside the table narrows thousands of rows instantly.
 *   <li>{@link #searchTerm} is the thorough one, set in the filter popup. It
 *       searches the full text of both the request and the response, so it finds
 *       a value buried in a header or a body, at the cost of being slower.
 * </ul>
 *
 * <p>Everything else is a structural filter: scope, response presence, request
 * method, MIME type, status band, file extension and annotation. {@link #hideEmptyFolders}
 * is read by the site map tree alone.
 */
public class HistoryFilter implements Serializable {
    private static final long serialVersionUID = 3L;

    // Structural filters.
    public boolean inScopeOnly = false;
    public boolean hideWithoutResponses = false;
    public boolean hideNotFound = false;
    public boolean parameterisedOnly = false;
    /** The request methods named in the filter window, then {@link #OTHER_METHOD} for any other. */
    public static final java.util.List<String> METHODS = java.util.List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    public static final String OTHER_METHOD = "Other";
    /**
     * The methods hidden, from {@link #METHODS} and {@link #OTHER_METHOD}. Kept as what is hidden, not what is
     * shown, so that a filter saved before methods could be filtered, which reads back with this unset, hides none.
     */
    private java.util.Set<String> hiddenMethods = new java.util.LinkedHashSet<>();
    public boolean showHtml = true, showScript = true, showXml = true, showJson = true;
    public boolean showCss = true, showImages = true, showOtherText = true, showOtherBinary = true;
    public boolean show2xx = true, show3xx = true, show4xx = true, show5xx = true;
    public boolean extShowOnlyOn = false;
    public boolean extHideOn = false;
    public String extShowOnly = "asp,aspx,jsp,php";   // comma-separated
    public String extHide = "js,gif,jpg,png,ico,css,woff,woff2,ttf,svg";
    public boolean notesOnly = false;
    public boolean highlightedOnly = false;
    public boolean hideEmptyFolders = false;
    /**
     * The Proxy listener's port to show alone, as typed; blank shows every listener. Text that is not a port shows nothing, as
     * no item came in on it. A filter saved before this existed reads back with it null, which shows every listener.
     */
    public String listenerPort = "";

    // Fast URL search (the quick box).
    public String urlSearch = "";

    // Thorough full-text search (the filter popup).
    public String searchTerm = "";
    public boolean searchRegex = false;
    public boolean searchCaseSensitive = false;
    public boolean searchNegative = false;

    public transient Scope scope;

    /** Script mode: the script decides what is shown, in place of the settings above. The quick URL search still applies. */
    public boolean scriptMode = false;
    public String script = DEFAULT_SCRIPT;
    /** The script compiled, set when the filter window applies it; null shows everything. */
    public transient osertsuite.script.FilterFn scriptFn;
    private transient osertsuite.script.api.Utilities utilities;
    private transient boolean scriptTried;
    /**
     * Whether the script may be compiled here on first use. Only a filter read back from a
     * project this installation saved gets it ({@link #copyFromProject}); the filter window
     * compiles what it applies itself. Without it a script read from a file is never run.
     */
    private transient boolean scriptMayCompile;
    /** The script that ran past its time limit: it is not run again, so each later row does not wait the limit too. */
    private transient volatile osertsuite.script.FilterFn scriptStuck;

    /** What Script mode starts with: every item shown. */
    public static final String DEFAULT_SCRIPT = "return true;";

    // Cached compiled regex, rebuilt when the term or its flags change.

    /** A filter that hides nothing: the Logger's starting point. */
    public static HistoryFilter everything() { return new HistoryFilter(); }

    /** The site map's starting filter: not-found items, stylesheets, images, binaries, 4xx and empty folders hidden. */
    public static HistoryFilter siteMapDefaults() {
        HistoryFilter f = new HistoryFilter();
        f.hideNotFound = true;
        f.showCss = false; f.showImages = false; f.showOtherBinary = false;
        f.show4xx = false;
        f.hideEmptyFolders = true;
        return f;
    }

    /** The proxy history's starting filter: stylesheets, images and static-asset extensions hidden. */
    public static HistoryFilter proxyDefaults() {
        HistoryFilter f = new HistoryFilter();
        f.showCss = false; f.showImages = false;
        f.extHideOn = true;
        return f;
    }

    public boolean test(LogEntry e) {
        // Fast URL search first: it rejects the most rows for the least work.
        if (urlSearch != null && !urlSearch.isBlank()) {
            String url = e.url() == null ? "" : e.url();
            if (!url.toLowerCase(Locale.ROOT).contains(urlSearch.toLowerCase(Locale.ROOT))) return false;
        }

        if (scriptMode) return scriptMatches(e);

        if (inScopeOnly && (scope == null || !scope.isInScope(e))) return false;
        if (hideWithoutResponses && !e.hasResponse()) return false;
        if (!hidden().isEmpty() && !methodShown(methodKey(e.method()))) return false;
        if (hideNotFound && e.status() == 404) return false;
        if (parameterisedOnly && !e.hasParameters()) return false;
        if (notesOnly && (e.notes() == null || e.notes().isBlank())) return false;
        if (highlightedOnly && (e.highlight() == null || e.highlight().isBlank())) return false;
        if (listenerChosen() && !listenerPort.trim().equals(String.valueOf(e.listenerPort()))) return false;

        int sc = e.status();
        if (sc >= 200 && sc < 300 && !show2xx) return false;
        if (sc >= 300 && sc < 400 && !show3xx) return false;
        if (sc >= 400 && sc < 500 && !show4xx) return false;
        if (sc >= 500 && sc < 600 && !show5xx) return false;

        if (e.hasResponse()) {
            String m = e.mimeType();
            if (m.equals("HTML") && !showHtml) return false;
            if (m.equals("script") && !showScript) return false;
            if (m.equals("XML") && !showXml) return false;
            if (m.equals("JSON") && !showJson) return false;
            if (m.equals("CSS") && !showCss) return false;
            if (m.equals("images") && !showImages) return false;
            if (m.equals("other text") && !showOtherText) return false;
            if (m.equals("other binary") && !showOtherBinary) return false;
        }

        String ext = e.fileExtension();
        if (extShowOnlyOn && !extShowOnly.isBlank() && !extListContains(extShowOnly, ext)) return false;
        if (extHideOn && !extHide.isBlank() && extListContains(extHide, ext)) return false;

        // Thorough full-text search last: it is the most expensive, and the
        // cheaper filters above have already discarded most rows.
        if (searchTerm != null && !searchTerm.isBlank()) {
            boolean hit = fullTextMatch(e);
            if (searchNegative) hit = !hit;
            if (!hit) return false;
        }
        return true;
    }

    private boolean fullTextMatch(LogEntry e) {
        String hay = (e.request() == null ? "" : Bytes.str(e.request().raw()))
                   + "\n" + (e.response() == null ? "" : Bytes.str(e.response().raw()));
        if (searchRegex) {
            // A term like (.|\n)* overflows the stack on a large item, and others backtrack
            // for ever. The filter runs on the event thread for every row: such a term
            // counts as matching nothing, after one wait, not as an error or a freeze.
            osertsuite.core.GuardedPattern p = pattern();
            return p != null && p.find(hay);
        }
        if (searchCaseSensitive) return hay.contains(searchTerm);
        return hay.toLowerCase(Locale.ROOT).contains(searchTerm.toLowerCase(Locale.ROOT));
    }

    private osertsuite.core.GuardedPattern pattern() {
        return osertsuite.core.GuardedPattern.forTerm(searchTerm, searchCaseSensitive);
    }

    private static boolean extListContains(String list, String ext) {
        if (ext == null) ext = "";
        for (String part : list.split("[,\\s]+")) {
            String p = part.trim().toLowerCase(Locale.ROOT);
            if (p.startsWith(".")) p = p.substring(1);
            if (!p.isEmpty() && p.equals(ext.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /** The name a request's method goes by in the filter: one of {@link #METHODS}, or {@link #OTHER_METHOD}. Methods are case-sensitive. */
    private static String methodKey(String method) { return METHODS.contains(method) ? method : OTHER_METHOD; }

    /** The hidden methods; a filter read from a project saved before methods could be hidden has none. */
    private java.util.Set<String> hidden() { return hiddenMethods == null ? java.util.Set.of() : hiddenMethods; }

    /** Whether requests with this method (a name from {@link #METHODS}, or {@link #OTHER_METHOD}) are shown. */
    public boolean methodShown(String method) { return !hidden().contains(method); }

    public void setMethodShown(String method, boolean shown) {
        if (hiddenMethods == null) hiddenMethods = new java.util.LinkedHashSet<>();
        if (shown) hiddenMethods.remove(method); else hiddenMethods.add(method);
    }

    /** The methods hidden, in the order the filter window lists them. */
    private java.util.List<String> hiddenInOrder() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String m : METHODS) if (hidden().contains(m)) out.add(m);
        if (hidden().contains(OTHER_METHOD)) out.add(OTHER_METHOD);
        return out;
    }

    /** True when no structural filter and no search is active. */
    public boolean isEverything() {
        return !inScopeOnly && !hideWithoutResponses && !hideNotFound && !parameterisedOnly
                && hidden().isEmpty() && !notesOnly && !highlightedOnly && !listenerChosen()
                && allMimeShown() && allStatusShown()
                && !(extShowOnlyOn && !extShowOnly.isBlank()) && !(extHideOn && !extHide.isBlank())
                && (searchTerm == null || searchTerm.isBlank());
    }

    /**
     * A one-line description of the active structural filter, for the bar,
     * phrased as: "Hiding out of scope and not found
     * items; hiding CSS, image and general binary content; hiding 4xx responses".
     */
    public String summary() {
        if (scriptMode) return "Script mode";
        java.util.List<String> parts = new java.util.ArrayList<>();

        java.util.List<String> items = new java.util.ArrayList<>();
        if (inScopeOnly) items.add("out of scope");
        if (hideNotFound) items.add("not found");
        if (hideWithoutResponses) items.add("unanswered");
        if (parameterisedOnly) items.add("unparameterised");
        if (!items.isEmpty()) parts.add("hiding " + join(items) + " items");

        java.util.List<String> methods = hiddenInOrder();
        methods.replaceAll(m -> m.equals(OTHER_METHOD) ? "other-method" : m);   // "other-method requests"
        if (methods.size() == METHODS.size() + 1) parts.add("hiding requests of every method");
        else if (!methods.isEmpty()) parts.add("hiding " + join(methods) + " requests");

        java.util.List<String> content = new java.util.ArrayList<>();
        if (!showHtml) content.add("HTML");
        if (!showScript) content.add("script");
        if (!showXml) content.add("XML");
        if (!showJson) content.add("JSON");
        if (!showCss) content.add("CSS");
        if (!showImages) content.add("image");
        if (!showOtherText) content.add("other text");
        if (!showOtherBinary) content.add("general binary");
        if (content.size() == 8) parts.add("hiding all content types");
        else if (!content.isEmpty()) parts.add("hiding " + join(content) + " content");

        java.util.List<String> codes = new java.util.ArrayList<>();
        if (!show2xx) codes.add("2xx");
        if (!show3xx) codes.add("3xx");
        if (!show4xx) codes.add("4xx");
        if (!show5xx) codes.add("5xx");
        if (!codes.isEmpty()) parts.add("hiding " + join(codes) + " responses");

        if (extShowOnlyOn && !extShowOnly.isBlank()) parts.add("showing only " + extShowOnly.replace(",", ", ") + " extensions");
        if (extHideOn && !extHide.isBlank()) parts.add("hiding specific extensions");
        if (notesOnly) parts.add("showing only items with notes");
        if (highlightedOnly) parts.add("showing only highlighted items");
        if (listenerChosen()) parts.add("showing only listener " + listenerPort.trim());
        if (searchTerm != null && !searchTerm.isBlank())
            parts.add((searchNegative ? "hiding items matching \"" : "showing only items matching \"") + searchTerm + "\"");
        if (hideEmptyFolders) parts.add("hiding empty folders");

        if (parts.isEmpty()) return "Showing all items";
        String s = String.join("; ", parts);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /**
     * {@link #summary()} as the filter bar shows it, in the interface language.
     * The English summary itself stays as it is, because tests and the Organizer
     * compare it with "Showing all items".
     */
    public String displaySummary() {
        if (java.util.Locale.ENGLISH.getLanguage().equals(osertsuite.i18n.I18n.locale().getLanguage())) return summary();
        if (scriptMode) return osertsuite.i18n.I18n.t("Script mode");
        java.util.List<String> parts = new java.util.ArrayList<>();

        java.util.List<String> items = new java.util.ArrayList<>();
        if (inScopeOnly) items.add(osertsuite.i18n.I18n.t("out of scope"));
        if (hideNotFound) items.add(osertsuite.i18n.I18n.t("not found"));
        if (hideWithoutResponses) items.add(osertsuite.i18n.I18n.t("unanswered"));
        if (parameterisedOnly) items.add(osertsuite.i18n.I18n.t("unparameterised"));
        if (!items.isEmpty()) parts.add(osertsuite.i18n.I18n.t("hiding {0} items", joinDisplay(items)));

        java.util.List<String> methods = hiddenInOrder();
        methods.replaceAll(m -> m.equals(OTHER_METHOD) ? osertsuite.i18n.I18n.t("other-method") : m);
        if (methods.size() == METHODS.size() + 1) parts.add(osertsuite.i18n.I18n.t("hiding requests of every method"));
        else if (!methods.isEmpty()) parts.add(osertsuite.i18n.I18n.t("hiding {0} requests", joinDisplay(methods)));

        java.util.List<String> content = new java.util.ArrayList<>();
        if (!showHtml) content.add("HTML");
        if (!showScript) content.add(osertsuite.i18n.I18n.t("script"));
        if (!showXml) content.add("XML");
        if (!showJson) content.add("JSON");
        if (!showCss) content.add("CSS");
        if (!showImages) content.add(osertsuite.i18n.I18n.t("image"));
        if (!showOtherText) content.add(osertsuite.i18n.I18n.t("other text"));
        if (!showOtherBinary) content.add(osertsuite.i18n.I18n.t("general binary"));
        if (content.size() == 8) parts.add(osertsuite.i18n.I18n.t("hiding all content types"));
        else if (!content.isEmpty()) parts.add(osertsuite.i18n.I18n.t("hiding {0} content", joinDisplay(content)));

        java.util.List<String> codes = new java.util.ArrayList<>();
        if (!show2xx) codes.add("2xx");
        if (!show3xx) codes.add("3xx");
        if (!show4xx) codes.add("4xx");
        if (!show5xx) codes.add("5xx");
        if (!codes.isEmpty()) parts.add(osertsuite.i18n.I18n.t("hiding {0} responses", joinDisplay(codes)));

        if (extShowOnlyOn && !extShowOnly.isBlank()) parts.add(osertsuite.i18n.I18n.t("showing only {0} extensions", extShowOnly.replace(",", ", ")));
        if (extHideOn && !extHide.isBlank()) parts.add(osertsuite.i18n.I18n.t("hiding specific extensions"));
        if (notesOnly) parts.add(osertsuite.i18n.I18n.t("showing only items with notes"));
        if (highlightedOnly) parts.add(osertsuite.i18n.I18n.t("showing only highlighted items"));
        if (listenerChosen()) parts.add(osertsuite.i18n.I18n.t("showing only listener {0}", listenerPort.trim()));
        if (searchTerm != null && !searchTerm.isBlank())
            parts.add(osertsuite.i18n.I18n.t(searchNegative ? "hiding items matching \"{0}\"" : "showing only items matching \"{0}\"", searchTerm));
        if (hideEmptyFolders) parts.add(osertsuite.i18n.I18n.t("hiding empty folders"));

        if (parts.isEmpty()) return osertsuite.i18n.I18n.t("Showing all items");
        return String.join(osertsuite.i18n.I18n.t("; "), parts);
    }

    /** List words the way the interface language joins them: "a, b and c", or "a、b和c". */
    public static String joinDisplay(java.util.List<String> words) {
        if (words.size() == 1) return words.get(0);
        return String.join(osertsuite.i18n.I18n.t(", "), words.subList(0, words.size() - 1))
                + osertsuite.i18n.I18n.t(" and ") + words.get(words.size() - 1);
    }

    private static String join(java.util.List<String> words) {
        if (words.size() == 1) return words.get(0);
        return String.join(", ", words.subList(0, words.size() - 1)) + " and " + words.get(words.size() - 1);
    }

    /** Whether one listener is chosen. */
    public boolean listenerChosen() {
        return listenerPort != null && !listenerPort.isBlank();
    }

    private boolean allMimeShown() {
        return showHtml && showScript && showXml && showJson && showCss
                && showImages && showOtherText && showOtherBinary;
    }

    private boolean allStatusShown() {
        return show2xx && show3xx && show4xx && show5xx;
    }

    public void showAll() {
        inScopeOnly = hideWithoutResponses = hideNotFound = parameterisedOnly = false;
        notesOnly = highlightedOnly = false;
        listenerPort = "";
        if (hiddenMethods != null) hiddenMethods.clear();
        showHtml = showScript = showXml = showJson = showCss = showImages = showOtherText = showOtherBinary = true;
        show2xx = show3xx = show4xx = show5xx = true;
        extShowOnlyOn = extHideOn = false;
        searchTerm = "";
        hideEmptyFolders = false;
    }

    /** Run the script on one item. One that throws counts as not matching, so a fault hides rather than shows. */
    private boolean scriptMatches(LogEntry e) {
        osertsuite.script.FilterFn fn = scriptFn;
        if (fn == null && !scriptTried && scriptMayCompile) {
            // A filter restored from a project saved here has its script but not its compiled form.
            scriptTried = true;
            osertsuite.script.ScriptCompiler c = osertsuite.script.ScriptCompiler.shared();
            if (c.available()) {
                osertsuite.script.Compiled<osertsuite.script.FilterFn> made = c.compileFilter(script);
                if (made.ok()) fn = scriptFn = made.fn();
            }
        }
        if (fn == null || e.request() == null) return fn == null;
        if (fn == scriptStuck) return false;
        if (utilities == null) utilities = new osertsuite.script.api.Utilities(t -> { });
        try {
            osertsuite.script.api.HttpRequestResponse rr = new osertsuite.script.api.HttpRequestResponse(
                    osertsuite.script.api.HttpRequest.of(e.service(), e.request()),
                    e.response() == null ? null : osertsuite.script.api.HttpResponse.of(e.response()));
            osertsuite.script.FilterRun.Outcome ran = osertsuite.script.FilterRun.matches(fn, rr, utilities);
            if (ran == osertsuite.script.FilterRun.Outcome.TIMEOUT) {
                scriptStuck = fn;
                osertsuite.core.Debug.error("history filter script stopped after " + osertsuite.script.FilterRun.limitSeconds()
                        + " s (time limit); the filter now hides every item until the script is applied again", null);
            }
            return ran == osertsuite.script.FilterRun.Outcome.SHOWN;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The settings written as a filter script that keeps the same items, for "Convert to script".
     * Scope, notes and highlights are not open to scripts, so a setting on them becomes a comment.
     */
    public String toScript() {
        StringBuilder b = new StringBuilder();
        b.append("// Converted from the filter settings.\n");
        b.append("HttpRequest request = requestResponse.request();\n");
        b.append("HttpResponse response = requestResponse.hasResponse() ? requestResponse.response() : null;\n");
        if (inScopeOnly) b.append("// \"Show only in-scope items\" cannot be written as a script; it is not applied here.\n");
        if (notesOnly) b.append("// \"Show only items with notes\" cannot be written as a script; it is not applied here.\n");
        if (highlightedOnly) b.append("// \"Show only highlighted items\" cannot be written as a script; it is not applied here.\n");
        if (listenerChosen()) b.append("// \"Filter by listener\" cannot be written as a script; it is not applied here.\n");
        if (hideWithoutResponses) b.append("if (response == null) return false;\n");
        if (parameterisedOnly) b.append("if (request.parameters().isEmpty()) return false;\n");
        java.util.List<String> methodsHidden = hiddenInOrder();
        if (!methodsHidden.isEmpty()) {
            b.append("String method = request.method();\n");
            java.util.List<String> named = new java.util.ArrayList<>(methodsHidden);
            boolean other = named.remove(OTHER_METHOD);
            if (!named.isEmpty()) b.append("if (Set.of(").append(quoted(named)).append(").contains(method)) return false;\n");
            if (other) b.append("if (!Set.of(").append(quoted(METHODS)).append(").contains(method)) return false;\n");
        }
        boolean anyStatus = hideNotFound || !show2xx || !show3xx || !show4xx || !show5xx;
        if (anyStatus) {
            b.append("int status = response == null ? 0 : response.statusCode();\n");
            if (hideNotFound) b.append("if (status == 404) return false;\n");
            if (!show2xx) b.append("if (status >= 200 && status < 300) return false;\n");
            if (!show3xx) b.append("if (status >= 300 && status < 400) return false;\n");
            if (!show4xx) b.append("if (status >= 400 && status < 500) return false;\n");
            if (!show5xx) b.append("if (status >= 500 && status < 600) return false;\n");
        }
        java.util.List<String> hidden = new java.util.ArrayList<>();
        if (!showHtml) hidden.add("HTML");
        if (!showScript) hidden.add("script");
        if (!showXml) hidden.add("XML");
        if (!showJson) hidden.add("JSON");
        if (!showCss) hidden.add("CSS");
        if (!showImages) hidden.add("images");
        if (!showOtherText) hidden.add("other text");
        if (!showOtherBinary) hidden.add("other binary");
        if (!hidden.isEmpty()) b.append("if (response != null && Set.of(").append(quoted(hidden)).append(").contains(response.mimeType())) return false;\n");
        boolean onlyExt = extShowOnlyOn && !extShowOnly.isBlank(), hideExt = extHideOn && !extHide.isBlank();
        if (onlyExt || hideExt) {
            b.append("String path = request.path();\n");
            b.append("int slash = path.lastIndexOf('/'), dot = path.lastIndexOf('.');\n");
            b.append("String extension = dot > slash ? path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT) : \"\";\n");
            if (onlyExt) b.append("if (!Set.of(").append(quoted(list(extShowOnly))).append(").contains(extension)) return false;\n");
            if (hideExt) b.append("if (Set.of(").append(quoted(list(extHide))).append(").contains(extension)) return false;\n");
        }
        if (searchTerm != null && !searchTerm.isBlank()) {
            b.append("String text = request.text() + \"\\n\" + (response == null ? \"\" : response.text());\n");
            String lit = java_(searchTerm);
            String test = searchRegex
                    ? "java.util.regex.Pattern.compile(" + lit + (searchCaseSensitive ? "" : ", java.util.regex.Pattern.CASE_INSENSITIVE") + ").matcher(text).find()"
                    : searchCaseSensitive ? "text.contains(" + lit + ")" : "text.toLowerCase(java.util.Locale.ROOT).contains(" + java_(searchTerm.toLowerCase(Locale.ROOT)) + ")";
            b.append("boolean found = ").append(test).append(";\n");
            b.append(searchNegative ? "if (found) return false;\n" : "if (!found) return false;\n");
        }
        b.append("return true;\n");
        return b.toString();
    }

    private static java.util.List<String> list(String csv) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String p : csv.split(",")) { String t = p.trim().toLowerCase(Locale.ROOT); if (!t.isEmpty()) out.add(t); }
        return out;
    }

    private static String quoted(java.util.List<String> items) {
        java.util.List<String> q = new java.util.ArrayList<>();
        for (String i : items) q.add(java_(i));
        return String.join(", ", q);
    }

    /** A Java string literal of {@code s}. */
    private static String java_(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\' -> b.append("\\\\");
                case '"' -> b.append("\\\"");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.append('"').toString();
    }

    public HistoryFilter copy() {
        HistoryFilter c = new HistoryFilter();
        c.copyFrom(this);
        return c;
    }

    public void copyFrom(HistoryFilter o) {
        inScopeOnly = o.inScopeOnly; hideWithoutResponses = o.hideWithoutResponses;
        hiddenMethods = o.hiddenMethods == null ? new java.util.LinkedHashSet<>() : new java.util.LinkedHashSet<>(o.hiddenMethods);
        hideNotFound = o.hideNotFound; parameterisedOnly = o.parameterisedOnly;
        showHtml = o.showHtml; showScript = o.showScript; showXml = o.showXml; showJson = o.showJson;
        showCss = o.showCss; showImages = o.showImages; showOtherText = o.showOtherText; showOtherBinary = o.showOtherBinary;
        show2xx = o.show2xx; show3xx = o.show3xx; show4xx = o.show4xx; show5xx = o.show5xx;
        extShowOnlyOn = o.extShowOnlyOn; extHideOn = o.extHideOn;
        extShowOnly = o.extShowOnly; extHide = o.extHide;
        notesOnly = o.notesOnly; highlightedOnly = o.highlightedOnly; hideEmptyFolders = o.hideEmptyFolders;
        listenerPort = o.listenerPort;
        urlSearch = o.urlSearch;
        searchTerm = o.searchTerm; searchRegex = o.searchRegex;
        searchCaseSensitive = o.searchCaseSensitive; searchNegative = o.searchNegative;
        scope = o.scope;
        scriptMode = o.scriptMode; script = o.script; scriptFn = o.scriptFn; scriptStuck = o.scriptStuck;
        scriptMayCompile = o.scriptMayCompile;
    }

    /** Compile the script now, as the filter window does when it applies one. False when it does not compile. */
    public boolean applyScript() {
        osertsuite.script.ScriptCompiler c = osertsuite.script.ScriptCompiler.shared();
        if (!c.available()) return false;
        osertsuite.script.Compiled<osertsuite.script.FilterFn> made = c.compileFilter(script);
        scriptFn = made.ok() ? made.fn() : null;
        scriptStuck = null;
        return made.ok();
    }

    /**
     * Copy a filter read from a project file. Its script runs only when this installation
     * saved it (pinned by {@link #pinScript}); a script from anywhere else is kept, so the
     * filter window still shows it, but not run until the user applies it. The pin is a
     * user setting, which no project file carries, so a project from someone else cannot
     * switch on code here. Returns false when a script was held back.
     */
    public boolean copyFromProject(HistoryFilter o, osertsuite.core.Settings settings) {
        copyFrom(o);
        scriptFn = null;
        scriptStuck = null;
        scriptTried = false;
        scriptMayCompile = scriptMode && pins(settings).isEnabled(pinName(script), script);
        return !scriptMode || scriptMayCompile;
    }

    /**
     * Called as this installation saves a project: a script that was applied and run here
     * may run again when the project is reopened here. A script held back from a project
     * file has not run, so saving does not pin it.
     */
    public void pinScript(osertsuite.core.Settings settings) {
        if (!scriptMode || script == null || (scriptFn == null && !scriptMayCompile)) return;
        osertsuite.script.EnabledScripts pins = pins(settings);
        if (!pins.isEnabled(pinName(script), script)) pins.enable(pinName(script), script);
    }

    private static osertsuite.script.EnabledScripts pins(osertsuite.core.Settings settings) {
        return new osertsuite.script.EnabledScripts(settings, osertsuite.script.ScriptKind.FILTER);
    }

    /** Each script text the user applied has a pin of its own, so several projects can each keep theirs. */
    private static String pinName(String source) {
        return "Applied filter " + osertsuite.script.ScriptCompiler.sha256(source).substring(0, 16);
    }
}
