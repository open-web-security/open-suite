package opensuite.engine;

/**
 * An immutable bundle of the real engine settings a scan runs with. Open Suite
 * offers a handful of named configurations ("Lightweight", "Fast", "Balanced",
 * "Deep") so a user picks a tier instead of hand-tuning the engine; each tier is
 * one of these records, built by {@link #preset(String)}.
 *
 * <p>The design principle is deliberate: <em>every tier tests the same things</em>
 * - all input vectors, all rules, the same reporting threshold - so a scan never
 * reports a target clean merely because a vector was switched off. Tiers differ
 * only in how much attack surface they discover (crawl depth and AJAX budget) and
 * how hard each rule probes it (attack strength). The active audit itself is never
 * time-capped by default, so it always runs every test it starts to completion
 * rather than being cut off mid-way with lopsided, partial results. Discovery is
 * what a tier bounds; testing of whatever was discovered is always complete.
 */
public record ScanConfig(
        String name,
        int crawlDepth,          // traditional spider: links deep (0 = unlimited)
        int crawlDurationMin,    // traditional spider time budget (0 = none)
        boolean submitForms,     // fill and submit forms while crawling
        boolean ajaxSpider,      // drive a headless browser for JavaScript sites
        int ajaxMaxDurationMin,  // AJAX crawl time budget (0 = none)
        int ajaxMaxDepth,        // AJAX crawl click-depth (0 = unlimited)
        int ajaxMaxStates,       // AJAX distinct UI states explored (0 = unlimited)
        String attackStrength,   // LOW, MEDIUM, HIGH, INSANE
        String alertThreshold,   // OFF, LOW, MEDIUM, HIGH
        int injectableMask,      // where payloads are injected (see INJECT_* bits)
        int rpcMask,             // request-body content types tested (see RPC_* bits)
        int delayMs,             // throttle between active-scan requests (0 = fastest)
        int scanDurationMin,     // active-scan time backstop (0 = none; not a tier dial)
        Options more             // what a custom configuration can also set
) {

    /** A configuration with the engine's usual behaviour for everything in {@link Options}. */
    public ScanConfig(String name, int crawlDepth, int crawlDurationMin, boolean submitForms, boolean ajaxSpider,
                      int ajaxMaxDurationMin, int ajaxMaxDepth, int ajaxMaxStates, String attackStrength, String alertThreshold,
                      int injectableMask, int rpcMask, int delayMs, int scanDurationMin) {
        this(name, crawlDepth, crawlDurationMin, submitForms, ajaxSpider, ajaxMaxDurationMin, ajaxMaxDepth, ajaxMaxStates,
                attackStrength, alertThreshold, injectableMask, rpcMask, delayMs, scanDurationMin, Options.DEFAULT);
    }

    public ScanConfig {
        if (more == null) more = Options.DEFAULT;
    }

    /** The same configuration with other options. */
    public ScanConfig with(Options o) {
        return new ScanConfig(name, crawlDepth, crawlDurationMin, submitForms, ajaxSpider, ajaxMaxDurationMin, ajaxMaxDepth, ajaxMaxStates,
                attackStrength, alertThreshold, injectableMask, rpcMask, delayMs, scanDurationMin, o);
    }

    /**
     * A parameter the audit leaves alone: where it is ("Cookie", "Body parameter", ...),
     * how its name is matched ("Is" or "Matches regex") and the name or expression.
     * {@code allTests} tells the two lists of the configuration page apart; the engine
     * has one list, and sends no payload to a parameter on it.
     */
    public record Skip(String parameter, String matchType, String expression, boolean allTests) {
        /** The engine's number for the place: -1 is anywhere. */
        public int typeId() {
            return switch (parameter == null ? "" : parameter) {
                case "URL parameter" -> 1;
                case "Body parameter" -> 2;
                case "Cookie" -> 4;
                case "HTTP header" -> 8;
                case "JSON parameter" -> 37;
                default -> -1;   // any parameter; the engine has no type of its own for an XML attribute
            };
        }
        /** The name as the engine matches it: a whole-name expression, whatever the case. */
        public String regex() {
            String e = expression == null ? "" : expression.strip();
            return "(?i)" + ("Matches regex".equals(matchType) ? e : java.util.regex.Pattern.quote(e));
        }
    }

    /**
     * When a crawl is paused because the site is not answering: after this many requests in a row that were not
     * answered in time, or when this percentage of the requests were not. Zero turns a limit off.
     */
    public record PauseLimits(int consecutive, int percent) {
        public static final PauseLimits OFF = new PauseLimits(0, 0);
        public PauseLimits {
            consecutive = Math.max(0, consecutive);
            percent = Math.min(100, Math.max(0, percent));
        }
        public boolean any() { return consecutive > 0 || percent > 0; }
    }

    /**
     * How many of the insertion points of a request an audit uses.
     *
     * @param maxPerRequest the most points used in one request; the engine lists a request's points in its own order, and those
     *                      beyond the limit are left out. 0 is no limit.
     * @param frequentKinds the kinds of point treated as frequent, as the sum of the {@code INJECT_*} bits of the kinds: a
     *                      point of one of these kinds that is found in many requests is audited in the first
     *                      {@link #FREQUENT_AFTER} of them only. 0 is none.
     * @param firstArrayElementOnly only the first element of an array is audited, not each of them; the engine audits each
     *                      by default. An element is told by its name, so the leaves of the objects inside an array are not.
     */
    public record PointLimits(int maxPerRequest, int frequentKinds, boolean firstArrayElementOnly) {
        public static final PointLimits OFF = new PointLimits(0, 0, false);

        /** Limits that audit every element of an array. */
        public PointLimits(int maxPerRequest, int frequentKinds) { this(maxPerRequest, frequentKinds, false); }
        /** The number of requests a frequent point is audited in. */
        public static final int FREQUENT_AFTER = 10;
        /** The kinds of point the engine tells apart, which are the ones that can be called frequent. */
        public static final int FREQUENT_KINDS = INJECT_ALL;
        public PointLimits {
            maxPerRequest = Math.max(0, maxPerRequest);
            frequentKinds &= FREQUENT_KINDS;
        }
        public boolean any() { return maxPerRequest > 0 || frequentKinds != 0 || firstArrayElementOnly; }
    }

    /**
     * The settings of a custom configuration beyond the tier dials.
     * A timeout of -1 leaves the engine's own; 0 turns it off. A limit of 0 is no limit.
     * An empty User-Agent leaves the engine's own. A null list of skipped parameters leaves the engine's own list.
     */
    public record Options(
            boolean robots,          // read robots.txt for addresses
            boolean sitemap,         // read sitemap.xml for addresses
            boolean hiddenLinks,     // follow links found in comments
            boolean clickAll,        // browser crawl: click every element, not only links, buttons and inputs
            String userAgent,
            int crawlTimeoutSecs,
            int auditTimeoutSecs,
            int maxLocations,        // stop a site's crawl at this many unique locations
            int maxRequests,         // stop a site's crawl at this many requests
            java.util.List<Skip> skips,
            boolean graphqlCommon,   // ask the usual GraphQL addresses of each site for a schema
            int sitemapMax,          // take at most this many addresses from a site map (0 = all of them)
            boolean apiDefinitions,  // read the API definitions a crawl finds: the two below; off turns both off
            boolean wsdl,            // read the SOAP WSDL a crawl finds, and request its operations
            boolean graphql,         // ask a GraphQL endpoint for its schema (the usual addresses, when graphqlCommon is on)
            PauseLimits crawlPause,  // when to pause the crawl because requests are not answered
            PointLimits points       // how many of a request's insertion points the audit uses
    ) {
        /** Options without a limit on failed requests or on insertion points: what a configuration saved before there was one has. */
        public Options(boolean robots, boolean sitemap, boolean hiddenLinks, boolean clickAll, String userAgent, int crawlTimeoutSecs,
                       int auditTimeoutSecs, int maxLocations, int maxRequests, java.util.List<Skip> skips, boolean graphqlCommon,
                       int sitemapMax, boolean apiDefinitions, boolean wsdl, boolean graphql) {
            this(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips,
                    graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, PauseLimits.OFF);
        }

        /** Options without a limit on insertion points. */
        public Options(boolean robots, boolean sitemap, boolean hiddenLinks, boolean clickAll, String userAgent, int crawlTimeoutSecs,
                       int auditTimeoutSecs, int maxLocations, int maxRequests, java.util.List<Skip> skips, boolean graphqlCommon,
                       int sitemapMax, boolean apiDefinitions, boolean wsdl, boolean graphql, PauseLimits crawlPause) {
            this(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips,
                    graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, PointLimits.OFF);
        }

        public static final Options DEFAULT = new Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true, PauseLimits.OFF, PointLimits.OFF);

        /** Whether a site's WSDL is read: the group and the box are both ticked. */
        public boolean readsWsdl() { return apiDefinitions && wsdl; }

        /** Whether the usual GraphQL addresses are asked for a schema: the group, the box and the usual addresses are all ticked. */
        public boolean asksGraphql() { return apiDefinitions && graphql && graphqlCommon; }

        public Options {
            if (userAgent == null) userAgent = "";
            if (skips != null) skips = java.util.List.copyOf(skips);
            if (crawlPause == null) crawlPause = PauseLimits.OFF;
            if (points == null) points = PointLimits.OFF;
        }
    }

    // Injection points. These are Open Suite's own bits, as saved in a configuration; they are not the engine's, which has the
    // cookies and the URL path the other way round (see ZapApi#engineKinds), so every mask goes through that on its way to the engine.
    public static final int INJECT_QUERY   = 1;
    public static final int INJECT_BODY    = 2;
    public static final int INJECT_PATH    = 4;
    public static final int INJECT_HEADERS = 8;
    public static final int INJECT_COOKIE  = 16;
    /** Every injection point: query, body, URL path, headers and cookies. */
    public static final int INJECT_ALL =
            INJECT_QUERY | INJECT_BODY | INJECT_PATH | INJECT_HEADERS | INJECT_COOKIE;

    // Request-body content types (ZAP ScannerParam enabled-RPC bitmask). These
    // only fire when a request actually carries that content type, so enabling
    // them everywhere costs nothing on a traditional form-based site but makes a
    // scan test JSON/XML API parameters rather than silently skipping them.
    public static final int RPC_MULTIPART = 1;
    public static final int RPC_XML       = 2;
    public static final int RPC_JSON      = 4;
    public static final int RPC_GWT       = 8;
    public static final int RPC_ODATA     = 16;
    /** Every request-body content type we can test. */
    public static final int RPC_ALL =
            RPC_MULTIPART | RPC_XML | RPC_JSON | RPC_GWT | RPC_ODATA;

    /**
     * The configuration for a named tier. Coverage (every vector, every rule) and
     * the reporting threshold are held constant across all tiers; only crawl
     * depth, the AJAX discovery budget and the per-rule attack strength vary.
     * An unknown name falls back to "Balanced".
     */
    /** The names {@link #preset} has a configuration for. */
    public static final java.util.List<String> PRESET_NAMES = java.util.List.of("Lightweight", "Fast", "Balanced", "Deep");

    public static ScanConfig preset(String name) {
        return switch (name == null ? "" : name) {
            case "Lightweight" -> new ScanConfig(
                    "Lightweight",
                    2, 1, true,
                    true, 2, 5, 20,
                    "LOW", "MEDIUM",
                    INJECT_ALL, RPC_ALL, 0, 0);
            case "Fast" -> new ScanConfig(
                    "Fast",
                    5, 3, true,
                    true, 5, 10, 40,
                    "MEDIUM", "MEDIUM",
                    INJECT_ALL, RPC_ALL, 0, 0);
            // No time limit on either crawl: Deep ends when it runs out of pages.
            case "Deep" -> new ScanConfig(
                    "Deep",
                    0, 0, true,
                    true, 0, 0, 0,
                    "INSANE", "MEDIUM",
                    INJECT_ALL, RPC_ALL, 0, 0);
            case "Balanced" -> balanced();
            default -> balanced();
        };
    }

    private static ScanConfig balanced() {
        return new ScanConfig(
                "Balanced",
                10, 5, true,
                true, 10, 10, 0,
                "HIGH", "MEDIUM",
                INJECT_ALL, RPC_ALL, 0, 0);
    }

    /**
     * The configuration the plain crawl ("Spider") button uses: a moderate crawl
     * with no audit settings that matter (it never audits). Mirrors "Fast"'s
     * discovery budget.
     */
    public static ScanConfig crawlDefault() {
        return preset("Fast");
    }
}
