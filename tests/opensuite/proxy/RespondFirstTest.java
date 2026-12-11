package opensuite.proxy;

import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The browser is handed its answer before the exchange is recorded and the listeners told, so a slow listener cannot slow a page. */
public final class RespondFirstTest {

    public void run() {
        Harness.suite("proxy responds first");

        Harness.test("the browser has its answer while a listener is still busy, and the exchange is recorded after", () -> {
            try { exchange(true); } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("with the speed-up switched off the answer waits for the listener", () -> {
            try { exchange(false); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void exchange(boolean respondFirst) throws Exception {
        String property = "opensuite.proxy.respondFirst";
        String before = System.getProperty(property);
        System.setProperty(property, String.valueOf(respondFirst));
        Path caDir = Files.createTempDirectory("opensuite-respond-first-ca");
        caDir.toFile().deleteOnExit();
        caDir.resolve("ca.p12").toFile().deleteOnExit();
        try (ServerSocket origin = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket c = origin.accept()) {
                    InputStream in = c.getInputStream();
                    int state = 0, b;
                    while (state < 4 && (b = in.read()) >= 0) state = (b == '\r' && (state == 0 || state == 2)) ? state + 1 : (b == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
                    OutputStream out = c.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nhi".getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                } catch (Exception ignored) { }
            });
            t.setDaemon(true);
            t.start();
            int port;
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
            SuiteContext ctx = new SuiteContext();
            CountDownLatch release = new CountDownLatch(1), listening = new CountDownLatch(1);
            ctx.addSiteMapListener(new SuiteContext.SiteMapListener() {
                @Override public void siteMapChanged(LogEntry e) {
                    listening.countDown();
                    try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException x) { Thread.currentThread().interrupt(); }
                }
            });
            ProxyServer server = new ProxyServer(ctx, caDir);
            server.listeners().get(0).port = port;
            server.startAll();
            try (Socket c = new Socket()) {
                c.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
                c.setSoTimeout(1500);
                int op = origin.getLocalPort();
                c.getOutputStream().write(("GET http://127.0.0.1:" + op + "/ HTTP/1.1\r\nHost: 127.0.0.1:" + op + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                c.getOutputStream().flush();
                InputStream in = c.getInputStream();
                byte[] got = new byte[256];
                int n = -1;
                boolean answered;
                try { n = in.read(got); answered = n > 0; } catch (java.net.SocketTimeoutException e) { answered = false; }
                if (respondFirst) {
                    Expect.isTrue(answered && new String(got, 0, n, StandardCharsets.ISO_8859_1).contains("hi"), "the answer came while the listener was blocked");
                    Expect.isTrue(listening.await(5, TimeUnit.SECONDS), "the listener was told after the answer");
                } else {
                    Expect.isFalse(answered, "without the speed-up the answer waits for the listener");
                }
                release.countDown();
                if (!respondFirst) {
                    c.setSoTimeout(5000);
                    Expect.isTrue(in.read(got) > 0, "and comes once the listener is done");
                }
                long end = System.currentTimeMillis() + 5000;
                while (ctx.store().size() == 0 && System.currentTimeMillis() < end) Thread.sleep(20);
                Expect.equal(ctx.store().size(), 1, "the exchange is recorded either way");
            } finally {
                release.countDown();
                server.stopAll();
                if (before == null) System.clearProperty(property); else System.setProperty(property, before);
            }
        }
    }
}
