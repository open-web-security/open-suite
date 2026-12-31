package osertsuite.engine;

import osertsuite.core.HttpService;

/**
 * Decides when the crawl or the audit of one site should be paused because the site has stopped answering.
 *
 * <p>The engine's add-on counts the requests the crawl has sent to the site, how many were answered and how many
 * were not answered in time (see {@link ZapApi#outcomes}). The counts run from when the engine started, so the watch
 * keeps the counts it began with and judges only what came after. Two limits can be set: a number of requests in a
 * row that failed, and a share of all the requests. The share is only judged once enough requests have been
 * answered or have failed for it to mean something.
 */
final class FailureWatch {

    /** Requests that must have been answered or failed before the percentage counts: two failures of three say nothing of a site. */
    static final int MIN_FOR_PERCENT = 20;

    private final ScanConfig.PauseLimits limits;
    private final String hostPort;
    private final boolean audit;
    private ZapApi.Outcome began;

    /**
     * @param hostPort the site as the engine's add-on names it
     * @param audit    whether it is the audit's requests that are watched, and not the crawl's
     * @param began    the counts when the crawl or the audit began
     */
    FailureWatch(ScanConfig.PauseLimits limits, String hostPort, boolean audit, ZapApi.Outcome began) {
        this.limits = limits;
        this.hostPort = hostPort;
        this.audit = audit;
        this.began = began;
    }

    /** A site's address as the add-on names it: host:port in lower case, with the port the scheme implies when none is written. */
    static String hostPort(String site) {
        HttpService s = HttpService.parse(site);
        return s == null ? site.toLowerCase(java.util.Locale.ROOT) : s.host().toLowerCase(java.util.Locale.ROOT) + ":" + s.port();
    }

    /** The counts of the requests of the crawl, or of the audit, to the site as they stand. */
    ZapApi.Outcome read(ZapApi api) throws Exception {
        ZapApi.SiteOutcomes both = api.outcomes(hostPort);
        return audit ? both.audit() : both.crawl();
    }

    /** Which part of the scan this watches, as the words for it in a message: "Crawl" or "Audit". */
    String what() { return audit ? "Audit" : "Crawl"; }

    /** Count from here on: used when the crawl goes on after a pause, so what caused the pause is not held against it again. */
    void restart(ZapApi.Outcome now) { began = now; }

    /** Why the crawl should pause, as a sentence for the task's log, or null while the site is answering well enough. */
    String reason(ZapApi.Outcome now) {
        // The engine was restarted: its counts began again, and are below the ones this watch began with.
        if (now.sent() < began.sent()) began = ZapApi.Outcome.NONE;
        long answered = now.answered() - began.answered();
        long failed = now.failed() - began.failed();
        // Failures counted since the last answer: all of them when an answer has come since the start, else only the new ones.
        long inARow = answered > 0 ? now.streak() : Math.max(0, now.streak() - began.streak());
        if (limits.consecutive() > 0 && inARow >= limits.consecutive())
            return inARow + " requests in a row got no answer in time";
        long judged = answered + failed;
        if (limits.percent() > 0 && judged >= MIN_FOR_PERCENT && failed * 100 >= (long) limits.percent() * judged)
            return failed + " of " + judged + " requests (" + (failed * 100 / judged) + "%) got no answer in time";
        return null;
    }
}
