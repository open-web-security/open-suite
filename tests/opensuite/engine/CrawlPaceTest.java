package opensuite.engine;

import com.sun.net.httpserver.HttpServer;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The crawl's strategy and speed: what each is, how a configuration keeps them, and what the engine is told. */
public final class CrawlPaceTest {

    public void run() {
        Harness.suite("crawl strategy and speed");

        Harness.test("the normal pace is the engine's own settings, so a crawl with no choice crawls as it did", () -> {
            CrawlPace.Strategy n = CrawlPace.Strategy.NORMAL;
            Expect.equal(n.eventWaitMs() + "," + n.reloadWaitMs() + "," + n.clickElementsOnce() + "," + n.randomInputs(), "1000,1000,true,true", "the engine's own for the browser crawl");
            Expect.equal(CrawlPace.Speed.NORMAL.browsers(), 2, "the two browsers a crawl always used");
            Expect.equal(CrawlPace.Speed.NORMAL.threads(24), 24, "and all the threads");
            Expect.equal(CrawlPace.NORMAL, new CrawlPace(null, null), "nothing named is normal");
            Expect.equal(ScanConfig.Options.DEFAULT.pace(), CrawlPace.NORMAL, "the default options and the older constructors");
        });

        Harness.test("a more complete strategy waits longer and clicks more, a faster one the reverse", () -> {
            CrawlPace.Strategy[] all = CrawlPace.Strategy.values();
            for (int i = 1; i < all.length; i++) {
                Expect.isTrue(all[i].eventWaitMs() >= all[i - 1].eventWaitMs() && all[i].reloadWaitMs() >= all[i - 1].reloadWaitMs(), all[i] + " waits no less than " + all[i - 1]);
                Expect.isTrue(all[i - 1].clickElementsOnce() || !all[i].clickElementsOnce(), all[i] + " does not click less than " + all[i - 1]);
                Expect.isTrue(!all[i - 1].randomInputs() || all[i].randomInputs(), all[i] + " fills no fewer inputs than " + all[i - 1]);
            }
            Expect.isFalse(CrawlPace.Strategy.FASTEST.randomInputs(), "the fastest fills none");
            Expect.isFalse(CrawlPace.Strategy.MOST_COMPLETE.clickElementsOnce(), "the most complete clicks an element again in each state");
            Expect.equal(all.length, 5, "the five of the page");
        });

        Harness.test("a faster crawl uses more browsers and threads, a slower one fewer and never more than two threads", () -> {
            Expect.isTrue(CrawlPace.Speed.FAST.browsers() > CrawlPace.Speed.NORMAL.browsers() && CrawlPace.Speed.NORMAL.browsers() > CrawlPace.Speed.SLOW.browsers(), "browsers");
            Expect.equal(CrawlPace.Speed.FAST.threads(10), 10, "fast: all");
            Expect.equal(CrawlPace.Speed.SLOW.threads(10), CrawlPace.Speed.SLOW_THREADS, "slow: two at most");
            Expect.equal(CrawlPace.Speed.SLOW.threads(1), 1, "and not more than the scan has");
            Expect.equal(CrawlPace.Speed.SLOW.threads(0), 1, "and at least one");
        });

        Harness.test("the threads of each site's crawl: shared between the sites, as the speed allows, and at least one", () -> {
            ScanConfig fast = configWith(new CrawlPace(CrawlPace.Strategy.NORMAL, CrawlPace.Speed.FAST)), slow = configWith(new CrawlPace(CrawlPace.Strategy.NORMAL, CrawlPace.Speed.SLOW));
            Expect.equal(ZapScanner.spiderThreadsPerSite(fast, 24, 1), 24, "fast, one site: all");
            Expect.equal(ZapScanner.spiderThreadsPerSite(fast, 24, 4), 6, "fast, four sites");
            Expect.equal(ZapScanner.spiderThreadsPerSite(slow, 24, 1), 2, "slow, one site: two");
            Expect.equal(ZapScanner.spiderThreadsPerSite(slow, 24, 5), 1, "slow, five sites: one each, as the note says");
            Expect.equal(ZapScanner.spiderThreadsPerSite(fast, 3, 5), 1, "never none");
            Expect.equal(ZapScanner.spiderThreadsPerSite(slow, 0, 0), 1, "nothing to share is one");
        });

        Harness.test("a strategy and a speed are found by their label on the page and by their name in a saved file, and an unknown one is normal", () -> {
            for (CrawlPace.Strategy s : CrawlPace.Strategy.values()) {
                Expect.equal(CrawlPace.strategyLabelled(s.label()), s, "label " + s.label());
                Expect.equal(CrawlPace.strategyNamed(s.name()), s, "name " + s.name());
            }
            for (CrawlPace.Speed s : CrawlPace.Speed.values()) {
                Expect.equal(CrawlPace.speedLabelled(s.label()), s, "label " + s.label());
                Expect.equal(CrawlPace.speedNamed(s.name()), s, "name " + s.name());
            }
            Expect.equal(CrawlPace.strategyLabelled("Quickest"), CrawlPace.Strategy.NORMAL, "an unknown label");
            Expect.equal(CrawlPace.strategyNamed("garbage"), CrawlPace.Strategy.NORMAL, "a damaged name");
            Expect.equal(CrawlPace.speedNamed(null), CrawlPace.Speed.NORMAL, "no name");
        });

        Harness.test("the engine's browser crawl is given the pool, the waits and the clicking of the pace, every time", () -> {
            try (Engine e = new Engine()) {
                new ZapScanner(new opensuite.core.SuiteContext(), e.api()).applyBrowserPace(configWith(new CrawlPace(CrawlPace.Strategy.MOST_COMPLETE, CrawlPace.Speed.SLOW)));
                Expect.equal(e.calls, List.of("setOptionNumberOfBrowsers Integer=1", "setOptionEventWait Integer=2500", "setOptionReloadWait Integer=2500",
                        "setOptionClickElemsOnce Boolean=false", "setOptionRandomInputs Boolean=true"), "the most complete, slow");
                e.calls.clear();
                new ZapScanner(new opensuite.core.SuiteContext(), e.api()).applyBrowserPace(configWith(CrawlPace.NORMAL));
                Expect.equal(e.calls, List.of("setOptionNumberOfBrowsers Integer=2", "setOptionEventWait Integer=1000", "setOptionReloadWait Integer=1000",
                        "setOptionClickElemsOnce Boolean=true", "setOptionRandomInputs Boolean=true"), "normal puts the engine's own back");
            } catch (Exception x) { throw new RuntimeException(x); }
        });
    }

