package osertsuite.proxy;

import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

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

        orderTests();
    }

    public void orderTests() {
        Harness.test("the history already holds an exchange when the browser has its answer, and lists them in the order the answers came, with a slow listener", () -> {
            osertsuite.core.HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); osertsuite.testkit.FakeOrigin o = new osertsuite.testkit.FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                rig.ctx.addSiteMapListener(new SuiteContext.SiteMapListener() {
                    @Override public void siteMapChanged(LogEntry e) { try { Thread.sleep(40); } catch (InterruptedException x) { Thread.currentThread().interrupt(); } }
                });
                for (int i = 0; i < 25; i++) {
                    Expect.isTrue(b.send("GET", o.port(), "/echo/" + i, "").body().contains("/echo/" + i), "answered " + i);
                    Expect.equal(rig.ctx.store().size(), i + 1, "recorded by the time the browser had answer " + i);
                }
                for (int i = 0; i < 25; i++) Expect.equal(rig.ctx.store().get(i).request().path(), "/echo/" + i, "in order at " + i);
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the exchange is in the history while its answer is still being written to the browser, and the listeners are told after", () -> {
            osertsuite.core.HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); osertsuite.testkit.FakeOrigin o = new osertsuite.testkit.FakeOrigin()) {
                java.util.concurrent.atomic.AtomicInteger told = new java.util.concurrent.atomic.AtomicInteger();
                rig.ctx.addSiteMapListener(e -> told.incrementAndGet());
                // A browser that does not read: its receive buffer is small, so a 24 MB answer cannot be written all at once.
                try (java.net.Socket s = new java.net.Socket()) {
                    s.setReceiveBufferSize(4096);
                    s.connect(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), rig.port), 5000);
                    s.getOutputStream().write(("GET http://127.0.0.1:" + o.port() + "/bytes/25165824 HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n\r\n").getBytes());
                    s.getOutputStream().flush();
                    long end = System.currentTimeMillis() + 10_000;
                    while (rig.ctx.store().size() == 0 && System.currentTimeMillis() < end) Thread.sleep(10);
                    Thread.sleep(300);   // the write is stuck by now: nothing reads
                    Expect.equal(rig.ctx.store().size(), 1, "recorded while the answer is still being written");
                    Expect.equal(told.get(), 0, "and the listeners are not told until it is written");
                    byte[] sink = new byte[1 << 16];
                    long total = 0, head = -1;
                    s.setSoTimeout(15_000);
                    while (head < 0 || total < head + 25165824) {
                        int n = s.getInputStream().read(sink);
                        if (n < 0) break;
                        if (head < 0) {   // the first read carries the whole head
                            String first = new String(sink, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1);
                            head = first.indexOf("\r\n\r\n") + 4;
                        }
                        total += n;
                    }
                    Expect.equal(total - head, 25165824L, "the whole answer arrives");
                    long wait = System.currentTimeMillis() + 5000;
                    while (told.get() == 0 && System.currentTimeMillis() < wait) Thread.sleep(10);
                    Expect.equal(told.get(), 1, "the listeners are told once it is written");
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a request made on another connection the moment an answer arrives is listed after it, however slow the listeners are", () -> {
            osertsuite.core.HttpClient.closeIdle();
            try (ProxyRig rig = new ProxyRig(); osertsuite.testkit.FakeOrigin o = new osertsuite.testkit.FakeOrigin(); ProxyRig.Browser a = rig.browser(); ProxyRig.Browser c = rig.browser()) {
                rig.ctx.addSiteMapListener(new SuiteContext.SiteMapListener() {
                    @Override public void siteMapChanged(LogEntry e) { try { Thread.sleep(300); } catch (InterruptedException x) { Thread.currentThread().interrupt(); } }
                });
                for (int i = 0; i < 6; i++) {
                    a.send("GET", o.port(), "/echo/first" + i, "");
                    c.send("GET", o.port(), "/echo/second" + i, "");
                }
                Expect.isTrue(rig.awaitLogged(12), "all recorded");
                for (int i = 0; i < 6; i++) {
                    Expect.equal(rig.ctx.store().get(2 * i).request().path(), "/echo/first" + i, "first before second, pair " + i);
                    Expect.equal(rig.ctx.store().get(2 * i + 1).request().path(), "/echo/second" + i, "second after first, pair " + i);
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void exchange(boolean respondFirst) throws Exception {
        String property = "osertsuite.proxy.respondFirst";
        String before = System.getProperty(property);
        System.setProperty(property, String.valueOf(respondFirst));
        Path caDir = Files.createTempDirectory("osertsuite-respond-first-ca");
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
