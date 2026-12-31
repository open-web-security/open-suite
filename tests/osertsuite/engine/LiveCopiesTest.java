package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Scope;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The live audit's copies: each exchange the proxy hands over reaches the engine whole and in order, out of scope or with the
 * audit off nothing does, an engine that cannot take copies is not sent them, and an engine that falls behind never holds the
 * user's traffic for longer than the wait allows.
 */
public final class LiveCopiesTest {

    /** One copy as the engine received it. */
    private record Got(String url, byte[] request, byte[] response, String sent, String took) {}

    /**
     * Stands in for the engine: says which add-on version it has and where copies go, and takes in each copy from its file
     * there as the add-on does, holding each while told to.
     */
    private static final class Engine implements AutoCloseable {
        final List<Got> got = new CopyOnWriteArrayList<>();
        volatile int gate = 7;
        volatile long limit = 16 * 1024 * 1024;
        volatile CountDownLatch hold = new CountDownLatch(0);
        final java.nio.file.Path folder = java.nio.file.Files.createTempDirectory("osertsuite-copies");
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String body = "{}";
                if (path.contains("/autoupdate/view/installedAddons")) {
                    body = "{\"installedAddons\":[{\"id\":\"osertsuitegate\",\"version\":\"" + gate + ".0.0\"}]}";
                } else if (path.contains("/osertsuitegate/view/copies")) {
                    body = "{\"dir\":\"" + folder.toString().replace("\\", "\\\\") + "\",\"requestBodySize\":\"" + limit + "\",\"responseBodySize\":\"" + limit + "\"}";
                } else if (path.contains("/osertsuitegate/action/recordFile")) {
                    String name = "";
                    for (String kv : x.getRequestURI().getRawQuery().split("&")) if (kv.startsWith("file=")) name = URLDecoder.decode(kv.substring(5), StandardCharsets.UTF_8);
                    try {
                        try { hold.await(30, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
                        try (java.io.DataInputStream in = new java.io.DataInputStream(java.nio.file.Files.newInputStream(folder.resolve(name)))) {
                            Expect.equal(in.readInt(), 0x4f534331, "the copy's file starts with its mark");
                            String url = new String(in.readNBytes(in.readInt()), StandardCharsets.UTF_8);
                            long sent = in.readLong(), took = in.readLong();
                            int rq = in.readInt(), rs = in.readInt();
                            got.add(new Got(url, in.readNBytes(rq), in.readNBytes(rs), String.valueOf(sent), String.valueOf(took)));
                        }
                        body = "{\"recorded\":\"true\"}";
                    } catch (Exception | AssertionError e) {
                        body = "{\"code\":\"internal_error\",\"message\":\"" + e.getClass().getSimpleName() + "\"}";
                    }
                }
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
        }

        ZapApi api() { return new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "key"); }

        /** The copies' files still in the folder. */
        long left() throws Exception { try (var s = java.nio.file.Files.list(folder)) { return s.count(); } }

        @Override public void close() throws Exception {
            server.stop(0);
            try (var s = java.nio.file.Files.list(folder)) { for (java.nio.file.Path p : s.toList()) java.nio.file.Files.deleteIfExists(p); }
            java.nio.file.Files.deleteIfExists(folder);
        }
    }

    private static HttpMessage msg(String text) { return new HttpMessage(Bytes.bytes(text)); }

    private static boolean await(java.util.function.BooleanSupplier condition, long millis) {
        long end = System.nanoTime() + millis * 1_000_000;
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return true;
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return condition.getAsBoolean();
    }

    /** A live audit with the stand-in engine, switched on; its poller kept quiet, as the alerts are not what is tested here. */
    private static LivePassiveScanner live(SuiteContext ctx, Engine e) {
        LivePassiveScanner live = new LivePassiveScanner(ctx);
        live.everyMs = 600_000;
        ZapApi api = e.api();
        live.attach(() -> api);
        live.setEnabled(true);
        return live;
    }

