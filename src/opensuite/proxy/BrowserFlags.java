package opensuite.proxy;

import opensuite.spider.Cdp;
import opensuite.spider.Cdp.JsonValue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Command-line flags for the testing browser.
 *
 * <p>Shared by the browser the tester drives by hand and the headless browser
 * the crawler drives, so the two always see the application the same way. A
 * crawl that reached pages manual browsing could not, or the reverse, would make
 * the site map depend on which tool found a page.
 *
 * <p><b>What relaxing browser security does and does not do.</b> It does not
 * make the scanner find more weaknesses in a page it has already seen. Every
 * passive module reads the HTTP exchange at the proxy, so a missing
 * Content-Security-Policy, a cookie without Secure, or a permissive CORS header
 * is reported identically whether or not the browser would have enforced it.
 *
 * <p>What it does change is how much of the application is reached at all.
 * A browser enforcing its defaults silently refuses to issue requests, and a
 * request the browser never sends is traffic the proxy never sees and the
 * scanner never scans:
 *
 * <ul>
 *   <li>A single-page application whose API lives on another origin has its
 *       cross-origin reads blocked, so those endpoints never appear in the site
 *       map even though the crawler clicked everything that would call them.
 *   <li>An HTTPS page loading a plain HTTP sub-resource has that request blocked
 *       or silently upgraded, so the mixed content is never observed.
 *   <li>A request to a private network address from a public page is blocked
 *       outright.
 *   <li>Pop-ups the application opens are suppressed, so any route reachable
 *       only through one is never crawled.
 * </ul>
 *
 * <p>So this widens coverage rather than loosening detection, which is the
 * honest reason to turn it on.
 *
 * <p><b>Safety.</b> A browser started with these flags offers no protection to
 * the person using it, so it must only ever be the isolated testing profile
 * pointed at the target. It is never the tester's ordinary browser, and the
 * profile is kept separate precisely so the two cannot be confused.
 */
public final class BrowserFlags {

    private BrowserFlags() {}

    /** Settings key for the relaxed-security toggle. */
    public static final String RELAX_KEY = "browser.relaxSecurity";

    /**
     * Features disabled for every testing browser, relaxed or not, because they
     * change which scheme a navigation actually uses.
     *
     * <p>Recent Chromium silently upgrades an {@code http://} navigation to
     * {@code https://}. Against an HTTP-only target that upgrade fails and the
     * browser lands on its own {@code chrome-error://} page, so the site never
     * loads and the crawler sees nothing. A testing browser must reach exactly
     * the scheme it was pointed at, so the upgrade is always off here.
     */
    private static final String[] NAVIGATION_FEATURES = {
        "HttpsUpgrades",
        "HttpsFirstModeV2",
        "HttpsFirstBalancedMode",
        "HttpsFirstBalancedModeAutoEnable",
        // Just noise in a testing browser.
        "Translate",
    };

    /**
     * Chromium features that stop a request being issued at all. Disabling them
     * is what lets the proxy observe traffic the browser would otherwise refuse
     * to send.
     */
    private static final String[] BLOCKING_FEATURES = {
        // Blocks a public page from reaching a private or loopback address.
        "BlockInsecurePrivateNetworkRequests",
        "PrivateNetworkAccessSendPreflights",
        "PrivateNetworkAccessRespectPreflightResults",
        // Silently rewrites http sub-resources on an https page to https, which
        // hides the mixed content rather than letting it be observed.
        "AutoupgradeMixedContent",
        // Opaque responses never reach script, so cross-origin reads look empty.
        "CrossOriginOpenerPolicy",
        "CrossOriginEmbedderPolicy",
        // Opaque responses never reach script, so cross-origin reads look empty.
        "CrossOriginOpenerPolicy",
        "CrossOriginEmbedderPolicy",
    };

    /*
     * The browser's own calls home are switched off here: suggestions, autofill and spelling services, reports, sign-in, time
     * checks. Nothing here changes what a page under test can do or ask for (its pings, WebRTC, prefetching and the like),
     * and nothing is blocked in the proxy, so every site can still be visited and tested. Name lookups by the browser itself
     * fail; every page request goes to the proxy, which looks the name up.
     */
    private static final List<String> PRIVACY_FLAGS = List.of(
            "--profile-directory=Default",
            "--metrics-recording-only", "--disable-breakpad", "--disable-domain-reliability",
            "--host-resolver-rules=MAP * ^NOTFOUND, EXCLUDE 127.0.0.1");

    private static final List<String> BACKGROUND_FEATURES = List.of(
            "AimEnabled", "AutofillServerCommunication", "PreconnectToSearch",
            "NetworkTimeServiceQuerying", "OptimizationHints", "MediaRouter", "DialMediaRouteProvider");

    private static final JsonValue PRIVACY_PREFS = JsonValue.parse("""
            {
              "newtab_page_location_override": "http://opensuite/",
              "search": {"suggest_enabled":false},
              "signin": {"allowed":false},
              "autofill": {"profile_enabled":false,"credit_card_enabled":false},
              "credentials_enable_service": false,
              "profile": {"password_manager_leak_detection":false},
              "spellcheck": {"use_spelling_service":false},
              "alternate_error_pages": {"enabled":false},
              "safebrowsing": {"scout_reporting_enabled":false}
            }
            """);

