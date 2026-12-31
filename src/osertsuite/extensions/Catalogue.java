package osertsuite.extensions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The extension store catalogue. OSERT Suite runs on the ZAP engine, so the
 * add-ons it can use are ZAP's: the catalogue lists the engine's marketplace
 * add-ons by their real identifiers. A user or a packager can extend or replace
 * the list with {@code ~/.osertsuite/extensions-catalogue.txt}, one entry per
 * block, {@code key: value} lines, blank line between entries. Recognised keys:
 * id, name, authors, description, version, updated, rating (0-5), popularity
 * (0-100), source, impact, features (| separated), usage (| separated), note.
 *
 * <p>Nothing here is invented: fields a source does not provide are left empty
 * and the store simply does not show them.
 */
public final class Catalogue {

    /** One store entry. Optional fields are empty strings, lists are empty. */
    public record Entry(String id, String name, String authors, String description,
                        String version, String updated, double rating, int popularity,
                        String source, String impact, List<String> features,
                        List<String> usage, String note) {
        public String page() {
            String known = PAGES.get(id);
            return known != null ? known : "https://www.zaproxy.org/docs/desktop/addons/" + id.replace('_', '-') + "/";
        }
    }

    private static final String TEAM = "ZAP Dev Team";
    private static final String SRC = "https://github.com/zaproxy/zap-extensions";

    /** Pages whose address is not made from the add-on's identifier, as ZAP's marketplace list (ZapVersions) gives them. */
    private static final Map<String, String> PAGES = Map.ofEntries(
            Map.entry("accessControl", "https://www.zaproxy.org/docs/desktop/addons/access-control-testing/"),
            Map.entry("ascanrules", "https://www.zaproxy.org/docs/desktop/addons/active-scan-rules/"),
            Map.entry("ascanrulesAlpha", "https://www.zaproxy.org/docs/desktop/addons/active-scan-rules-alpha/"),
            Map.entry("ascanrulesBeta", "https://www.zaproxy.org/docs/desktop/addons/active-scan-rules-beta/"),
            Map.entry("attacksurfacedetector", "https://github.com/secdec/attack-surface-detector-zap/wiki"),
            Map.entry("authhelper", "https://www.zaproxy.org/docs/desktop/addons/authentication-helper/"),
            Map.entry("automation", "https://www.zaproxy.org/docs/desktop/addons/automation-framework/"),
            Map.entry("bugtracker", "https://www.zaproxy.org/docs/desktop/addons/bug-tracker/"),
            Map.entry("callhome", "https://www.zaproxy.org/docs/desktop/addons/call-home/"),
            Map.entry("custompayloads", "https://www.zaproxy.org/docs/desktop/addons/custom-payloads/"),
            Map.entry("directorylistv2_3", "https://www.zaproxy.org/docs/desktop/addons/directory-list-v2.3/"),
            Map.entry("domxss", "https://www.zaproxy.org/docs/desktop/addons/dom-xss-active-scan-rule/"),
            Map.entry("encoder", "https://www.zaproxy.org/docs/desktop/addons/encode-decode-hash/"),
            Map.entry("evalvillain", "https://www.zaproxy.org/docs/desktop/addons/eval-villain/"),
            Map.entry("exim", "https://www.zaproxy.org/docs/desktop/addons/import-export/"),
            Map.entry("fileupload", "https://www.zaproxy.org/blog/2021-08-20-zap-fileupload-addon/"),
            Map.entry("formhandler", "https://www.zaproxy.org/docs/desktop/addons/value-generator/"),
            Map.entry("fuzz", "https://www.zaproxy.org/docs/desktop/addons/fuzzer/"),
            Map.entry("graphql", "https://www.zaproxy.org/docs/desktop/addons/graphql-support/"),
            Map.entry("imagelocationscanner", "https://www.zaproxy.org/docs/desktop/addons/image-location-and-privacy-scanner/"),
            Map.entry("invoke", "https://www.zaproxy.org/docs/desktop/addons/invoke-applications/"),
            Map.entry("jwt", "https://github.com/SasanLabs/owasp-zap-jwt-addon/"),
            Map.entry("openapi", "https://www.zaproxy.org/docs/desktop/addons/openapi-support/"),
            Map.entry("postman", "https://www.zaproxy.org/docs/desktop/addons/postman-support/"),
            Map.entry("pscanrules", "https://www.zaproxy.org/docs/desktop/addons/passive-scan-rules/"),
            Map.entry("pscanrulesAlpha", "https://www.zaproxy.org/docs/desktop/addons/passive-scan-rules-alpha/"),
            Map.entry("pscanrulesBeta", "https://www.zaproxy.org/docs/desktop/addons/passive-scan-rules-beta/"),
            Map.entry("quickstart", "https://www.zaproxy.org/docs/desktop/addons/quick-start/"),
            Map.entry("regextester", "https://www.zaproxy.org/docs/desktop/addons/regular-expression-tester/"),
            Map.entry("reports", "https://www.zaproxy.org/docs/desktop/addons/report-generation/"),
            Map.entry("retire", "https://www.zaproxy.org/docs/desktop/addons/retire.js/"),
            Map.entry("scripts", "https://www.zaproxy.org/docs/desktop/addons/script-console/"),
            Map.entry("sequence", "https://www.zaproxy.org/docs/desktop/addons/sequence-scanner/"),
            Map.entry("soap", "https://www.zaproxy.org/docs/desktop/addons/soap-support/"),
            Map.entry("spiderAjax", "https://www.zaproxy.org/docs/desktop/addons/ajax-spider/"),
            Map.entry("sse", "https://www.zaproxy.org/docs/desktop/addons/server-sent-events/"),
            Map.entry("svndigger", "https://www.zaproxy.org/docs/desktop/addons/svn-digger-files/"),
            Map.entry("tips", "https://www.zaproxy.org/docs/desktop/addons/tips-and-tricks/"),
            Map.entry("tokengen", "https://www.zaproxy.org/docs/desktop/addons/token-generator/"),
            Map.entry("wappalyzer", "https://www.zaproxy.org/docs/desktop/addons/technology-detection/"),
            Map.entry("websocket", "https://www.zaproxy.org/docs/desktop/addons/websockets/")
    );

