package opensuite.proxy;

import opensuite.core.HttpClient;
import opensuite.core.LogEntry;
import opensuite.testkit.Expect;
import opensuite.testkit.FakeOrigin;
import opensuite.testkit.Harness;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A large or open-ended answer goes to the browser as it is read, byte for byte as the server framed it, while the exchange is
 * recorded in full; and an answer something needs whole is still read whole. The origin holds the second half of a body behind a
 * gate, so "the browser has the first half while the origin is still waiting" is a fact the test can state, not a timing.
 */
public final class ProxyStreamingTest {

    private static final String THRESHOLD = "opensuite.proxy.streamThreshold", SWITCH = "opensuite.proxy.streaming";
    private static final int N = 40_000;

    /** A browser connection read by hand, so a test sees exactly what arrives and when. */
    private static final class Raw implements AutoCloseable {
        final Socket s = new Socket();
        final InputStream in;

        Raw(int proxyPort) throws Exception {
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), proxyPort), 5000);
            s.setSoTimeout(4000);
            in = s.getInputStream();
        }

        void get(int originPort, String path) throws Exception {
            s.getOutputStream().write(("GET http://127.0.0.1:" + originPort + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + originPort + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
        }

        String head() throws Exception {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                sb.append((char) c);
                if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) break;
            }
            return sb.toString();
        }

        byte[] exactly(int n) throws Exception {
            byte[] b = in.readNBytes(n);
            if (b.length < n) throw new java.io.EOFException("only " + b.length + " of " + n);
            return b;
        }

        String line() throws Exception {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0 && c != '\n') if (c != '\r') sb.append((char) c);
            return sb.toString();
        }

        @Override public void close() throws Exception { s.close(); }
    }

    private static byte[] part(int from, int to) { return Arrays.copyOfRange(FakeOrigin.pattern(to), from, to); }

    /** Run {@code body} with the streaming threshold low enough for the test's bodies, and put the properties back. */
    private static void with(String threshold, String streaming, Body body) {
        String t = System.getProperty(THRESHOLD), sw = System.getProperty(SWITCH);
        System.setProperty(THRESHOLD, threshold);
        if (streaming == null) System.clearProperty(SWITCH); else System.setProperty(SWITCH, streaming);
        HttpClient.closeIdle();
        try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin()) { body.run(rig, o); }
        catch (Exception e) { throw new RuntimeException(e); }
        finally {
            if (t == null) System.clearProperty(THRESHOLD); else System.setProperty(THRESHOLD, t);
            if (sw == null) System.clearProperty(SWITCH); else System.setProperty(SWITCH, sw);
        }
    }

    private interface Body { void run(ProxyRig rig, FakeOrigin o) throws Exception; }

    private static LogEntry awaitBody(ProxyRig rig, int index, int length) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            LogEntry e = rig.ctx.store().get(index);
            if (e != null && e.response() != null && e.response().body().length == length) return e;
            Thread.sleep(10);
        }
        throw new AssertionError("the history never held the whole " + length + " byte body");
    }

    public void run() {
        Harness.suite("proxy streaming");

        Harness.test("a body with a length: the browser has the first half while the server is still holding the second, and the history ends with the whole", () ->
            with("1000", null, (rig, o) -> {
                o.gate = new CountDownLatch(1);
                try (Raw b = new Raw(rig.port)) {
                    b.get(o.port(), "/gated/" + N);
                    String head = b.head();
                    Expect.isTrue(head.contains("200 OK") && head.contains("Content-Length: " + N), "the head: " + head);
                    Expect.isTrue(Arrays.equals(b.exactly(N / 2), part(0, N / 2)), "the first half arrived, as sent, while the server waits");
                    Expect.equal(rig.ctx.store().size(), 1, "the exchange is in the history already");
                    Expect.equal(rig.ctx.store().get(0).response().body().length, 0, "with its head");
                    o.gate.countDown();
                    Expect.isTrue(Arrays.equals(b.exactly(N - N / 2), part(N / 2, N)), "and the second half after it");
                    LogEntry e = awaitBody(rig, 0, N);
                    Expect.isTrue(Arrays.equals(e.response().body(), part(0, N)), "the history holds the whole body, in order");
                    b.get(o.port(), "/echo/next");
                    Expect.isTrue(b.head().contains("200 OK"), "the same browser connection goes on");
                    Expect.equal(o.connections.get(), 1, "over the server connection that was kept");
                }
            }));

        Harness.test("a chunked body keeps the server's own chunks on the way to the browser", () ->
            with("1000", null, (rig, o) -> {
                o.gate = new CountDownLatch(1);
                try (Raw b = new Raw(rig.port)) {
                    b.get(o.port(), "/gatedchunked/" + N);
                    String head = b.head();
                    Expect.isTrue(head.toLowerCase().contains("transfer-encoding: chunked"), "still chunked: " + head);
                    Expect.equal(b.line(), Integer.toHexString(N / 2), "the first chunk's size line");
                    Expect.isTrue(Arrays.equals(b.exactly(N / 2), part(0, N / 2)), "its bytes, while the server waits");
                    Expect.equal(b.line(), "", "and its line end");
                    o.gate.countDown();
                    Expect.equal(b.line(), Integer.toHexString(N - N / 2), "the second chunk");
                    Expect.isTrue(Arrays.equals(b.exactly(N - N / 2), part(N / 2, N)), "its bytes");
                    b.line();
                    Expect.equal(b.line(), "0", "the last chunk");
                    b.line();
                    LogEntry e = awaitBody(rig, 0, N);
                    Expect.isTrue(Arrays.equals(e.response().body(), part(0, N)), "the history holds the body whole, without the chunk lines");
                }
            }));

        Harness.test("a body that runs to the close reaches the browser as it comes, and the browser is told the connection ends with it", () ->
            with("1000", null, (rig, o) -> {
                o.gate = new CountDownLatch(1);
                try (Raw b = new Raw(rig.port)) {
                    b.get(o.port(), "/gatedclose/" + N);
                    String head = b.head();
                    Expect.isTrue(head.toLowerCase().contains("connection: close"), "told it closes: " + head);
                    Expect.isTrue(Arrays.equals(b.exactly(N / 2), part(0, N / 2)), "the first half, while the server waits");
                    o.gate.countDown();
                    byte[] rest = b.in.readAllBytes();
                    Expect.isTrue(Arrays.equals(rest, part(N / 2, N)), "the rest, then the end");
                    Expect.isTrue(Arrays.equals(awaitBody(rig, 0, N).response().body(), part(0, N)), "the history holds it whole");
                }
            }));

        Harness.test("a server that goes in the middle of a body leaves the browser with a cut answer, the history with the head and the error, and the next exchange a connection of its own", () ->
            with("1000", null, (rig, o) -> {
                o.gate = new CountDownLatch(1);
                try (Raw b = new Raw(rig.port)) {
                    b.get(o.port(), "/gateddie/" + N);
                    b.head();
                    Expect.isTrue(Arrays.equals(b.exactly(N / 2), part(0, N / 2)), "the first half");
                    o.gate.countDown();
                    byte[] more = new byte[0];
                    try { more = b.in.readAllBytes(); } catch (java.io.IOException reset) { /* a reset is a cut too */ }
                    Expect.equal(more.length, 0, "and nothing after it: the answer is cut, not completed or replaced by an error page");
                    long end = System.currentTimeMillis() + 5000;
                    while (rig.ctx.store().size() == 0 || rig.ctx.store().get(0).error().isEmpty()) {
                        if (System.currentTimeMillis() > end) throw new AssertionError("the error was never noted");
                        Thread.sleep(10);
                    }
                }
                o.gate = null;
                try (Raw again = new Raw(rig.port)) {
                    again.get(o.port(), "/echo/after");
                    String head = again.head();
                    Expect.isTrue(head.contains("200 OK"), "the next exchange is answered: " + head);
                }
                Expect.equal(o.connections.get(), 2, "on a connection of its own");
            }));

        Harness.test("what is needed whole is read whole: a short body, a response rule, the switch off", () -> {
            for (String how : new String[]{"short", "rule", "off"}) {
                with(how.equals("short") ? "100000" : "1000", how.equals("off") ? "false" : null, (rig, o) -> {
                    if (how.equals("rule")) {
                        MatchReplaceRule r = new MatchReplaceRule();
                        r.type = MatchReplaceRule.RESP_BODY;
                        r.match = "zzzzzz";
                        r.replace = "y";
                        rig.server.matchReplace.add(r);
                    }
                    o.gate = new CountDownLatch(1);
                    try (Raw b = new Raw(rig.port)) {
                        b.s.setSoTimeout(700);
                        b.get(o.port(), "/gated/" + N);
                        boolean early = true;
                        try { b.head(); } catch (SocketTimeoutException silent) { early = false; }
                        Expect.isFalse(early, how + ": nothing reaches the browser while the server holds half the body");
                        o.gate.countDown();
                        b.s.setSoTimeout(5000);
                        String head = b.head();
                        Expect.isTrue(head.contains("200 OK"), how + ": the answer comes whole once the body is");
                        Expect.isTrue(Arrays.equals(b.exactly(N), part(0, N)), how + ": every byte");
                    }
                });
            }
        });

        Harness.test("six browsers streaming at once each get exactly their own bytes, and each exchange is in the history whole", () ->
            with("1000", null, (rig, o) -> {
                AtomicInteger wrong = new AtomicInteger();
                List<Thread> ts = new ArrayList<>();
                int size = 300_000;
                for (int t = 0; t < 6; t++) {
                    Thread th = new Thread(() -> {
                        try (Raw b = new Raw(rig.port)) {
                            b.s.setSoTimeout(15_000);
                            for (int i = 0; i < 3; i++) {
                                b.get(o.port(), "/gated/" + size);
                                String head = b.head();
                                if (!head.contains("200 OK") || !Arrays.equals(b.exactly(size), FakeOrigin.pattern(size))) wrong.incrementAndGet();
                            }
                        } catch (Exception e) { wrong.incrementAndGet(); }
                    });
                    ts.add(th);
                    th.start();
                }
                for (Thread th : ts) th.join(60_000);
                Expect.equal(wrong.get(), 0, "every answer whole and in order");
                Expect.isTrue(rig.awaitLogged(18), "recorded");
                long end = System.currentTimeMillis() + 10_000;
                int whole = 0;
                while (System.currentTimeMillis() < end) {
                    whole = 0;
                    for (LogEntry e : rig.ctx.store().all()) if (e.response() != null && e.response().body().length == size) whole++;
                    if (whole == 18) break;
                    Thread.sleep(20);
                }
                Expect.equal(whole, 18, "each of the 18 in the history with its whole body");
            }));
    }
}