    /** The features every browser the suite starts has off, so that a page is opened at the scheme it was given. */
    public static List<String> navigationFeatures() { return List.of(NAVIGATION_FEATURES); }

    /**
     * The flags to add for a testing browser.
     *
     * @param relaxSecurity whether to disable the browser's own enforcement
     */
    public static List<String> forTesting(boolean relaxSecurity) {
        List<String> out = new ArrayList<>(PRIVACY_FLAGS);
        List<String> disableFeatures = new ArrayList<>(navigationFeatures());
        disableFeatures.addAll(BACKGROUND_FEATURES);

        if (relaxSecurity) {
            // Permit cross-origin reads. Chromium only honours this when the
            // profile is a separate user-data-dir, which both launchers set.
            out.add("--disable-web-security");
            // Let an https page actually issue its http sub-resource requests,
            // so mixed content is observed instead of blocked.
            out.add("--allow-running-insecure-content");
            // Reach a target with a self-signed or otherwise broken certificate
            // that is not the proxy CA, which the SPKI pin alone would reject.
            out.add("--allow-insecure-localhost");
            // Routes that only exist behind window.open should be crawlable.
            out.add("--disable-popup-blocking");
            // Keeps cross-origin frames in one renderer so their requests are
            // seen and driven through the same debugging session.
            out.add("--disable-site-isolation-trials");
            disableFeatures.addAll(List.of(BLOCKING_FEATURES));
        }

        out.add("--disable-features=" + String.join(",", disableFeatures));
        return out;
    }

    static void prepareProfile(Path profile) throws IOException {
        Path dir = Files.createDirectories(profile.resolve("Default"));
        Path file = dir.resolve("Preferences");
        if (Files.isSymbolicLink(dir) || Files.isSymbolicLink(file)) throw new IOException("Linked browser preferences");
        String json = Files.notExists(file) ? "{}" : Files.readString(file).strip();
        if (json.startsWith("\uFEFF")) json = json.substring(1).stripLeading();
        JsonValue prefs;
        try {
            prefs = JsonValue.parse(json, true);
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid Chromium preferences: " + invalid.getMessage(), invalid);
        }
        if (!prefs.isObject()) throw new IOException("Invalid Chromium preferences");

        String updated = merge(prefs, PRIVACY_PREFS);
        if (updated.equals(json)) return;

        Path tmp = Files.createTempFile(dir, "Preferences", ".tmp");
        try {
            Files.writeString(tmp, updated);
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    // Keep unrelated values verbatim, including integers too large for a double.
    private static String merge(JsonValue current, JsonValue overrides) throws IOException {
        if (overrides == null) return current.raw();
        if (current == null || !overrides.isObject()) return overrides.raw();
        if (!current.isObject()) throw new IOException("Invalid Chromium preference group");

        var keys = new java.util.LinkedHashSet<>(current.keys());
        keys.addAll(overrides.keys());
        var fields = new java.util.StringJoiner(",", "{", "}");
        for (String key : keys) {
            String value = merge(current.get(key), overrides.get(key));
            fields.add('"' + Cdp.jsonEscape(key) + "\":" + value);
        }
        return fields.toString();
    }

    // ---- Settings > Tools > Browser ----

    public static final String STORE_DATA = "browser.storeData", DATA_FOLDER = "browser.dataFolder",
            NO_SANDBOX = "browser.noSandbox", GPU = "browser.gpu", LOG = "browser.log", LOG_FOLDER = "browser.logFolder";

    public static String defaultDataFolder() { return System.getProperty("user.home") + "/.opensuite/browser"; }
    public static String defaultLogFolder() { return System.getProperty("user.home") + "/.opensuite/logs/browser"; }

    /** Whether the browser's profile is kept from one launch to the next. */
    public static boolean storesData(opensuite.core.Settings s) { return s == null || s.getBool(STORE_DATA, true); }

    /** The folder the browser keeps its profile in. */
    public static java.nio.file.Path dataFolder(opensuite.core.Settings s) {
        String dir = s == null ? "" : s.get(DATA_FOLDER, "").trim();
        return java.nio.file.Path.of(dir.isEmpty() ? defaultDataFolder() : dir);
    }

    /** The flags the Browser running and Browser logging settings ask for. */
    public static List<String> fromSettings(opensuite.core.Settings s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        if (s.getBool(NO_SANDBOX, false)) out.add("--no-sandbox");
        if (!s.getBool(GPU, true)) out.add("--disable-gpu");
        if (s.getBool(LOG, false)) {
            String dir = s.get(LOG_FOLDER, "").trim();
            java.io.File folder = new java.io.File(dir.isEmpty() ? defaultLogFolder() : dir);
            if (folder.isDirectory() || folder.mkdirs()) {
                String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date());
                out.add("--enable-logging");
                out.add("--log-file=" + new java.io.File(folder, "browser-" + stamp + ".log").getAbsolutePath());
                out.add("--log-net-log=" + new java.io.File(folder, "browser-" + stamp + "-network.json").getAbsolutePath());
            }
        }
        return out;
    }

    /**
     * A short description of the state, for the status line and the alert log.
     */
    public static String describe(boolean relaxSecurity) {
        return relaxSecurity
                ? "browser security relaxed: cross-origin reads, mixed content and "
                  + "private network requests are allowed so the proxy can observe them"
                : "browser security at default settings";
    }
}
