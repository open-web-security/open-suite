package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.ScanTask;
import osertsuite.core.Scope;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Scans running at once on one engine read its request history once between
 * them, and each gets every record that is its own, whichever scan read it.
 */
public final class SharedHistoryTest {

    static final int RECORDS = 2000;

    /** A stand-in engine whose history alternates between two sites, or holds one site only. */
    private static HttpServer engine(AtomicInteger reads, boolean oneSite) throws java.io.IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            String path = x.getRequestURI().getPath();
            String query = String.valueOf(x.getRequestURI().getQuery());
            StringBuilder b = new StringBuilder();
            if (path.contains("/autoupdate/view/installedAddons/")) {
                b.append("{\"installedAddons\":[{\"id\":\"osertsuitegate\",\"version\":\"16\"}]}");
            } else if (path.contains("/osertsuitegate/view/messages/")) {
                reads.incrementAndGet();
                int after = 0, count = 500;
                for (String kv : query.split("&")) {
                    if (kv.startsWith("after=")) after = Integer.parseInt(kv.substring(6));
                    if (kv.startsWith("count=")) count = Integer.parseInt(kv.substring(6));
                }
                int to = Math.min(RECORDS, after + count);
                b.append("{\"messages\":[");
                for (int i = after + 1; i <= to; i++) {
                    int port = oneSite || i % 2 == 0 ? 9101 : 9102;
                    b.append("{\"type\":\"2\",\"requestHeader\":\"GET http://127.0.0.1:").append(port).append("/p").append(i)
                     .append(" HTTP/1.1\\r\\nHost: 127.0.0.1:").append(port).append("\\r\\n\\r\\n\",\"requestBody\":\"\",")
                     .append("\"responseHeader\":\"HTTP/1.1 200 OK\\r\\nContent-Length: 0\\r\\n\\r\\n\",\"responseBody\":\"\"},");
                }
                b.append("{\"next\":\"").append(to).append("\",\"skipped\":\"0\",\"more\":\"").append(to < RECORDS ? "1" : "0").append("\"}]}");
            } else {
                b.append("{\"Result\":\"OK\"}");
            }
            byte[] o = b.toString().getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "application/json");
            x.sendResponseHeaders(200, o.length);
            x.getResponseBody().write(o);
            x.close();
        });
        server.start();
        return server;
    }

    private static Scope site(int port) {
        Scope s = new Scope();
        s.includeSite(HttpService.parse("http://127.0.0.1:" + port));
        return s;
    }

    private static Method drain() throws NoSuchMethodException {
        Method m = ZapScanner.class.getDeclaredMethod("drain", String.class, boolean.class, ScanTask.class, long.class);
        m.setAccessible(true);
        return m;
    }

    public void run() {
        Harness.suite("scans sharing the engine's history");

        Harness.test("two scans of two sites each get all their own requests, whichever reads them", () -> {
            AtomicInteger reads = new AtomicInteger();
            HttpServer server = null;
            try {
                server = engine(reads, false);
                ZapApi api = new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "");
                SuiteContext ctx = new SuiteContext();
                EngineHistory history = new EngineHistory();
                ZapScanner one = new ZapScanner(ctx, api, history), two = new ZapScanner(ctx, api, history);
                one.setScanScope(site(9101));
                two.setScanScope(site(9102));
                ScanTask t1 = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "one", ""), t2 = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "two", "");
                one.reading("crawl", t1);
                two.reading("crawl", t2);
                drain().invoke(one, "crawl", true, t1, 0L);   // the first scan reads everything
                drain().invoke(two, "crawl", true, t2, 0L);   // the second finds nothing left to read
                int a = 0, b = 0;
                for (LogEntry e : ctx.store().all()) { if (e.service().port() == 9101) a++; else b++; }
                Expect.equal(a, RECORDS / 2, "the first site's requests in the history");
                Expect.equal(b, RECORDS / 2, "the second site's requests in the history, though the first scan read them");
                Expect.equal(t1.requests(), RECORDS / 2, "the first scan's count");
                Expect.equal(t2.requests(), RECORDS / 2, "the second scan's count");
                Expect.isTrue(reads.get() <= RECORDS / 500 + 1, "each batch read once: " + reads.get() + " reads");
            } catch (Exception e) {
                throw new AssertionError(e);
            } finally {
                if (server != null) server.stop(0);
            }
        });

        Harness.test("two scans of the same site keep each request once and both count it", () -> {
            AtomicInteger reads = new AtomicInteger();
            HttpServer server = null;
            try {
                server = engine(reads, true);
                ZapApi api = new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "");
                SuiteContext ctx = new SuiteContext();
                EngineHistory history = new EngineHistory();
                ZapScanner one = new ZapScanner(ctx, api, history), two = new ZapScanner(ctx, api, history);
                one.setScanScope(site(9101));
                two.setScanScope(site(9101));
                ScanTask t1 = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "one", ""), t2 = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "two", "");
                one.reading("crawl", t1);
                two.reading("crawl", t2);
                drain().invoke(two, "crawl", true, t2, 0L);
                Expect.equal(ctx.store().all().size(), RECORDS, "each request once in the history");
                Expect.equal(t1.requests(), RECORDS, "counted for the first scan");
                Expect.equal(t2.requests(), RECORDS, "counted for the second scan");
            } catch (Exception e) {
                throw new AssertionError(e);
            } finally {
                if (server != null) server.stop(0);
            }
        });

        Harness.test("a polling pass leaves the reading to a scan already reading", () -> {
            AtomicInteger reads = new AtomicInteger();
            HttpServer server = null;
            try {
                server = engine(reads, false);
                ZapApi api = new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "");
                EngineHistory history = new EngineHistory();
                ZapScanner one = new ZapScanner(new SuiteContext(), api, history);
                one.setScanScope(site(9101));
                ScanTask t1 = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "one", "");
                Thread holder = new Thread(history.reading::lock);
                holder.start();
                holder.join();
                long at = System.nanoTime();
                drain().invoke(one, "crawl", true, t1, 2000L);
                long took = (System.nanoTime() - at) / 1_000_000;
                Expect.isTrue(took < 1000, "the pass went back to its own checks at once: " + took + " ms");
                Expect.equal(reads.get(), 0, "and read nothing itself");
            } catch (Exception e) {
                throw new AssertionError(e);
            } finally {
                if (server != null) server.stop(0);
            }
        });
    }
}
