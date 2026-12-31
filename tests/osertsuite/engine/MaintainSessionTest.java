package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** A scan that is not to maintain its session sends the session and never checks it: it does not log in again or pause when it ends. */
public final class MaintainSessionTest {

    private static ScanConfig config(boolean maintain) {
        ScanConfig.Options d = ScanConfig.Options.DEFAULT;
        return ScanConfig.crawlDefault().with(new ScanConfig.Options(d.robots(), d.sitemap(), d.hiddenLinks(), d.clickAll(), d.userAgent(), d.crawlTimeoutSecs(), d.auditTimeoutSecs(), d.maxLocations(), d.maxRequests(), d.skips(), d.graphqlCommon(), d.sitemapMax(), d.apiDefinitions(), d.wsdl(), d.graphql()).withCrawlPause(d.crawlPause()).withMaintainSession(maintain));
    }

    public void run() {
        Harness.suite("maintaining the session");

        Harness.test("a login for a scan that does not maintain its session is one that is not monitored, and the login it came from is not changed", () -> {
            ScanAuth auth = new ScanAuth();
            Expect.isTrue(auth.monitor, "monitored by default");
            Expect.isTrue(auth.maintaining(true) == auth, "a scan that maintains it uses the login as it is");
            ScanAuth quiet = auth.maintaining(false);
            Expect.isFalse(quiet.monitor, "not monitored");
            Expect.isTrue(auth.monitor, "the login it came from still is");
            ScanAuth off = new ScanAuth();
            off.monitor = false;
            Expect.isTrue(off.maintaining(false) == off, "a login that was not monitored stays so");
            Expect.isTrue(off.maintaining(true) == off, "and asking to maintain does not turn monitoring on: the login's own choice stands");
        });

        Harness.test("a scan with no login has no guard to speak of, whatever it says about maintaining", () -> {
            SessionGuard guard = SessionGuard.forScan(new SuiteContext(), null, null, config(false), List.of(), new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", ""));
            Expect.isTrue(guard.checks().isEmpty() && guard.headers().isEmpty(), "nothing to watch");
        });

        Harness.test("a session that ends is paused for when it is maintained, and nothing is checked or paused when it is not", () -> {
            for (boolean maintain : new boolean[]{true, false}) {
                try (App app = new App(); Engine engine = new Engine()) {
                    ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "");
                    SuiteContext ctx = new SuiteContext();
                    ScanAuth auth = new ScanAuth();
                    auth.mode = ScanAuth.Mode.BROWSER;
                    auth.follow = false;
                    auth.headers.add(new ScanAuth.Header(app.service.url(), "Cookie", "sid=good"));
                    ScanAuth.Check check = new ScanAuth.Check(app.service, new HttpMessage(Bytes.bytes("GET /me HTTP/1.1\r\nHost: 127.0.0.1:" + app.port() + "\r\n\r\n")));
                    check.text = "alice";
                    auth.checks.add(check);
                    SessionGuard guard = SessionGuard.forScan(ctx, engine.api(), auth, config(maintain), List.of(new ZapScanner.Seed(app.service, app.service.url() + "/")), task);
                    try {
                        guard.begin();
                        app.expire();
                        if (maintain) {
                            waitFor(() -> "Waiting for login".equals(task.note()), "the scan pauses for a login");
                            Expect.equal(task.state(), ScanTask.State.PAUSED, "paused");
                        } else {
                            Thread.sleep(3_000);   // long enough for several looks at the session, were it watched
                            Expect.equal(app.hits.get(), 0, "no check was sent");
                            Expect.isTrue(guard.checks().isEmpty(), "none is in use");
                            Expect.isTrue(task.session().contains("Not monitored"), "said so: " + task.session());
                            Expect.isFalse(task.state() == ScanTask.State.PAUSED, "never paused");
                        }
                        Expect.isTrue(guard.headers().size() == 1, "the session is sent either way");
                    } finally {
                        guard.end();
                        task.cancel();
                        ctx.scanChecks().close();
                    }
                } catch (Exception x) { throw new RuntimeException(x); }
            }
        });
    }

    private static void waitFor(java.util.function.BooleanSupplier condition, String what) {
        long end = System.currentTimeMillis() + 30_000;
        try {
            while (!condition.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Expect.isTrue(condition.getAsBoolean(), "timed out waiting: " + what);
    }

    /** An application whose /me page says who is logged in while its session lasts. */
    private static final class App implements AutoCloseable {
        final HttpServer server;
        final HttpService service;
        final AtomicInteger hits = new AtomicInteger();
        volatile boolean alive = true;

        App() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                if (x.getRequestURI().getPath().equals("/me")) hits.incrementAndGet();
                String cookie = x.getRequestHeaders().getFirst("Cookie");
                boolean in = alive && cookie != null && cookie.contains("sid=good");
                byte[] out = (in ? "alice" : "please log in").getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
            service = HttpService.parse("http://127.0.0.1:" + port());
        }

        int port() { return server.getAddress().getPort(); }

        /** The session ends, and the checks asked from now on are counted afresh. */
        void expire() { hits.set(0); alive = false; }

        @Override public void close() { server.stop(0); }
    }

    /** Stands in for the engine: it takes every call and says it is done. */
    private static final class Engine implements AutoCloseable {
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String body = x.getRequestURI().getPath().contains("/replacer/view/rules") ? "{\"rules\":[]}" : "{\"Result\":\"OK\"}";
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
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
