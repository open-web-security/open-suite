package opensuite.oast;

import com.sun.net.httpserver.HttpServer;
import opensuite.core.HttpClient;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
                Expect.isTrue(it.poll().isEmpty(), "the oversize body is not parsed");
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
                Expect.isTrue(Interactsh.readCapped(endless, 1024) == null, "refused");
                Expect.isTrue(served[0] <= 1025 + 8192, "read " + served[0] + " bytes of an answer with no end");
                Expect.equal(Interactsh.readCapped(new java.io.ByteArrayInputStream("abc".getBytes()), 1024).length, 3, "a small answer is kept");
                Expect.equal(Interactsh.readCapped(new java.io.ByteArrayInputStream(new byte[1024]), 1024).length, 1024, "an answer at the limit is kept");
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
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

    /** An Interactsh pretending its registration already happened. */
    private static Interactsh registered(String serverUrl) throws Exception {
        Interactsh it = new Interactsh(serverUrl, "");
        Field f = Interactsh.class.getDeclaredField("registered");
        f.setAccessible(true);
        f.setBoolean(it, true);
        return it;
    }
}
