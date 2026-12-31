package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** An audit of chosen requests puts the same passive finding on two addresses in one issue or in two, as its configuration says. */
public final class PassiveConsolidationTest {

    private static ScanConfig config(boolean consolidate) {
        ScanConfig.Options d = ScanConfig.Options.DEFAULT;
        return ScanConfig.crawlDefault().with(new ScanConfig.Options(d.robots(), d.sitemap(), d.hiddenLinks(), d.clickAll(), d.userAgent(), d.crawlTimeoutSecs(), d.auditTimeoutSecs(), d.maxLocations(), d.maxRequests(), d.skips(), d.graphqlCommon(), d.sitemapMax(), d.apiDefinitions(), d.wsdl(), d.graphql()).withCrawlPause(d.crawlPause()).withConsolidatePassive(consolidate));
    }

    public void run() {
        Harness.suite("consolidating passive findings");
        runCrawl();

        Harness.test("the same passive finding on two addresses is one issue or two, as the scan says", () -> {
            for (boolean consolidate : new boolean[]{true, false}) {
                try (Engine e = new Engine()) {
                    SuiteContext ctx = new SuiteContext();
                    ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "audit", "");
                    try {
                        HttpService svc = HttpService.parse("http://app.test:3000");
                        HttpMessage req = new HttpMessage("GET /a HTTP/1.1\r\nHost: app.test:3000\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                        new ZapScanner(ctx, e.api()).auditRequests(List.of(new ZapScanner.Item(svc, req)), true, config(consolidate), task);
                        Expect.equal(ctx.issues().size(), consolidate ? 1 : 2, consolidate ? "one issue for the host" : "one issue for each address");
                    } finally { ctx.scanChecks().close(); }
                } catch (Exception x) { throw new RuntimeException(x); }
            }
        });
    }

    public void runCrawl() {
        Harness.test("a crawl and audit says the same, and a query string makes an address of its own when findings are not consolidated", () -> {
            for (boolean consolidate : new boolean[]{true, false}) {
                try (Engine e = new Engine()) {
                    e.second = "http://app.test:3000/a?x=2";
                    e.first = "http://app.test:3000/a?x=1";
                    SuiteContext ctx = new SuiteContext();
                    ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "");
                    try {
                        ScanConfig base = config(consolidate);
                        ScanConfig cfg = new ScanConfig("t", 1, 1, true, false, 0, 0, 0, "MEDIUM", "MEDIUM", ScanConfig.INJECT_ALL, ScanConfig.RPC_ALL, 0, 0).with(base.more());
                        Thread t = new Thread(() -> {
                            try { new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", true, cfg, task); }
                            catch (Exception x) { /* looked at below */ }
                        }, "crawl-consolidation");
                        t.setDaemon(true);
                        t.start();
                        t.join(60_000);
                        Expect.isFalse(t.isAlive(), "the scan ends");
                        Expect.equal(ctx.issues().size(), consolidate ? 1 : 2, consolidate ? "one issue for the host" : "one issue for each address, the query string included");
                    } finally { task.cancel(); ctx.scanChecks().close(); }
                } catch (Exception x) { throw new RuntimeException(x); }
            }
        });
    }

    /** Stands in for the engine: an audit that is over at once, and two alerts of the same passive check on two addresses. */
    private static final class Engine implements AutoCloseable {
        volatile String first = "http://app.test:3000/a", second = "http://app.test:3000/a/b";
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String body = "{\"Result\":\"OK\",\"scan\":\"7\",\"status\":\"100\"}";
                if (path.contains("/context/action/newContext")) body = "{\"contextId\":\"1\"}";
                else if (path.contains("/core/view/alerts"))
                    body = "{\"alerts\":[" + alert("1", first) + "," + alert("2", second) + "]}";
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
        }

        private static String alert(String id, String url) {
            return "{\"id\":\"" + id + "\",\"name\":\"Missing header\",\"risk\":\"Low\",\"confidence\":\"High\",\"url\":\"" + url + "\",\"param\":\"\",\"attack\":\"\"}";
        }

        ZapApi api() { return new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), ""); }

        @Override public void close() { server.stop(0); }
    }
}
