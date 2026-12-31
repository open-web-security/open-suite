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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** New task auto-start: a scan made paused sends nothing until it is resumed, and one made running starts at once. */
public final class AutostartTest {

    public void run() {
        Harness.suite("new task auto-start");

        Harness.test("a scan is made paused when the setting says so, and running when it says so or says nothing", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                ScanTask asked = new ScanTask(ScanTask.Type.AUDIT, "default", "");
                ctx.addScan(asked);
                Expect.equal(asked.state(), ScanTask.State.RUNNING, "nothing said: it runs");
                ctx.settings().set("tasks.autostart", "pause");
                ScanTask paused = new ScanTask(ScanTask.Type.AUDIT, "paused", "");
                ctx.addScan(paused);
                Expect.equal(paused.state(), ScanTask.State.PAUSED, "paused");
                Expect.isTrue(String.join("\n", paused.logLines()).contains("Created paused, as set under Settings > Tasks"), "and says why");
                Expect.isTrue(ctx.tasks().contains(paused), "and is a task all the same");
                ctx.settings().set("tasks.autostart", "start");
                ScanTask started = new ScanTask(ScanTask.Type.AUDIT, "started", "");
                ctx.addScan(started);
                Expect.equal(started.state(), ScanTask.State.RUNNING, "start: it runs");
                ctx.settings().set("tasks.autostart", "garbage");
                ScanTask odd = new ScanTask(ScanTask.Type.AUDIT, "odd", "");
                ctx.addScan(odd);
                Expect.equal(odd.state(), ScanTask.State.RUNNING, "a value that is not one runs it too");
            } finally {
                ctx.settings().remove("tasks.autostart");   // the test settings are one store for the whole run: nothing is left for the next test
                ctx.scanChecks().close();
            }
        });

        Harness.test("a paused task waits to be resumed, and a task that is deleted while it waits is not to start", () -> {
            ScanTask running = new ScanTask(ScanTask.Type.AUDIT, "r", "");
            Expect.isTrue(running.awaitRunning(), "a running task goes at once");
            ScanTask paused = new ScanTask(ScanTask.Type.AUDIT, "p", "");
            paused.setState(ScanTask.State.PAUSED);
            AtomicBoolean answered = new AtomicBoolean(), result = new AtomicBoolean();
            Thread t = new Thread(() -> { result.set(paused.awaitRunning()); answered.set(true); }, "waits");
            t.setDaemon(true);
            t.start();
            pause(700);
            Expect.isFalse(answered.get(), "it waits while paused");
            paused.setState(ScanTask.State.RUNNING);
            waitFor(answered::get, "it goes once resumed");
            Expect.isTrue(result.get(), "to start");
            ScanTask deleted = new ScanTask(ScanTask.Type.AUDIT, "d", "");
            deleted.setState(ScanTask.State.PAUSED);
            AtomicBoolean answered2 = new AtomicBoolean(), result2 = new AtomicBoolean(true);
            Thread t2 = new Thread(() -> { result2.set(deleted.awaitRunning()); answered2.set(true); }, "waits-deleted");
            t2.setDaemon(true);
            t2.start();
            deleted.cancel();
            waitFor(answered2::get, "it stops waiting when deleted");
            Expect.isFalse(result2.get(), "and is not to start");
        });

        Harness.test("a crawl made paused sends nothing to the engine until it is resumed", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "");
                task.setState(ScanTask.State.PAUSED);
                SuiteContext ctx = new SuiteContext();
                Thread t = new Thread(() -> {
                    try { new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", false, ScanConfig.crawlDefault(), task); }
                    catch (Exception x) { /* looked at below */ }
                }, "paused-crawl");
                t.setDaemon(true);
                try {
                    t.start();
                    pause(1_200);
                    Expect.equal(e.requests.toString(), "[]", "nothing asked of the engine while paused");
                    task.setState(ScanTask.State.RUNNING);
                    waitFor(() -> e.requests.stream().anyMatch(r -> r.contains("/spider/action/scan")), "the crawl starts once resumed");
                } finally { task.cancel(); t.join(15_000); ctx.scanChecks().close(); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an audit made paused sends nothing to the engine until it is resumed, and ends when deleted while paused", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "audit", "");
                task.setState(ScanTask.State.PAUSED);
                SuiteContext ctx = new SuiteContext();
                HttpService svc = HttpService.parse("http://app.test:3000");
                HttpMessage req = new HttpMessage("GET /a HTTP/1.1\r\nHost: app.test:3000\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                Thread t = new Thread(() -> {
                    try { new ZapScanner(ctx, e.api()).auditRequests(List.of(new ZapScanner.Item(svc, req)), true, ScanConfig.crawlDefault(), task); }
                    catch (Exception x) { /* looked at below */ }
                }, "paused-audit");
                t.setDaemon(true);
                try {
                    t.start();
                    pause(1_200);
                    Expect.equal(e.requests.toString(), "[]", "nothing asked of the engine while paused");
                    task.cancel();
                    t.join(15_000);
                    Expect.isFalse(t.isAlive(), "the audit ends when it is deleted");
                    Expect.equal(e.requests.toString(), "[]", "having sent nothing");
                    Expect.equal(task.state(), ScanTask.State.FINISHED, "and is finished");
                } finally { ctx.scanChecks().close(); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });
    }

    private static void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static void waitFor(java.util.function.BooleanSupplier condition, String what) {
        long end = System.currentTimeMillis() + 30_000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) pause(20);
        Expect.isTrue(condition.getAsBoolean(), "timed out waiting: " + what);
    }

    /** Stands in for the engine: it answers everything, and notes what it was asked of the target. */
    private static final class Engine implements AutoCloseable {
        final List<String> requests = new CopyOnWriteArrayList<>();
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                requests.add(path);
                String body = path.contains("/context/action/newContext") ? "{\"contextId\":\"1\"}" : "{\"Result\":\"OK\",\"scan\":\"3\",\"status\":\"40\"}";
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