    /** An add-on made outside the zap-extensions repository, by its own authors. */
    private static Entry e(String id, String name, String desc, String authors, String source) {
        return new Entry(id, name, authors, desc, "", "", 0, 0, source, "", List.of(), List.of(), "");
    }

    private static Entry e(String id, String name, String desc) {
        return new Entry(id, name, TEAM, desc, "", "", 0, 0, SRC, "", List.of(), List.of(), "");
    }

    /** The built-in list: the engine's marketplace add-ons, by their real names. */
    public static List<Entry> builtIn() {
        return List.of(
            e("ascanrules", "Active scanner rules", "The release-quality active scan rules: injection, path traversal, remote file inclusion, command injection, server-side include, XSS and more."),
            e("pscanrules", "Passive scanner rules", "The release-quality passive scan rules that inspect requests and responses without sending additional requests."),
            e("ascanrulesBeta", "Active scanner rules (beta)", "Active scan rules that are complete but still being evaluated for release quality."),
            e("pscanrulesBeta", "Passive scanner rules (beta)", "Passive scan rules that are complete but still being evaluated for release quality."),
            e("ascanrulesAlpha", "Active scanner rules (alpha)", "Experimental active scan rules."),
            e("pscanrulesAlpha", "Passive scanner rules (alpha)", "Experimental passive scan rules."),
            e("domxss", "DOM XSS active scan rule", "Finds DOM-based cross-site scripting by driving a real browser against the target."),
            e("openapi", "OpenAPI support", "Imports OpenAPI (Swagger) definitions so the endpoints they describe can be crawled and scanned."),
            e("soap", "SOAP support", "Imports WSDL definitions and enables the scanner to test SOAP endpoints."),
            e("graphql", "GraphQL support", "Imports GraphQL schemas and generates queries, mutations and subscriptions for scanning."),
            e("postman", "Postman support", "Imports Postman collections as scan targets."),
            e("retire", "Retire.js", "Flags client-side JavaScript libraries with known vulnerabilities."),
            e("wappalyzer", "Technology detection", "Identifies the technologies a site is built with, from response fingerprints."),
            e("fuzz", "Fuzzer", "Sends many variations of a request with payloads from built-in or custom lists."),
            e("websocket", "WebSockets", "Intercepts, views and fuzzes WebSocket traffic."),
            e("spiderAjax", "AJAX spider", "Crawls JavaScript applications with a real browser."),
            e("replacer", "Replacer", "Match-and-replace rules applied to requests and responses as they pass through."),
            e("scripts", "Script console", "Runs user scripts at defined points: proxy, active/passive scan, authentication, and more."),
            e("zest", "Zest", "Records and replays scripted sequences of requests, with assertions."),
            e("accessControl", "Access control testing", "Tests which users can access which resources and reports access control weaknesses."),
            e("authhelper", "Authentication helper", "Detects and configures authentication automatically for common login flows."),
            e("sequence", "Sequence", "Scans multi-step sequences of requests as a unit."),
            e("exim", "Import/Export", "Imports and exports messages and sessions in several formats, including HAR."),
            e("reports", "Report generation", "Generates HTML, Markdown, JSON, XML and PDF reports of findings."),
            e("automation", "Automation framework", "Runs end-to-end scans from a YAML plan, for CI pipelines."),
            e("encoder", "Encoder", "Encodes, decodes and hashes text in many formats."),
            e("jwt", "JWT support", "Finds and tests JSON Web Tokens for weaknesses.", "KSASAN", "https://github.com/SasanLabs/owasp-zap-jwt-addon"),
            e("evalvillain", "Eval Villain", "Hooks sinks in the browser to surface DOM XSS at run time."),
            e("fileupload", "File upload", "Tests file upload functionality for unsafe handling.", "KSASAN", "https://github.com/SasanLabs/owasp-zap-fileupload-addon"),
            e("custompayloads", "Custom payloads", "Adds custom payloads to the scan rules that support them."),
            e("formhandler", "Form handler", "Supplies values for form fields encountered by the crawler."),
            e("imagelocationscanner", "Image location and privacy scanner", "Finds location and privacy metadata in images."),
            e("attacksurfacedetector", "Attack surface detector", "Discovers endpoints and parameters from application source code.", "Secure Decisions (Matthew DeLetto)", "https://github.com/secdec/attack-surface-detector-zap"),
            e("directorylistv2_3", "Directory list v2.3", "Word lists for forced browsing and content discovery."),
            e("svndigger", "SVN Digger files", "Word lists harvested from open-source repositories for content discovery."),
            e("tokengen", "Token generator", "Collects and analyses session tokens for randomness."),
            e("diff", "Diff", "Compares two requests or responses."),
            e("highlighter", "Highlighter", "Highlights specified strings in requests and responses."),
            e("regextester", "Regular expression tester", "Tests regular expressions against sample text."),
            e("requester", "Requester", "Edits and resends individual requests."),
            e("reveal", "Reveal", "Shows hidden form fields and enables disabled ones in the browser."),
            e("sse", "Server-sent events", "Views and intercepts server-sent event streams."),
            e("selenium", "Selenium", "Launches and drives browsers for the crawler and DOM scanners."),
            e("hud", "HUD", "An in-browser heads-up display over the application under test.", "ZAP Dev Team", "https://github.com/zaproxy/zap-hud"),
            e("quickstart", "Quick start", "One-click automated scan of a URL."),
            e("bugtracker", "Bug tracker", "Raises findings as issues in GitHub or Bugzilla."),
            e("callhome", "Call home", "Checks for engine and add-on updates."),
            e("tips", "Tips and tricks", "Short tips about the engine, shown on request."),
            e("invoke", "Invoke applications", "Runs external tools against the selected request."),
            e("database", "Database", "The engine's session database support.")
        );
    }

