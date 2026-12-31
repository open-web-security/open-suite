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
 * An audit whose scan the engine no longer knows (the engine was restarted, or
 * the scan was removed) must end: the engine answers the status of an unknown
 * scan with an error object, never with 100.
 */
public final class AuditLostScanTest {

    public void run() {
        Harness.suite("audit of a scan the engine has lost");

        Harness.test("auditRequests ends when the engine says the scan does not exist", () -> {
            AtomicInteger statusCalls = new AtomicInteger();
            HttpServer server;
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (java.io.IOException e) { throw new AssertionError(e); }
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                int code = 200;
                String body;
                if (path.contains("/ascan/action/scan/")) {
                    body = "{\"scan\":\"7\"}";
                } else if (path.contains("/ascan/view/status/")) {
                    statusCalls.incrementAndGet();
                    code = 400;   // what the engine answers for a scan id it does not hold
                    body = "{\"code\":\"does_not_exist\",\"message\":\"Does Not Exist\",\"detail\":\"scanId\"}";
                } else {
                    body = "{\"Result\":\"OK\"}";
                }
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                x.getResponseHeaders().set("Content-Type", "application/json");
                x.sendResponseHeaders(code, b.length);
                x.getResponseBody().write(b);
                x.close();
            });
            server.start();
            try {
                ZapApi api = new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "");
                SuiteContext ctx = new SuiteContext();
                ZapScanner scanner = new ZapScanner(ctx, api);
                ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "t", "");
                HttpService svc = new HttpService("example.test", 80, false);
                HttpMessage req = new HttpMessage(Bytes.bytes("GET /a HTTP/1.1\r\nHost: example.test\r\n\r\n"));
                Thread t = new Thread(() -> {
                    try {
                        scanner.auditRequests(List.of(new ZapScanner.Item(svc, req)), true, ScanConfig.crawlDefault(), task);
                    } catch (Exception ignore) { /* an error ends the audit too */ }
                }, "audit-under-test");
                t.setDaemon(true);
                t.start();
                try { t.join(15_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                boolean stuck = t.isAlive();
                if (stuck) task.cancel();
                Expect.isTrue(!stuck, "the audit is still polling after 15s (" + statusCalls.get()
                        + " status calls answered does_not_exist)");
            } finally {
                server.stop(0);
            }
        });
    }
}
