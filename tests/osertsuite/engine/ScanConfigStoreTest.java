package osertsuite.engine;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Saved scan configurations round-trip through the library exactly, and names
 * are safe to use as file names. Runs against a throwaway home directory.
 */
public final class ScanConfigStoreTest {

    /** The store throws IOException; the harness takes a plain Runnable. */
    private static void save(String name, ScanConfig c) {
        try { ScanConfigStore.save(name, c); } catch (java.io.IOException e) { throw new RuntimeException(e); }
    }

    private static ScanConfig load(String name) {
        try { return ScanConfigStore.load(name); } catch (java.io.IOException e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("scan configuration library");

        String home = System.getProperty("user.home");
        Path tmp;
        try { tmp = Files.createTempDirectory("osertsuite-configs"); }
        catch (Exception e) { throw new RuntimeException(e); }
        System.setProperty("user.home", tmp.toString());
        try {
            Harness.test("the options of a custom configuration are saved with it", () -> {
                ScanConfig.Options o = new ScanConfig.Options(false, true, false, true, "Probe/1.0 (test)", 0, 45, 1500, 20000,
                        java.util.List.of(new ScanConfig.Skip("Cookie", "Is", "asp.net_sessionid", false),
                                new ScanConfig.Skip("XML attribute", "Matches regex", "xmlns.*", true)), true, 250, false, true, false);
                save("With options", ScanConfig.preset("Fast").with(o));
                Expect.equal(load("With options").more(), o, "every option, and both lists of parameters");
                save("Plain", ScanConfig.preset("Fast").with(ScanConfig.Options.DEFAULT));   // a scan type has options of its own: this one has none
                Expect.equal(load("Plain").more(), ScanConfig.Options.DEFAULT, "a configuration without them keeps the engine's own");
            });

            Harness.test("the limits on unanswered requests are saved, and a configuration saved without them has none", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(new ScanConfig.PauseLimits(12, 40)).withAuditPause(new ScanConfig.PauseLimits(7, 3));
                save("Patient", ScanConfig.preset("Fast").with(o));
                Expect.equal(load("Patient").more().crawlPause(), new ScanConfig.PauseLimits(12, 40), "both limits come back");
                Expect.equal(load("Patient").more().auditPause(), new ScanConfig.PauseLimits(7, 3), "and the audit's");
                Expect.equal(load("Plain").more().auditPause(), ScanConfig.PauseLimits.OFF, "none for one saved without them");
                Expect.equal(load("Plain").more().crawlPause(), ScanConfig.PauseLimits.OFF, "none for one saved before there were limits");
            });

            Harness.test("the follow-up passes of a crawl are saved, none for a configuration saved without them, and the number is kept in range", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withCrawlRetries(3);
                save("Persistent", ScanConfig.preset("Fast").with(o));
                Expect.equal(load("Persistent").more().crawlRetries(), 3, "the passes come back");
                Expect.equal(load("Plain").more().crawlRetries(), 0, "none for one saved before there were any");
                Expect.equal(new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withCrawlRetries(-4).crawlRetries(), 0, "a negative number is none");
                Expect.equal(new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withCrawlRetries(5000).crawlRetries(), ScanConfig.Options.MOST_RETRIES, "a number past the most is the most");
            });

            Harness.test("the authentication failures in a row are saved, two for a configuration saved without them, and kept in range", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withAuthFailures(5);
                save("Strict", ScanConfig.preset("Fast").with(o));
                Expect.equal(load("Strict").more().authFailures(), 5, "the number comes back");
                Expect.equal(load("Plain").more().authFailures(), ScanConfig.Options.DEFAULT_AUTH_FAILURES, "two for one saved before there was a setting");
                Expect.equal(new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withAuthFailures(0).authFailures(), 1, "none is one");
                Expect.equal(new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withAuthFailures(99).authFailures(), ScanConfig.Options.MOST_AUTH_FAILURES, "too many is the most");
            });

