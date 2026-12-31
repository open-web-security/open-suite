package osertsuite.engine;

/**
 * An immutable bundle of the real engine settings a scan runs with. OSERT Suite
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
     * When a crawl or an audit is paused because the site is not answering: after this many requests in a row that were not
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
     * The audit checks a scan runs that differ from the engine's own choice: those ticked that the engine has off ({@code enable}), and
     * those unticked that it has on ({@code disable}), by the number the engine gives each. Every other check is as the engine has it. A
     * scan with a choice runs under a policy of its own, so the engine's choice is not changed for anything else.
     */
    public record CheckChoice(java.util.Set<String> enable, java.util.Set<String> disable) {
        public static final CheckChoice NONE = new CheckChoice(java.util.Set.of(), java.util.Set.of());
        /** The most numbers kept in each list: more than the engine has rules. */
        public static final int MOST = 1000;
        public CheckChoice {
            enable = clean(enable);
            disable = clean(disable);
            disable.forEach(enable::remove);   // a check cannot be both: off wins, the safer
            enable = java.util.Collections.unmodifiableSet(enable);
            disable = java.util.Collections.unmodifiableSet(disable);
        }
        private static java.util.Set<String> clean(java.util.Set<String> ids) {
            java.util.Set<String> out = new java.util.TreeSet<>();
            if (ids != null) for (String id : ids)
                if (id != null && id.matches("[0-9A-Za-z_-]{1,20}") && out.size() < MOST) out.add(id);
            return out;
        }
        public boolean any() { return !enable.isEmpty() || !disable.isEmpty(); }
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
     * @param failChecks a point whose probes have failed this many times in a row (sent, and no answer) is left out of the checks
     *                      that come after, in that request. 0 is never.
     */
    public record PointLimits(int maxPerRequest, int frequentKinds, boolean firstArrayElementOnly, int failChecks) {
        public static final PointLimits OFF = new PointLimits(0, 0, false, 0);

        /** The most failed probes in a row that can be asked for: the most the engine's add-on takes. */
        public static final int MOST_FAIL_CHECKS = 10_000;

        /** Limits that leave out no point for failing. */
        public PointLimits(int maxPerRequest, int frequentKinds, boolean firstArrayElementOnly) { this(maxPerRequest, frequentKinds, firstArrayElementOnly, 0); }

        /** Limits that audit every element of an array. */
        public PointLimits(int maxPerRequest, int frequentKinds) { this(maxPerRequest, frequentKinds, false); }
        /** The number of requests a frequent point is audited in. */
        public static final int FREQUENT_AFTER = 10;
        /** The kinds of point the engine tells apart, which are the ones that can be called frequent. */
        public static final int FREQUENT_KINDS = INJECT_ALL;
        public PointLimits {
            maxPerRequest = Math.max(0, maxPerRequest);
            frequentKinds &= FREQUENT_KINDS;
            failChecks = Math.max(0, Math.min(MOST_FAIL_CHECKS, failChecks));
        }
        public boolean any() { return maxPerRequest > 0 || frequentKinds != 0 || firstArrayElementOnly || failChecks > 0; }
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
            PauseLimits auditPause,  // when to pause the audit for the same reason
            int crawlRetries,  // follow-up passes after the crawl that ask again for the requests that were not answered (0 = none)
            int authFailures,  // session checks in a row that find the application logged out before the scan acts on it (1 to MOST_AUTH_FAILURES)
            boolean consolidatePassive,  // a passive finding on many addresses is one issue for the host, not one for each address
            boolean maintainSession,  // keep the scan's session: check it while the scan runs, log in again or pause when it ends
            CrawlPace pace,  // the crawl's strategy and speed
            CheckChoice checks,  // the audit checks this scan runs that differ from the engine's own choice
            PointLimits points  // how many of a request's insertion points the audit uses
    ) {
        /** The most follow-up passes a crawl makes; a pass that finds nothing to ask again ends them sooner. */
        public static final int MOST_RETRIES = 10;

        /** What a scan counted before the number was a setting: it acts on the second logged-out answer in a row. */
        public static final int DEFAULT_AUTH_FAILURES = 2;
        public static final int MIN_AUTH_FAILURES = 1, MOST_AUTH_FAILURES = 10;

        /** A number of authentication failures brought into {@link #MIN_AUTH_FAILURES} to {@link #MOST_AUTH_FAILURES}. */
        public static int clampAuthFailures(int n) { return Math.min(MOST_AUTH_FAILURES, Math.max(MIN_AUTH_FAILURES, n)); }

        /** Options with every later setting as it was before there was one: what a configuration saved long ago has. */
        public Options(boolean robots, boolean sitemap, boolean hiddenLinks, boolean clickAll, String userAgent, int crawlTimeoutSecs,
                       int auditTimeoutSecs, int maxLocations, int maxRequests, java.util.List<Skip> skips, boolean graphqlCommon,
                       int sitemapMax, boolean apiDefinitions, boolean wsdl, boolean graphql) {
            this(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips,
                    graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, PauseLimits.OFF, PauseLimits.OFF, 0, DEFAULT_AUTH_FAILURES, true, true, CrawlPace.NORMAL, CheckChoice.NONE, PointLimits.OFF);
        }

        public static final Options DEFAULT = new Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true);

        /** Whether a site's WSDL is read: the group and the box are both ticked. */
        public boolean readsWsdl() { return apiDefinitions && wsdl; }

        /** Whether the usual GraphQL addresses are asked for a schema: the group, the box and the usual addresses are all ticked. */
        public boolean asksGraphql() { return apiDefinitions && graphql && graphqlCommon; }

        public Options {
            if (userAgent == null) userAgent = "";
            if (skips != null) skips = java.util.List.copyOf(skips);
            if (crawlPause == null) crawlPause = PauseLimits.OFF;
            if (auditPause == null) auditPause = PauseLimits.OFF;
            crawlRetries = Math.min(MOST_RETRIES, Math.max(0, crawlRetries));
            authFailures = clampAuthFailures(authFailures);
            if (pace == null) pace = CrawlPace.NORMAL;
            if (checks == null) checks = CheckChoice.NONE;
            if (points == null) points = PointLimits.OFF;
        }

        // Each later setting is given by name, so that a new one changes no call that does not set it.
        public Options withCrawlPause(PauseLimits v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, v, auditPause, crawlRetries, authFailures, consolidatePassive, maintainSession, pace, checks, points); }
        public Options withAuditPause(PauseLimits v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, v, crawlRetries, authFailures, consolidatePassive, maintainSession, pace, checks, points); }
        public Options withCrawlRetries(int v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, auditPause, v, authFailures, consolidatePassive, maintainSession, pace, checks, points); }
        public Options withAuthFailures(int v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, auditPause, crawlRetries, v, consolidatePassive, maintainSession, pace, checks, points); }
        public Options withConsolidatePassive(boolean v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, auditPause, crawlRetries, authFailures, v, maintainSession, pace, checks, points); }
        public Options withMaintainSession(boolean v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, auditPause, crawlRetries, authFailures, consolidatePassive, v, pace, checks, points); }
        public Options withPace(CrawlPace v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, auditPause, crawlRetries, authFailures, consolidatePassive, maintainSession, v, checks, points); }
        public Options withChecks(CheckChoice v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, auditPause, crawlRetries, authFailures, consolidatePassive, maintainSession, pace, v, points); }
        public Options withPoints(PointLimits v) { return new Options(robots, sitemap, hiddenLinks, clickAll, userAgent, crawlTimeoutSecs, auditTimeoutSecs, maxLocations, maxRequests, skips, graphqlCommon, sitemapMax, apiDefinitions, wsdl, graphql, crawlPause, auditPause, crawlRetries, authFailures, consolidatePassive, maintainSession, pace, checks, v); }
    }

    // Injection points. These are OSERT Suite's own bits, as saved in a configuration; they are not the engine's, which has the
    // cookies and the URL path the other way round (see ZapApi#engineKinds), so every mask goes through that on its way to the engine.
    public static final int INJECT_QUERY   = 1;
    public static final int INJECT_BODY    = 2;
    public static final int INJECT_PATH    = 4;
    public static final int INJECT_HEADERS = 8;
    public static final int INJECT_COOKIE  = 16;
    /**
     * The names of parameters, as places for a payload (in the query and in a form body). It is not one of the engine's own kinds and
     * is not in {@link #INJECT_ALL}: OSERT Suite's add-on adds it, and only when it is asked for.
     */
    public static final int INJECT_NAME    = 64;
    /**
     * The leaves of the JSON that a query or form parameter carries, as places for a payload. Like {@link #INJECT_NAME} it is not one
     * of the engine's own kinds and is not in {@link #INJECT_ALL}. A configuration saved before it existed has it off, as it was.
     */
    public static final int INJECT_NESTED  = 128;
    /**
     * The payload relocation rules, one bit each, from {@link #RELOCATE_FIRST} up to {@link #RELOCATE_ALL}: a parameter of one place (the
     * URL query, the body, the cookies) is taken out of it and put in another with each payload as its value. In the order of the panel:
     * URL to body, URL to cookie, body to URL, body to cookie, cookie to URL, cookie to body. Not in {@link #INJECT_ALL}, as the others
     * above; {@link #RELOCATION_SHIFT} brings them down to the add-on's bits. The bits above them are not used.
     */
    public static final int RELOCATE_FIRST = 256, RELOCATE_ALL = 63 << 8, RELOCATION_SHIFT = 8;
    /** The most parameters a place may have for any of them to be moved. The add-on's {@code Relocation.MOST_PAIRS} says the same. */
    public static final int MOST_RELOCATED_PARAMETERS = 200;
    /** The most leaves of one parameter's JSON that are audited: the first ones. The add-on's {@code NestedJson.MAX_LEAVES} says the same. */
    public static final int MOST_NESTED_LEAVES = 50;
    /** Every injection point of the engine's own: query, body, URL path, headers and cookies. */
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

    /** The names {@link #preset} has a configuration for. */
    public static final java.util.List<String> PRESET_NAMES = java.util.List.of("Lightweight", "Fast", "Balanced", "Deep");

    /** The places the two quick scan types put payloads in: the values of URL, body and cookie parameters, and what is nested in them. */
    static final int INJECT_QUICK = INJECT_QUERY | INJECT_BODY | INJECT_COOKIE | INJECT_NESTED;
    /** Every place a payload can go: what the fuller scan types and Custom use. */
    static final int INJECT_FULL = INJECT_ALL | INJECT_NAME | INJECT_NESTED;

    /**
     * The insertion points every scan type starts with: at most 30 in a request, the first element of an array, and a point
     * whose probes get no answer twice in a row left out of the checks that follow.
     */
    public static final PointLimits POINTS_USUAL = new PointLimits(30, 0, true, 2);

    /**
     * The later options of a scan type: it pauses its crawl and its audit after this many requests in a row that time out (0 = never),
     * makes one follow-up pass after the crawl, and starts with {@link #POINTS_USUAL}.
     */
    private static Options typed(int crawlPause, int auditPause) {
        return Options.DEFAULT.withCrawlPause(new PauseLimits(crawlPause, 0)).withAuditPause(new PauseLimits(auditPause, 0))
                .withCrawlRetries(1).withPoints(POINTS_USUAL);
    }

    /**
     * The configuration of a scan type. Every type runs every rule and reports from the same threshold. The types differ in how far
     * they crawl, how hard each rule attacks, where payloads are placed (the two quick types use {@link #INJECT_QUICK}, the fuller
     * ones {@link #INJECT_FULL}) and when a crawl or an audit that gets no answers pauses. An unknown name is "Balanced".
     */
    public static ScanConfig preset(String name) {
        return switch (name == null ? "" : name) {
            case "Lightweight" -> new ScanConfig(
                    "Lightweight",
                    2, 1, true,
                    true, 2, 5, 20,
                    "LOW", "MEDIUM",
                    INJECT_QUICK, RPC_ALL, 0, 0).with(typed(0, 0));
            case "Fast" -> new ScanConfig(
                    "Fast",
                    5, 3, true,
                    true, 5, 10, 40,
                    "MEDIUM", "MEDIUM",
                    INJECT_QUICK, RPC_ALL, 0, 0).with(typed(50, 60));
            // No time limit on either crawl: Deep ends when it runs out of pages.
            case "Deep" -> new ScanConfig(
                    "Deep",
                    0, 0, true,
                    true, 0, 0, 0,
                    "INSANE", "MEDIUM",
                    INJECT_FULL, RPC_ALL, 0, 0).with(typed(30, 0));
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
                INJECT_FULL, RPC_ALL, 0, 0).with(typed(15, 60));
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
