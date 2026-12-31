package osertsuite.engagement;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Closing the Compare site maps window stops the comparison: no further
 * re-requests go out behind the user's back once the tool is closed.
 */
public final class CompareSiteMapsCloseTest {

    private static Object field(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("compare site maps close");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("closing the window stops the re-requests", () -> {
            HttpServer srv;
            AtomicInteger hits = new AtomicInteger();
            try {
                srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                srv.setExecutor(Executors.newCachedThreadPool());
                srv.createContext("/", ex -> {
                    hits.incrementAndGet();
                    try { Thread.sleep(250); } catch (InterruptedException ignored) { }
                    byte[] b = "x".getBytes(StandardCharsets.UTF_8);
                    try {
                        ex.sendResponseHeaders(200, b.length);
                        ex.getResponseBody().write(b);
                    } catch (Exception ignored) { }
                    ex.close();
                });
                srv.start();
            } catch (Exception e) { throw new RuntimeException(e); }
            try {
                HttpService svc = HttpService.of("127.0.0.1", srv.getAddress().getPort(), false);
                SuiteContext ctx = new SuiteContext();
                HttpMessage first = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"));
                for (int i = 0; i < 30; i++) {
                    HttpMessage req = new HttpMessage(Bytes.bytes(
                            "GET /u" + i + " HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: sid=1\r\n\r\n"));
                    LogEntry e = new LogEntry("proxy", svc, req);
                    e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 1\r\n\r\nx")));
                    ctx.store().add(e);
                }
                CompareSiteMapsWindow w = null;
                try {
                    w = new CompareSiteMapsWindow(ctx, svc, first);
                    CompareSiteMapsWindow window = w;
                    javax.swing.SwingUtilities.invokeAndWait(() -> {
                        window.setVisible(true);   // as the menu that opens it does
                        try {
                            Method start = CompareSiteMapsWindow.class.getDeclaredMethod("start");
                            start.setAccessible(true);
                            start.invoke(window);
                        } catch (Exception e) { throw new RuntimeException(e); }
                    });
                    long end = System.currentTimeMillis() + 5000;
                    while (hits.get() < 2 && System.currentTimeMillis() < end) Thread.sleep(25);
                    Expect.isTrue(hits.get() >= 2, "the comparison is under way, hits=" + hits.get());

                    CompareSiteMapsWindow closing = w;
                    javax.swing.SwingUtilities.invokeAndWait(closing::dispose);
                    Thread.sleep(200);   // let anything already sent land
                    int settled = hits.get();
                    Thread.sleep(1500);
                    Expect.equal(hits.get(), settled,
                            "no further requests after the window closed (was " + settled + ", now " + hits.get() + ")");

                    boolean[] running = new boolean[1];
                    javax.swing.SwingUtilities.invokeAndWait(() -> running[0] = (Boolean) field(window, "running"));
                    Expect.isFalse(running[0], "the window no longer reports itself running");
                } finally {
                    if (w != null) w.dispose();
                }
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { srv.stop(0); }
        });
    }
}
