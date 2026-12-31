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

/** A paused audit of chosen requests that is then deleted lets go of its hold on the site. */
public final class AuditHoldTest {

    public void run() {
        Harness.suite("audit hold");
        Harness.test("an audit deleted while paused releases its scan gate hold", () -> {
            HttpServer server;
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (Exception e) { throw new RuntimeException(e); }
            // Every call answers as a started scan would: the audit is number 7, half done.
            java.util.concurrent.atomic.AtomicInteger started = new java.util.concurrent.atomic.AtomicInteger();
            server.createContext("/", x -> {
                if (x.getRequestURI().getPath().contains("/ascan/action/scan")) started.incrementAndGet();
                byte[] out = "{\"Result\":\"OK\",\"scan\":\"7\",\"status\":\"50\"}".getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
            SuiteContext ctx = new SuiteContext();
            ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "audit", "");
            try {
                ZapApi api = new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "key");
                HttpService svc = HttpService.parse("http://app.test:3000");
                HttpMessage req = new HttpMessage("GET /a HTTP/1.1\r\nHost: app.test:3000\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                Thread t = new Thread(() -> {
                    try {
                        new ZapScanner(ctx, api).auditRequests(List.of(new ZapScanner.Item(svc, req)), true, ScanConfig.crawlDefault(), task);
                    } catch (Exception e) { /* the hold is what is looked at */ }
                }, "audit-under-test");
                t.setDaemon(true);
                t.start();
                // The audit is under way, and then paused: one made paused waits at the start instead, and holds nothing.
                long begun = System.currentTimeMillis() + 10_000;
                while (started.get() == 0 && System.currentTimeMillis() < begun) Thread.sleep(20);
                Expect.isTrue(started.get() > 0, "the audit started");
                task.setState(ScanTask.State.PAUSED);
                long end = System.currentTimeMillis() + 10_000;
                while (!ScanGate.holding(task.number) && System.currentTimeMillis() < end) Thread.sleep(20);
                Expect.isTrue(ScanGate.holding(task.number), "the pause holds the site");
                task.cancel();   // the task is deleted while paused
                t.join(10_000);
                Expect.isFalse(t.isAlive(), "the audit ends");
                Expect.isTrue(ScanGate.heldByOther(task.number + 1, List.of("http://app.test:3000")) == null,
                        "another scan of the same site is not left waiting on the deleted one");
                Expect.isFalse(ScanGate.holding(task.number), "the deleted audit holds nothing");
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            } finally {
                ScanGate.release(null, task.number);
                server.stop(0);
                ctx.scanChecks().close();
            }
        });
    }
}