    private static ScanConfig configWith(CrawlPace pace) {
        ScanConfig.Options d = ScanConfig.Options.DEFAULT;
        return ScanConfig.crawlDefault().with(new ScanConfig.Options(d.robots(), d.sitemap(), d.hiddenLinks(), d.clickAll(), d.userAgent(), d.crawlTimeoutSecs(),
                d.auditTimeoutSecs(), d.maxLocations(), d.maxRequests(), d.skips(), d.graphqlCommon(), d.sitemapMax(), d.apiDefinitions(), d.wsdl(), d.graphql(),
                d.crawlPause(), pace));
    }

    /** Stands in for the engine: it notes the options of the browser crawl it is given. */
    private static final class Engine implements AutoCloseable {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                if (path.contains("/ajaxSpider/action/setOption")) {
                    String query = x.getRequestURI().getRawQuery() == null ? "" : URLDecoder.decode(x.getRequestURI().getRawQuery(), StandardCharsets.UTF_8).replaceAll("apikey=[^&]*&?", "").replaceAll("&$", "");
                    calls.add(path.replaceAll("/+$", "").substring(path.replaceAll("/+$", "").lastIndexOf('/') + 1) + " " + query);
                }
                byte[] out = "{\"Result\":\"OK\"}".getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
        }

        ZapApi api() { return new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), ""); }

        @Override public void close() { server.stop(0); }
    }
}