            Harness.test("whether passive findings are consolidated is saved, and is on for a configuration saved without it", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withConsolidatePassive(false);
                save("Spread", ScanConfig.preset("Fast").with(o));
                Expect.isFalse(load("Spread").more().consolidatePassive(), "off comes back off");
                Expect.isTrue(load("Plain").more().consolidatePassive(), "on for one saved before there was a choice");
                Expect.isTrue(ScanConfig.Options.DEFAULT.consolidatePassive(), "and for the default");
            });

            Harness.test("whether the session is maintained is saved, and is on for a configuration saved without it", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withMaintainSession(false);
                save("Hands off", ScanConfig.preset("Fast").with(o));
                Expect.isFalse(load("Hands off").more().maintainSession(), "off comes back off");
                Expect.isTrue(load("Plain").more().maintainSession(), "on for one saved before there was a choice");
            });

            Harness.test("the crawl's strategy and speed are saved, normal for a configuration saved without them or with damaged ones", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withPace(new CrawlPace(CrawlPace.Strategy.FASTER, CrawlPace.Speed.SLOW));
                save("Gentle", ScanConfig.preset("Fast").with(o));
                Expect.equal(load("Gentle").more().pace(), new CrawlPace(CrawlPace.Strategy.FASTER, CrawlPace.Speed.SLOW), "both come back");
                Expect.equal(load("Plain").more().pace(), CrawlPace.NORMAL, "normal for one saved before there was a choice");
                java.util.Properties p = new java.util.Properties();
                p.setProperty("crawlStrategy", "Quickest");
                p.setProperty("crawlSpeed", "");
                Expect.equal(ScanConfigStore.options(p).pace(), CrawlPace.NORMAL, "and for damaged values");
            });

            Harness.test("the checks chosen for a scan are saved, and a configuration saved without them has none", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withChecks(new ScanConfig.CheckChoice(java.util.Set.of("40012", "6"), java.util.Set.of("90020")));
                save("Chosen", ScanConfig.preset("Fast").with(o));
                Expect.equal(load("Chosen").more().checks(), o.checks(), "the numbers come back");
                Expect.equal(load("Plain").more().checks(), ScanConfig.CheckChoice.NONE, "none for one saved before there was a choice");
            });

            Harness.test("a saved list of checks that is damaged gives the numbers that can be used and no more", () -> {
                java.util.Properties p = new java.util.Properties();
                p.setProperty("checksEnable", " 6 ,, ;drop table,40012,6");
                p.setProperty("checksDisable", "x".repeat(40) + ",90020");
                ScanConfig.Options o = ScanConfigStore.options(p);
                Expect.equal(o.checks().enable().toString(), "[40012, 6]", "enable");
                Expect.equal(o.checks().disable().toString(), "[90020]", "disable");
            });

            Harness.test("a damaged limit on unanswered requests is none, and one out of range is brought into it", () -> {
                Expect.equal(new ScanConfig.PauseLimits(-5, 250), new ScanConfig.PauseLimits(0, 100), "negative is off, over a hundred percent is a hundred");
                Expect.isFalse(new ScanConfig.PauseLimits(0, 0).any(), "two zeros set nothing");
                Expect.isTrue(new ScanConfig.PauseLimits(0, 1).any(), "a share alone is a limit");
            });

            Harness.test("the limits on insertion points are saved, and a configuration saved without them has none", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withPoints(new ScanConfig.PointLimits(25, ScanConfig.INJECT_COOKIE | ScanConfig.INJECT_HEADERS, true));
                save("Narrow", ScanConfig.preset("Fast").with(o));
                Expect.equal(load("Narrow").more().points(), new ScanConfig.PointLimits(25, ScanConfig.INJECT_COOKIE | ScanConfig.INJECT_HEADERS, true),
                        "the number and the kinds come back");
                Expect.equal(load("Plain").more().points(), ScanConfig.PointLimits.OFF, "none for one saved before there were limits");
            });

            Harness.test("the number of failed probes that leaves a point out is saved with the other limits", () -> {
                ScanConfig.Options o = new ScanConfig.Options(true, true, true, false, "", -1, -1, 0, 0, null, false, 0, true, true, true).withCrawlPause(ScanConfig.PauseLimits.OFF).withPoints(new ScanConfig.PointLimits(25, 0, true, 3));
                save("Failing", ScanConfig.preset("Fast").with(o));
                Expect.equal(load("Failing").more().points(), new ScanConfig.PointLimits(25, 0, true, 3), "it comes back");
                Expect.equal(load("Plain").more().points().failChecks(), 0, "none for one saved before it was");
            });

            Harness.test("a saved configuration loads back with every value intact", () -> {
                ScanConfig c = new ScanConfig("mine", 7, 15, false, true, 20, 4, 300,
                        "HIGH", "LOW", ScanConfig.INJECT_QUERY | ScanConfig.INJECT_COOKIE,
                        ScanConfig.RPC_JSON, 250, 90);
                save("Night run", c);
                ScanConfig back = load("Night run");
                Expect.equal(back.name(), "Night run", "name is the library name");
                Expect.equal(back.crawlDepth(), 7, "crawl depth");
                Expect.equal(back.crawlDurationMin(), 15, "crawl duration");
                Expect.isTrue(!back.submitForms(), "submit forms off");
                Expect.isTrue(back.ajaxSpider(), "ajax on");
                Expect.equal(back.ajaxMaxDurationMin(), 20, "ajax duration");
                Expect.equal(back.ajaxMaxDepth(), 4, "ajax depth");
                Expect.equal(back.ajaxMaxStates(), 300, "ajax states");
                Expect.equal(back.attackStrength(), "HIGH", "strength");
                Expect.equal(back.alertThreshold(), "LOW", "threshold");
                Expect.equal(back.injectableMask(), ScanConfig.INJECT_QUERY | ScanConfig.INJECT_COOKIE, "injection");
                Expect.equal(back.rpcMask(), ScanConfig.RPC_JSON, "body types");
                Expect.equal(back.delayMs(), 250, "delay");
                Expect.equal(back.scanDurationMin(), 90, "scan duration");
            });

            Harness.test("names list sorted, exist, and delete", () -> {
                save("beta", ScanConfig.preset("Fast"));
                save("alpha", ScanConfig.preset("Deep"));
                Expect.isTrue(ScanConfigStore.names().indexOf("alpha") < ScanConfigStore.names().indexOf("beta"),
                        "sorted by name");
                Expect.isTrue(ScanConfigStore.exists("alpha"), "exists");
                Expect.isTrue(ScanConfigStore.delete("alpha"), "deleted");
                Expect.isTrue(!ScanConfigStore.exists("alpha"), "gone");
            });

            Harness.test("a name with path characters cannot escape the library directory", () -> {
                save("../escape/me", ScanConfig.preset("Fast"));
                Expect.isTrue(!Files.exists(tmp.resolve("escape")), "nothing written outside the library");
                Expect.isTrue(ScanConfigStore.exists("../escape/me"), "still retrievable under its own name");
            });

            Harness.test("a damaged configuration file is refused with an IOException, which the wizard reports", () -> {
                // A broken backslash-u escape makes Properties.load throw IllegalArgumentException,
                // which the New scan wizard's catch (IOException only) let through to the event thread.
                Path dir = tmp.resolve(".osertsuite/scan-configs");
                try { Files.createDirectories(dir); Files.writeString(dir.resolve("Damaged.properties"), "name=x\\u00zz\n"); }
                catch (java.io.IOException e) { throw new RuntimeException(e); }
                Throwable thrown = null;
                try { ScanConfigStore.load("Damaged"); } catch (Throwable t) { thrown = t; }
                Expect.isTrue(thrown instanceof java.io.IOException, "an IOException, got " + thrown);
            });

            Harness.test("a damaged count of skipped parameters does not keep the loader busy", () -> {
                // The count is read from the file; two billion of them was a loop of
                // two billion lookups on the event thread, with the window frozen.
                Path dir = tmp.resolve(".osertsuite/scan-configs");
                try {
                    Files.createDirectories(dir);
                    Files.writeString(dir.resolve("Huge count.properties"),
                            "skips=2147483647\nskip.0=false\\tCookie\\tIs\\tsid\n");
                } catch (java.io.IOException e) { throw new RuntimeException(e); }
                ScanConfig[] back = new ScanConfig[1];
                Thread t = new Thread(() -> back[0] = load("Huge count"), "load huge count");
                t.setDaemon(true);
                t.start();
                try { t.join(5_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                Expect.isTrue(!t.isAlive(), "the configuration loaded within five seconds");
                Expect.equal(back[0].more().skips(), java.util.List.of(new ScanConfig.Skip("Cookie", "Is", "sid", false)),
                        "the one skipped parameter the file holds");
            });
        } finally {
            System.setProperty("user.home", home);
            // The folder made for the test goes with it.
            try (java.util.stream.Stream<Path> all = Files.walk(tmp)) {
                all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } });
            } catch (Exception ignored) { }
        }
    }
}