    /** The user's own catalogue file, if any. */
    public static Path userFile() {
        return Path.of(System.getProperty("user.home", "."), ".osertsuite", "extensions-catalogue.txt");
    }

    /** Built-in entries, then any user entries (a user entry with the same id replaces the built-in one). */
    public static List<Entry> load() {
        Map<String, Entry> byId = new LinkedHashMap<>();
        for (Entry x : builtIn()) byId.put(x.id(), x);
        Path f = userFile();
        if (Files.isRegularFile(f)) {
            try {
                for (Entry x : parse(Files.readString(f))) byId.put(x.id(), x);
            } catch (IOException ignore) {
                // unreadable user file: keep the built-in list
            }
        }
        return new ArrayList<>(byId.values());
    }

    /** Parse the blank-line separated {@code key: value} format. */
    static List<Entry> parse(String text) {
        List<Entry> out = new ArrayList<>();
        Map<String, String> cur = new LinkedHashMap<>();
        for (String raw : (text + "\n\n").split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                if (!cur.isEmpty()) { Entry x = entry(cur); if (x != null) out.add(x); cur = new LinkedHashMap<>(); }
                continue;
            }
            if (line.startsWith("#")) continue;
            int i = line.indexOf(':');
            if (i <= 0) continue;
            cur.put(line.substring(0, i).strip().toLowerCase(java.util.Locale.ROOT), line.substring(i + 1).strip());
        }
        return out;
    }

    private static Entry entry(Map<String, String> m) {
        String id = m.getOrDefault("id", "");
        String name = m.getOrDefault("name", id);
        if (id.isEmpty() && name.isEmpty()) return null;
        if (id.isEmpty()) id = name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        return new Entry(id, name, m.getOrDefault("authors", ""), m.getOrDefault("description", ""),
                m.getOrDefault("version", ""), m.getOrDefault("updated", ""),
                num(m.get("rating")), (int) num(m.get("popularity")),
                m.getOrDefault("source", ""), m.getOrDefault("impact", ""),
                list(m.get("features")), list(m.get("usage")), m.getOrDefault("note", ""));
    }

    private static double num(String s) {
        if (s == null || s.isBlank()) return 0;
        try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return 0; }
    }

    private static List<String> list(String s) {
        if (s == null || s.isBlank()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String p : s.split("\\|")) if (!p.isBlank()) out.add(p.strip());
        return out;
    }
}