    public void run() {
        Harness.suite("live audit copies");

        Harness.test("each copy reaches the engine whole and in order: the address, the request as sent, the response as it came", () -> {
            SuiteContext ctx = new SuiteContext();
            try (Engine e = new Engine()) {
                LivePassiveScanner live = live(ctx, e);
                HttpService app = new HttpService("app.test", 443, true);
                byte[] every = new byte[256];
                for (int i = 0; i < 256; i++) every[i] = (byte) i;
                byte[] big = new byte[3 * 1024 * 1024];
                Arrays.fill(big, (byte) 'x');
                HttpMessage first = msg("GET /a?q=1 HTTP/1.1\r\nHost: app.test\r\nCookie: s=1\r\n\r\n");
                HttpMessage binary = new HttpMessage(Bytes.concat(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 256\r\n\r\n"), every));
                HttpMessage large = new HttpMessage(Bytes.concat(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + big.length + "\r\n\r\n"), big));
                live.offer(app, first, msg("HTTP/1.1 200 OK\r\nSet-Cookie: s=2\r\nContent-Length: 2\r\n\r\nhi"), 1_700_000_000_000L, 42);
                live.offer(app, msg("GET /b HTTP/1.1\r\nHost: app.test\r\n\r\n"), binary, 1_700_000_000_001L, 7);
                live.offer(app, msg("POST /c HTTP/1.1\r\nHost: app.test\r\nContent-Length: 3\r\n\r\nx=1"), large, 1_700_000_000_002L, 9);
                Expect.isTrue(await(() -> e.got.size() == 3, 10_000), "all three reached the engine: " + e.got.size());
                Expect.equal(e.got.get(0).url(), "https://app.test/a?q=1", "the address, from the service and the request");
                Expect.isTrue(Arrays.equals(e.got.get(0).request(), first.raw()), "the request byte for byte");
                Expect.equal(new String(e.got.get(0).response(), StandardCharsets.ISO_8859_1), "HTTP/1.1 200 OK\r\nSet-Cookie: s=2\r\nContent-Length: 2\r\n\r\nhi", "the response byte for byte");
                Expect.equal(e.got.get(0).sent() + "/" + e.got.get(0).took(), "1700000000000/42", "when it was sent and how long it took");
                Expect.equal(e.got.get(1).url(), "https://app.test/b", "the second, in order");
                Expect.isTrue(Arrays.equals(e.got.get(1).response(), binary.raw()), "a body of every byte value arrives unchanged");
                Expect.equal(e.got.get(2).url(), "https://app.test/c", "the third, in order");
                Expect.isTrue(Arrays.equals(e.got.get(2).response(), large.raw()), "a body of three megabytes arrives whole");
                Expect.equal(new String(e.got.get(2).request(), StandardCharsets.ISO_8859_1), "POST /c HTTP/1.1\r\nHost: app.test\r\nContent-Length: 3\r\n\r\nx=1", "with the request's own body");
                Expect.isTrue(await(() -> { try { return e.left() == 0; } catch (Exception x) { return false; } }, 5000), "and no copy's file is left behind");
                live.setEnabled(false);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                ctx.scanChecks().close();
            }
        });

        Harness.test("traffic that comes while the engine is still starting is kept, and handed over in order once it is up", () -> {
            SuiteContext ctx = new SuiteContext();
            try (Engine e = new Engine()) {
                LivePassiveScanner live = new LivePassiveScanner(ctx);
                live.everyMs = 600_000;
                live.engineStarter = () -> { };   // the engine is not up yet
                live.setEnabled(true);
                HttpService app = new HttpService("app.test", 80, false);
                Expect.isTrue(live.wants(app), "copied before the engine is up");
                live.offer(app, msg("GET /early1 HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), 0, 0);
                live.offer(app, msg("GET /early2 HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), 0, 0);
                Thread.sleep(300);
                Expect.equal(e.got.size(), 0, "nothing can be handed over yet");
                ZapApi api = e.api();
                live.attach(() -> api);
                Expect.isTrue(await(() -> e.got.size() == 2, 10_000), "both reached the engine once it was up: " + e.got.size());
                Expect.equal(e.got.get(0).url() + " " + e.got.get(1).url(), "http://app.test/early1 http://app.test/early2", "in order");
                live.setEnabled(false);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                ctx.scanChecks().close();
            }
        });

        Harness.test("while the engine is starting, the proxy is never held: past the limit a copy is let go at once", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                LivePassiveScanner live = new LivePassiveScanner(ctx);
                live.everyMs = 600_000;
                live.engineStarter = () -> { };
                live.waitingLimit = 64;
                live.roomMs = 20_000;
                live.setEnabled(true);
                HttpService app = new HttpService("app.test", 80, false);
                HttpMessage ok = msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
                live.offer(app, msg("GET /first-of-many-bytes-so-it-fills-the-limit HTTP/1.1\r\nHost: app.test\r\n\r\n"), ok, 0, 0);
                long t0 = System.nanoTime();
                live.offer(app, msg("GET /second HTTP/1.1\r\nHost: app.test\r\n\r\n"), ok, 0, 0);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                Expect.isTrue(ms < 2_000, "returned at once, not after the wait: " + ms + " ms");
                live.setEnabled(false);
            } finally {
                ctx.scanChecks().close();
            }
        });

        Harness.test("out of scope, or with the audit off, nothing is handed over", () -> {
            SuiteContext ctx = new SuiteContext();
            try (Engine e = new Engine()) {
                ctx.scope().include().add(Scope.Rule.prefix("http://app.test/", false));
                LivePassiveScanner live = live(ctx, e);
                HttpService in = new HttpService("app.test", 80, false), out = new HttpService("other.test", 80, false);
                Expect.isTrue(live.wants(in), "a host in scope is copied");
                Expect.isFalse(live.wants(out), "one out of scope is not");
                live.offer(out, msg("GET / HTTP/1.1\r\nHost: other.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), 0, 0);
                live.offer(in, msg("GET /in HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), 0, 0);
                Expect.isTrue(await(() -> e.got.size() == 1, 10_000), "one copy reached the engine");
                Expect.equal(e.got.get(0).url(), "http://app.test/in", "the one in scope");
                live.setEnabled(false);
                live.offer(in, msg("GET /off HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), 0, 0);
                Thread.sleep(300);
                Expect.equal(e.got.size(), 1, "with the audit off, nothing more");
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                ctx.scanChecks().close();
            }
        });

        Harness.test("a body larger than the engine keeps is not handed over, as the engine would not have recorded it", () -> {
            SuiteContext ctx = new SuiteContext();
            try (Engine e = new Engine()) {
                e.limit = 100;
                LivePassiveScanner live = live(ctx, e);
                HttpService app = new HttpService("app.test", 80, false);
                live.offer(app, msg("GET /big HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\nContent-Length: 101\r\n\r\n" + "x".repeat(101)), 0, 0);
                live.offer(app, msg("POST /big-up HTTP/1.1\r\nHost: app.test\r\nContent-Length: 101\r\n\r\n" + "x".repeat(101)), msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), 0, 0);
                live.offer(app, msg("GET /fits HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n" + "x".repeat(100)), 0, 0);
                Expect.isTrue(await(() -> e.got.size() == 1, 10_000), "one copy reached the engine: " + e.got.size());
                Thread.sleep(300);
                Expect.equal(e.got.stream().map(Got::url).toList(), List.of("http://app.test/fits"), "the one whose bodies fit");
                Expect.equal(e.left(), 0L, "and nothing was left in the folder");
                live.setEnabled(false);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                ctx.scanChecks().close();
            }
        });

        Harness.test("an engine whose add-on cannot take copies is not sent them, and the user is told", () -> {
            SuiteContext ctx = new SuiteContext();
            try (Engine e = new Engine()) {
                e.gate = 6;
                LivePassiveScanner live = live(ctx, e);
                HttpService app = new HttpService("app.test", 80, false);
                live.offer(app, msg("GET / HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), 0, 0);
                Expect.isTrue(await(() -> ctx.alerts().stream().anyMatch(a -> a.message.contains("add-on version 7")), 10_000), "told why");
                Expect.equal(e.got.size(), 0, "and nothing was sent");
                live.setEnabled(false);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                ctx.scanChecks().close();
            }
        });

        Harness.test("an engine that falls behind holds the traffic only as long as the wait allows, then a copy is let go", () -> {
            SuiteContext ctx = new SuiteContext();
            try (Engine e = new Engine()) {
                e.hold = new CountDownLatch(1);
                LivePassiveScanner live = live(ctx, e);
                live.waitingLimit = 1000;
                live.roomMs = 300;
                HttpService app = new HttpService("app.test", 80, false);
                String pad = "x".repeat(400);
                live.offer(app, msg("GET /1 HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\n\r\n" + pad), 0, 0);
                Thread.sleep(200);   // the engine has the first and is holding it
                long t0 = System.nanoTime();
                live.offer(app, msg("GET /2 HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\n\r\n" + pad), 0, 0);
                live.offer(app, msg("GET /3 HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\n\r\n" + pad), 0, 0);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                Expect.isTrue(ms >= 250 && ms < 5000, "the third waited for room, and no longer than the wait: " + ms + " ms");
                e.hold.countDown();
                Expect.isTrue(await(() -> e.got.size() == 2, 10_000), "the engine took the first two: " + e.got.size());
                Thread.sleep(300);
                Expect.equal(e.got.stream().map(Got::url).toList(), List.of("http://app.test/1", "http://app.test/2"), "and the third was let go");
                live.offer(app, msg("GET /4 HTTP/1.1\r\nHost: app.test\r\n\r\n"), msg("HTTP/1.1 200 OK\r\n\r\n" + pad), 0, 0);
                Expect.isTrue(await(() -> e.got.size() == 3, 10_000), "once it caught up, copies go through again");
                live.setEnabled(false);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                ctx.scanChecks().close();
            }
        });

        Harness.test("an error in the poller does not end it: it looks again, and the user is told once", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                LivePassiveScanner live = new LivePassiveScanner(ctx);
                live.everyMs = 20;
                java.util.concurrent.atomic.AtomicInteger looks = new java.util.concurrent.atomic.AtomicInteger();
                live.attach(() -> {
                    int n = looks.incrementAndGet();
                    if (n <= 2) throw new OutOfMemoryError("test: no room");
                    return null;
                });
                live.setEnabled(true);
                Expect.isTrue(await(() -> looks.get() >= 6, 5000), "the poller went on looking after two errors: " + looks.get());
                long told = ctx.alerts().stream().filter(a -> a.message.contains("ran out of memory")).mapToLong(a -> a.repeats).sum();
                Expect.equal(told, 1L, "the user was told once, however many times it happened");
                live.setEnabled(false);
            } finally {
                ctx.scanChecks().close();
            }
        });
    }
}
