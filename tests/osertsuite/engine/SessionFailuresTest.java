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

/**
 * How many session checks in a row must find the application logged out before the scan acts on it: a guard watching a
 * stand-in application whose session ends, against a stand-in engine that takes whatever it is asked.
 */
public final class SessionFailuresTest {

    public void run() {
        Harness.suite("Authentication failures in a row");

        Harness.test("the scan acts on the logged-out answer it was set to, and not before", () -> {
            for (int limit : new int[]{1, 2, 3}) {
                try (App app = new App(); Engine engine = new Engine()) {
                    ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "");
                    SuiteContext ctx = new SuiteContext();
                    ScanAuth auth = new ScanAuth();
                    auth.mode = ScanAuth.Mode.BROWSER;
                    auth.follow = false;
                    auth.headers.add(new ScanAuth.Header(app.service.url(), "Cookie", "sid=good"));
                    ScanAuth.Check check = new ScanAuth.Check(app.service, new HttpMessage(Bytes.bytes(
                            "GET /me HTTP/1.1\r\nHost: 127.0.0.1:" + app.port() + "\r\n\r\n")));
                    check.text = "alice";
                    auth.checks.add(check);
                    SessionGuard guard = new SessionGuard(ctx, engine.api(), auth, List.of(new ZapScanner.Seed(app.service, app.service.url() + "/")), task, limit);
                    try {
                        guard.begin();
                        Expect.isTrue(guard.checks().size() == 1, "the check is in use");
                        app.expire();   // the session ends: the answers are counted from here
                        waitFor(() -> "Waiting for login".equals(task.note()), "the scan pauses for a login");
                        Expect.equal(app.hits.get(), limit, "asked " + limit + " times before it acted");
                        Expect.equal(task.state(), ScanTask.State.PAUSED, "paused");
                    } finally {
                        guard.end();
                        task.cancel();
                        ctx.scanChecks().close();
                    }
                } catch (Exception x) { throw new RuntimeException(x); }
            }
        });

        Harness.test("a number outside one to the most is brought into it", () -> {
            Expect.equal(guardWith(0).failuresInARow(), 1, "none is one");
            Expect.equal(guardWith(500).failuresInARow(), ScanConfig.Options.MOST_AUTH_FAILURES, "too many is the most");
            Expect.equal(guardWith(4).failuresInARow(), 4, "one in range is kept");
            Expect.equal(new SessionGuard(new SuiteContext(), null, new ScanAuth(), List.of(), new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "")).failuresInARow(),
                    ScanConfig.Options.DEFAULT_AUTH_FAILURES, "a guard made without a number acts on the second, as before");
        });
    }

    private static SessionGuard guardWith(int n) {
        return new SessionGuard(new SuiteContext(), null, new ScanAuth(), List.of(), new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", ""), n);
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

        /** The session ends, and the checks asked from now on are counted afresh. */
        void expire() { hits.set(0); alive = false; }

        int port() { return server.getAddress().getPort(); }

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
