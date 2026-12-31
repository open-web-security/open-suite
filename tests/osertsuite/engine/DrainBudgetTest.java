package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * While several scans run, the engine can record requests faster than one
 * scan takes them in. A loop that polls a scan's status, pause and findings
 * must still get back to them: one pass takes in what it can in its time and
 * leaves the rest for the next.
 */
public final class DrainBudgetTest {

    public void run() {
        Harness.suite("taking in the engine's history while scans run");

        Harness.test("a polling pass gives up on an endless backlog after its time", () -> {
            AtomicInteger calls = new AtomicInteger();
            HttpServer server;
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (java.io.IOException e) { throw new AssertionError(e); }
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String query = String.valueOf(x.getRequestURI().getQuery());
                String body;
                if (path.contains("/autoupdate/view/installedAddons/")) {
                    body = "{\"installedAddons\":[{\"id\":\"osertsuitegate\",\"version\":\"16\"}]}";
                } else if (path.contains("/osertsuitegate/view/messages/")) {
                    calls.incrementAndGet();
                    int after = 0;
                    for (String kv : query.split("&")) if (kv.startsWith("after=")) after = Integer.parseInt(kv.substring(6));
                    try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    // Always more: an engine recording faster than it is read.
                    body = "{\"messages\":[{\"next\":\"" + (after + 500) + "\",\"skipped\":\"0\",\"more\":\"1\"}]}";
                } else {
                    body = "{\"Result\":\"OK\"}";
                }
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                x.getResponseHeaders().set("Content-Type", "application/json");
                x.sendResponseHeaders(200, b.length);
                x.getResponseBody().write(b);
                x.close();
            });
            server.start();
            try {
                ZapApi api = new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "");
                ZapScanner scanner = new ZapScanner(new SuiteContext(), api);
                ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "t", "");
                Method drain = ZapScanner.class.getDeclaredMethod("drain", String.class, boolean.class, ScanTask.class, long.class);
                drain.setAccessible(true);
                long[] took = {-1};
                Thread t = new Thread(() -> {
                    long at = System.nanoTime();
                    try { drain.invoke(scanner, "audit", false, task, 1000L); } catch (Exception e) { throw new RuntimeException(e); }
                    took[0] = (System.nanoTime() - at) / 1_000_000;
                }, "drain-under-test");
                t.setDaemon(true);
                t.start();
                try { t.join(15_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                boolean stuck = t.isAlive();
                Expect.isTrue(!stuck, "the pass was still taking in after 15 s (" + calls.get() + " batches)");
                Expect.isTrue(took[0] >= 900 && took[0] < 8000, "the pass took about its time: " + took[0] + " ms");
                Expect.isTrue(calls.get() >= 2, "it read more than one batch: " + calls.get());
                int seen = calls.get();
                try { drain.invoke(scanner, "audit", false, task, 300L); } catch (Exception e) { throw new AssertionError(e); }
                Expect.isTrue(calls.get() > seen, "the next pass carries on from where the last stopped");
            } catch (NoSuchMethodException e) {
                throw new AssertionError("no polling pass with a time limit", e);
            } finally {
                server.stop(0);
            }
        });
    }
}
