package osertsuite.engine;

/**
 * How a crawl trades coverage against time and load: a strategy and a speed.
 *
 * <p>The strategy is for the browser crawl, which drives a headless browser through the application. A faster one gives the page less
 * time to settle after a click or a reload and clicks each element once; a more complete one gives it more time, clicks an element again
 * where the page has changed, and fills inputs with random text. The speed is how hard the crawl presses on the site: how many pages the
 * plain crawl fetches at once, and how many browsers the browser crawl uses; it does not slow the audit. {@link #NORMAL} is the engine's own settings, which
 * are what a crawl used before there was a choice.
 */
public record CrawlPace(Strategy strategy, Speed speed) {

    /** What the browser crawl does about the time a page takes and about elements met again. */
    public enum Strategy {
        FASTEST(500, 500, true, false, "Fastest"),
        FASTER(750, 750, true, false, "Faster"),
        NORMAL(1000, 1000, true, true, "Normal"),
        MORE_COMPLETE(1500, 1500, false, true, "More complete"),
        MOST_COMPLETE(2500, 2500, false, true, "Most complete");

        private final int eventWaitMs, reloadWaitMs;
        private final boolean clickElementsOnce, randomInputs;
        private final String label;

        Strategy(int eventWaitMs, int reloadWaitMs, boolean clickElementsOnce, boolean randomInputs, String label) {
            this.eventWaitMs = eventWaitMs; this.reloadWaitMs = reloadWaitMs; this.clickElementsOnce = clickElementsOnce;
            this.randomInputs = randomInputs; this.label = label;
        }

        /** How long the browser waits after a click for the page to settle, in milliseconds. */
        public int eventWaitMs() { return eventWaitMs; }
        /** How long it waits after a reload, in milliseconds. */
        public int reloadWaitMs() { return reloadWaitMs; }
        /** Whether it clicks each element once; not, it clicks an element again in each state of the page it meets it in. */
        public boolean clickElementsOnce() { return clickElementsOnce; }
        /** Whether it fills inputs with random text. */
        public boolean randomInputs() { return randomInputs; }
        public String label() { return label; }
    }

    /** How hard the crawl presses on the site. */
    public enum Speed {
        FAST(4, false, "Fast"), NORMAL(2, false, "Normal"), SLOW(1, true, "Slow");

        /** The most fetching threads of a slow crawl, whatever the scan's thread count. */
        public static final int SLOW_THREADS = 2;

        private final int browsers;
        private final boolean capped;
        private final String label;

        Speed(int browsers, boolean capped, String label) { this.browsers = browsers; this.capped = capped; this.label = label; }

        /** How many browsers the browser crawl uses. */
        public int browsers() { return browsers; }
        public String label() { return label; }

        /** How many pages the plain crawl fetches at once, of the {@code threads} the scan has: all of them, or {@link #SLOW_THREADS} at most for a slow crawl. */
        public int threads(int threads) { return capped ? Math.max(1, Math.min(threads, SLOW_THREADS)) : threads; }
    }

    /** The engine's own settings: what a crawl used before there was a choice. */
    public static final CrawlPace NORMAL = new CrawlPace(Strategy.NORMAL, Speed.NORMAL);

    public CrawlPace {
        if (strategy == null) strategy = Strategy.NORMAL;
        if (speed == null) speed = Speed.NORMAL;
    }

    /** The strategy with this label, or {@link Strategy#NORMAL} for one that is not a label of one. */
    public static Strategy strategyLabelled(String label) {
        for (Strategy s : Strategy.values()) if (s.label().equals(label)) return s;
        return Strategy.NORMAL;
    }

    /** The speed with this label, or {@link Speed#NORMAL}. */
    public static Speed speedLabelled(String label) {
        for (Speed s : Speed.values()) if (s.label().equals(label)) return s;
        return Speed.NORMAL;
    }

    /** The strategy with this name, or {@link Strategy#NORMAL} for one that is not a name of one (a damaged saved value). */
    public static Strategy strategyNamed(String name) {
        try { return Strategy.valueOf(name); } catch (RuntimeException e) { return Strategy.NORMAL; }
    }

    /** The speed with this name, or {@link Speed#NORMAL}. */
    public static Speed speedNamed(String name) {
        try { return Speed.valueOf(name); } catch (RuntimeException e) { return Speed.NORMAL; }
    }
}
