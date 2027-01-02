package osertsuite.oast;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpClient;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A poll answer the server sends must not take the poller down with it:
 * an undecryptable batch key or an unbounded body comes back as no
 * interactions, and polling carries on.
 */
public final class InteractshPollTest {

    public void run() {
        Harness.suite("interactsh poll hardening");

        Harness.test("a payload's name is written as a server looks for it: each part in its own alphabet, at its own length", () -> {
            for (int i = 0; i < 40; i++) {
                Interactsh it;
                try { it = new Interactsh("https://oast.example", ""); } catch (Exception e) { throw new AssertionError(e); }
                String id = it.correlationId();
                Expect.isTrue(id.matches("[a-v][0-9a-v]{19}"), "the first part, 20 characters of 0-9 and a-v, starting with a letter: " + id);
                String host = it.newPayloadHost();
                Expect.isTrue(host.startsWith(id) && host.endsWith(".oast.example"), "the payload begins with the first part: " + host);
                String nonce = host.substring(id.length(), host.length() - ".oast.example".length());
                Expect.isTrue(nonce.matches("[ybndrfgejkmcpqxotuwiszah][ybndrfg8ejkmcpqxot1uwisza345h769]{12}"),
                        "the second part, 13 characters of the second alphabet, starting with a letter: " + nonce);
                String custom = it.newPayloadHost("Shop-1");
                Expect.isTrue(custom.startsWith(id) && custom.endsWith("-shop-1.oast.example"), "custom data follows the second part: " + custom);
            }
        });

        Harness.test("a poll whose aes_key cannot be decoded returns nothing instead of throwing", () -> {
            HttpServer srv = serve("{\"aes_key\":\"!!!notbase64!!!\",\"data\":[\"AAAA\"]}");
            try {
                Interactsh it = registered("http://127.0.0.1:" + srv.getAddress().getPort());
                Expect.isTrue(it.poll().isEmpty(), "the undecryptable batch is dropped whole, like one bad record");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { srv.stop(0); }
        });

        Harness.test("a poll body past the body limit is refused whole instead of read into the heap", () -> {
            HttpServer srv = serve("x".repeat(100_000));
            long before = HttpClient.bodyLimitBytes;
            HttpClient.bodyLimitBytes = 1024;
            try {
                Interactsh it = registered("http://127.0.0.1:" + srv.getAddress().getPort());
                try { it.poll(); Expect.isTrue(false, "an answer past the limit is said, not read as nothing"); }
                catch (java.io.IOException e) { Expect.isTrue(e.getMessage().contains("larger than") && e.getMessage().contains("KB"), e.getMessage()); }
            } catch (Exception e) { throw new RuntimeException(e); }
            finally {
                HttpClient.bodyLimitBytes = before;
                srv.stop(0);
            }
        });

        Harness.test("an answer with no end is read no further than the limit", () -> {
            long[] served = { 0 };
            java.io.InputStream endless = new java.io.InputStream() {
                public int read() { served[0]++; return 'x'; }
                public int read(byte[] b, int off, int len) { served[0] += len; java.util.Arrays.fill(b, off, off + len, (byte) 'x'); return len; }
            };
            try {
                Expect.isTrue(Interactsh.readCapped(endless, 1024, 5_000) == null, "refused");
                Expect.isTrue(served[0] <= 1025 + 8192, "read " + served[0] + " bytes of an answer with no end");
                Expect.equal(Interactsh.readCapped(new java.io.ByteArrayInputStream("abc".getBytes()), 1024, 5_000).length, 3, "a small answer is kept");
                Expect.equal(Interactsh.readCapped(new java.io.ByteArrayInputStream(new byte[1024]), 1024, 5_000).length, 1024, "an answer at the limit is kept");
                Expect.equal(Interactsh.readCapped(new java.io.ByteArrayInputStream(new byte[0]), 1024, 5_000).length, 0, "an empty answer is kept");
                Expect.isTrue(Interactsh.readCapped(new java.io.ByteArrayInputStream(new byte[1025]), 1024, 5_000) == null, "one byte over the limit is refused");
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("an answer that stops, or comes a byte at a time, is cut off when its time is up, and the stream is closed", () -> {
            java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
            java.io.InputStream stalled = new java.io.InputStream() {
                final Object gate = new Object();
                public int read() throws java.io.IOException {
                    synchronized (gate) { while (!closed.get()) { try { gate.wait(); } catch (InterruptedException e) { throw new java.io.IOException(e); } } }
                    throw new java.io.IOException("closed");
                }
                public void close() { synchronized (gate) { closed.set(true); gate.notifyAll(); } }
            };
            long t0 = System.nanoTime();
            try { Interactsh.readCapped(stalled, 1 << 20, 400); Expect.isTrue(false, "should have been cut off"); }
            catch (java.io.IOException e) { Expect.isTrue(e.getMessage().contains("did not finish its answer"), e.getMessage()); }
            Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 5_000, "cut off within seconds");
            Expect.isTrue(closed.get(), "and its stream was closed");
            long[] sent = { 0 };
            java.util.concurrent.atomic.AtomicBoolean dripClosed = new java.util.concurrent.atomic.AtomicBoolean();
            java.io.InputStream drip = new java.io.InputStream() {
                public int read() throws java.io.IOException {
                    if (dripClosed.get()) throw new java.io.IOException("closed");
                    try { Thread.sleep(50); } catch (InterruptedException e) { throw new java.io.IOException(e); }
                    sent[0]++;
                    return 'x';
                }
                public void close() { dripClosed.set(true); }
            };
            try { Interactsh.readCapped(drip, 1 << 20, 400); Expect.isTrue(false, "should have been cut off"); }
            catch (java.io.IOException e) { Expect.isTrue(e.getMessage().contains("did not finish"), e.getMessage()); }
            Expect.isTrue(sent[0] < 40, "a byte at a time stopped after " + sent[0] + " bytes");
        });

        Harness.test("an answer that keeps coming at a fair rate is read to its end, however long it takes, and may hold what any body may", () -> {
            // 64 KB every 60 ms for about a second: three times the 300 ms first given, and far faster than the least rate.
            // The first chunk comes at once: it is the bytes that have arrived that give an answer its time, and a slow
            // runner can hold a thread back for longer than the 300 ms before it has sent anything.
            java.io.InputStream fair = new java.io.InputStream() {
                int sent;
                @Override public int read() { throw new UnsupportedOperationException(); }
                @Override public int read(byte[] b, int off, int len) {
                    if (sent >= 16) return -1;
                    if (sent > 0) { try { Thread.sleep(60); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
                    sent++;
                    int n = Math.min(len, 1 << 16);
                    java.util.Arrays.fill(b, off, off + n, (byte) 'x');
                    return n;
                }
            };
            try { Expect.equal(Interactsh.readCapped(fair, 8 << 20, 300).length, 16 << 16, "all of it, though it took three times the time first given"); }
            catch (java.io.IOException e) { throw new RuntimeException(e); }
            Expect.equal(Interactsh.answerLimit(), Math.min(Integer.MAX_VALUE - 9, osertsuite.core.HttpClient.bodyLimit()), "the limit on an answer is the suite's own limit on a body");
        });

        Harness.test("a server that sends its answer slowly cannot hold the poll, and the next poll works", () -> {
            HttpServer srv = serve("{\"data\":[]}");
            srv.createContext("/slow", ex -> {
                ex.sendResponseHeaders(200, 0);
                try {
                    for (int i = 0; i < 100; i++) { ex.getResponseBody().write('x'); ex.getResponseBody().flush(); Thread.sleep(100); }
                } catch (Exception gone) { /* the client left */ }
                finally { ex.close(); }
            });
            try {
                Interactsh.answerWithin(500);
                long t0 = System.nanoTime();
                try { registeredPollAt(srv, "/slow").poll(); Expect.isTrue(false, "should have been cut off"); }
                catch (java.io.IOException e) { Expect.isTrue(e.getMessage().contains("did not finish"), e.getMessage()); }
                Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 6_000, "the poll gave up within seconds");
                Interactsh.answerWithin(Interactsh.ANSWER_MILLIS);
                Expect.isTrue(registered("http://127.0.0.1:" + srv.getAddress().getPort()).poll().isEmpty(), "and the next poll works");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { Interactsh.answerWithin(Interactsh.ANSWER_MILLIS); srv.stop(0); }
        });

        Harness.test("a registration the server refuses says so in a line, however much it sends and whatever it sends", () -> {
            String hostile = "denied\r\nSet-Cookie: x\u0007\n" + "A".repeat(100_000);
            HttpServer srv;
            try {
                srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                srv.createContext("/register", ex -> {
                    byte[] b = hostile.getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(403, b.length);
                    ex.getResponseBody().write(b);
                    ex.close();
                });
                srv.start();
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
            try {
                Interactsh it = new Interactsh("http://127.0.0.1:" + srv.getAddress().getPort(), "");
                it.register();
                Expect.isTrue(false, "should have failed");
            } catch (IllegalStateException e) {
                String m = e.getMessage();
                Expect.isTrue(m.startsWith("registration failed: HTTP 403 denied"), m);
                Expect.isTrue(m.length() < Interactsh.MOST_SHOWN + 60, "short: " + m.length());
                Expect.isTrue(m.chars().noneMatch(Character::isISOControl), "no line breaks or control characters");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { srv.stop(0); }
        });

        Harness.test("a poll the server refuses is said with its status and its reason, and one that announces more than it sends is cut off", () -> {
            HttpServer srv;
            try {
                srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                srv.createContext("/refuse/poll", ex -> { byte[] b = "unknown client\r\nmore".getBytes(); ex.sendResponseHeaders(401, b.length); ex.getResponseBody().write(b); ex.close(); });
                srv.createContext("/short/poll", ex -> {
                    ex.sendResponseHeaders(200, 1_000_000);
                    try { ex.getResponseBody().write("{\"da".getBytes()); ex.getResponseBody().flush(); Thread.sleep(3_000); } catch (Exception gone) { /* the client left */ }
                    finally { ex.close(); }
                });
                srv.start();
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
            try {
                try { registeredPollAt(srv, "/refuse").poll(); Expect.isTrue(false, "a refused poll is said"); }
                catch (java.io.IOException e) { Expect.equal(e.getMessage(), "poll refused: HTTP 401 unknown client  more", "status and reason on one line"); }
                Interactsh.answerWithin(500);
                long t0 = System.nanoTime();
                try { registeredPollAt(srv, "/short").poll(); Expect.isTrue(false, "an answer that stops short is cut off"); }
                catch (java.io.IOException e) { Expect.isTrue(e.getMessage().contains("did not finish") || e.getMessage().contains("closed") || e.getMessage().contains("premature"), e.getMessage()); }
                Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 6_000, "within seconds");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { Interactsh.answerWithin(Interactsh.ANSWER_MILLIS); srv.stop(0); }
        });

        Harness.test("a server that has forgotten the registration is registered with again, under the same identifiers, and polled once more", () -> {
            HttpServer srv;
            try { srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            try {
                java.util.List<String> registrations = new java.util.concurrent.CopyOnWriteArrayList<>(), polls = new java.util.concurrent.CopyOnWriteArrayList<>();
                java.util.concurrent.atomic.AtomicBoolean known = new java.util.concurrent.atomic.AtomicBoolean(), always = new java.util.concurrent.atomic.AtomicBoolean();
                srv.createContext("/register", ex -> {
                    String sent = new String(ex.getRequestBody().readAllBytes());
                    registrations.add(sent.replaceAll(".*\"correlation-id\":\"([^\"]+)\".*", "$1") + " " + sent.replaceAll(".*\"secret-key\":\"([^\"]+)\".*", "$1"));
                    known.set(true);
                    byte[] b = "{}".getBytes(); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
                });
                srv.createContext("/poll", ex -> {
                    polls.add(ex.getRequestURI().getRawQuery());
                    boolean ok = known.get() && !always.get();
                    byte[] b = (ok ? "{\"data\":[],\"aes_key\":\"\"}" : "{\"error\":\"could not get correlation-id from cache\"}").getBytes();
                    ex.sendResponseHeaders(ok ? 200 : 400, b.length); ex.getResponseBody().write(b); ex.close();
                });
                srv.start();
                Interactsh c = new Interactsh("http://127.0.0.1:" + srv.getAddress().getPort(), "");
                c.register();
                Expect.equal(c.poll().size(), 0, "a poll while the server knows the client");
                known.set(false);   // the server was restarted, or let the registration go
                Expect.equal(c.poll().size(), 0, "the poll after it is answered, not refused");
                Expect.equal(registrations.size(), 2, "the client registered again");
                Expect.equal(registrations.get(1), registrations.get(0), "with the identifier and the secret it had, so its payloads stay its own");
                Expect.equal(polls.size(), 3, "and polled once more");
                Expect.equal(polls.get(2), polls.get(0), "as the same client");
                always.set(true);   // a server that goes on saying so is not asked for ever
                boolean refused = false;
                try { c.poll(); }
                catch (java.io.IOException e) { refused = true; Expect.isTrue(e.getMessage().contains("poll refused: HTTP 400"), "said as a refusal: " + e.getMessage()); }
                Expect.isTrue(refused, "a server that still does not know the client is a refusal");
                Expect.equal(registrations.size(), 3, "after one more registration");
                Expect.equal(polls.size(), 5, "and one more poll, no more");
            } catch (AssertionError e) { throw e;
            } catch (Exception e) { throw new AssertionError(e);
            } finally { srv.stop(0); }
        });

        Harness.test("a registration answered with more than the limit is refused whole, with the size in words", () -> {
            HttpServer srv;
            try {
                srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                srv.createContext("/register", ex -> { byte[] b = "x".repeat(100_000).getBytes(); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close(); });
                srv.start();
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
            long before = HttpClient.bodyLimitBytes;
            HttpClient.bodyLimitBytes = 2048;
            try {
                Interactsh it = new Interactsh("http://127.0.0.1:" + srv.getAddress().getPort(), "");
                it.register();
                Expect.isTrue(false, "should be refused");
            } catch (IllegalStateException e) { Expect.equal(e.getMessage(), "registration failed: the response is larger than 2 KB", e.getMessage()); }
            catch (Exception e) { throw new RuntimeException(e); }
            finally { srv.stop(0); HttpClient.bodyLimitBytes = before; }
        });

        Harness.test("a limit that cannot be read is refused up front", () -> {
            for (long bad : new long[] { -1, Long.MAX_VALUE, Integer.MAX_VALUE })
                try { Interactsh.readCapped(new java.io.ByteArrayInputStream(new byte[0]), bad, 1000); Expect.isTrue(false, "refused " + bad); }
                catch (IllegalArgumentException expected) { /* refused */ } catch (java.io.IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a registration the server accepts is registered", () -> {
            HttpServer srv;
            try {
                srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                srv.createContext("/register", ex -> { byte[] b = "{}".getBytes(); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close(); });
                srv.start();
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
            try {
                Interactsh it = new Interactsh("http://127.0.0.1:" + srv.getAddress().getPort(), "");
                it.register();
                Expect.isTrue(it.isRegistered(), "registered");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { srv.stop(0); }
        });

        Harness.test("shown cuts and cleans what a server said", () -> {
            Expect.equal(Interactsh.shown("a\nb\tc".getBytes()), "a b c", "breaks become spaces");
            Expect.equal(Interactsh.shown(new byte[0]), "", "nothing");
            Expect.isTrue(Interactsh.shown("x".repeat(5000).getBytes()).length() <= Interactsh.MOST_SHOWN + 3, "cut");
            Expect.isTrue(Interactsh.shown("x".repeat(5000).getBytes()).endsWith("..."), "and marked as cut");
            Expect.equal(Interactsh.shown(new byte[] { (byte) 0xff, (byte) 0xfe, 'o', 'k' }).endsWith("ok"), true, "bytes that are not text do not throw");
        });

        Harness.test("a well-formed empty poll still returns nothing", () -> {
            HttpServer srv = serve("{\"data\":[]}");
            try {
                Interactsh it = registered("http://127.0.0.1:" + srv.getAddress().getPort());
                Expect.isTrue(it.poll().isEmpty(), "empty stays empty");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { srv.stop(0); }
        });
    }

    private static HttpServer serve(String pollBody) {
        try {
            HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            AtomicReference<String> body = new AtomicReference<>(pollBody);
            srv.createContext("/poll", ex -> {
                byte[] b = body.get().getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            srv.start();
            return srv;
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** An Interactsh pretending its registration already happened, that polls at {@code path} of the server. */
    private static Interactsh registeredPollAt(HttpServer srv, String path) throws Exception {
        Interactsh it = registered("http://127.0.0.1:" + srv.getAddress().getPort());
        it.pollAt("http://127.0.0.1:" + srv.getAddress().getPort() + path, false);
        return it;
    }

    /** An Interactsh pretending its registration already happened. */
    private static Interactsh registered(String serverUrl) throws Exception {
        Interactsh it = new Interactsh(serverUrl, "");
        Field f = Interactsh.class.getDeclaredField("registered");
        f.setAccessible(true);
        f.setBoolean(it, true);
        return it;
    }
}
