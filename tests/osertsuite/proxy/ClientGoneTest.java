package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A client that goes away in the middle of a request.
 *
 * <p>The proxy took what had arrived for the whole request: a body shorter than its Content-Length, a chunked body with no last
 * chunk, a head with no blank line. It sent that to the server, which waited for the rest until the proxy's read timeout (holding a
 * socket on each side), and it put the request in the history as if the browser had sent it. A request that did not arrive whole is
 * dropped instead.
 */
public final class ClientGoneTest {

    public void run() {
        Harness.suite("a client that goes away mid-request");

        Harness.test("a body that ends before its Content-Length, or before the last chunk, is an error, and a whole one is read", () -> {
            try {
                HttpMessage cl = head("POST / HTTP/1.1\r\nHost: h\r\nContent-Length: 10\r\n\r\n");
                Expect.isTrue(new String(ProxyServer.readBody(new ByteArrayInputStream(Bytes.bytes("0123456789")), cl)).equals("0123456789"), "a whole body");
                Expect.isTrue(throwsEof(() -> ProxyServer.readBody(new ByteArrayInputStream(Bytes.bytes("012")), cl)), "3 of 10 bytes");
                Expect.isTrue(throwsEof(() -> ProxyServer.readBody(new ByteArrayInputStream(new byte[0]), cl)), "none of 10 bytes");
                HttpMessage ch = head("POST / HTTP/1.1\r\nHost: h\r\nTransfer-Encoding: chunked\r\n\r\n");
                Expect.isTrue(ProxyServer.readBody(new ByteArrayInputStream(Bytes.bytes("3\r\nabc\r\n0\r\n\r\n")), ch).length > 0, "a whole chunked body");
                Expect.isTrue(throwsEof(() -> ProxyServer.readBody(new ByteArrayInputStream(Bytes.bytes("3\r\nabc\r\n")), ch)), "no last chunk");
                Expect.isTrue(throwsEof(() -> ProxyServer.readBody(new ByteArrayInputStream(Bytes.bytes("5\r\nab")), ch)), "a chunk cut short");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a head that ends before its blank line is read as it came and told apart from a whole one", () -> {
            try {
                byte[] whole = ProxyServer.readHead(new ByteArrayInputStream(Bytes.bytes("Host: h\r\nX: y\r\n\r\n")));
                Expect.isTrue(whole.length > 0 && ProxyServer.headIsWhole(whole), "a whole head");
                byte[] bare = ProxyServer.readHead(new ByteArrayInputStream(Bytes.bytes("Host: h\nX: y\n\n")));
                Expect.isTrue(ProxyServer.headIsWhole(bare), "a whole head with bare line ends");
                byte[] cut = ProxyServer.readHead(new ByteArrayInputStream(Bytes.bytes("Host: h\r\nX-")));
                Expect.equal(new String(cut, java.nio.charset.StandardCharsets.ISO_8859_1), "Host: h\r\nX-", "a head cut short, as it came");
                Expect.isTrue(!ProxyServer.headIsWhole(cut), "and known to be cut");
                Expect.equal(ProxyServer.readHead(new ByteArrayInputStream(new byte[0])).length, 0, "nothing at all");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("through the proxy, a request that did not arrive whole reaches no server and is listed as it came, marked not sent", () -> {
            try { throughTheProxy(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void throughTheProxy() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-gone-ca");
        caDir.toFile().deleteOnExit();
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
        SuiteContext ctx = new SuiteContext();
        ProxyServer server = new ProxyServer(ctx, caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        AtomicInteger reached = new AtomicInteger();
        try (ServerSocket origin = new ServerSocket(0, 20, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                while (!origin.isClosed()) {
                    try { Socket c = origin.accept(); reached.incrementAndGet(); c.close(); } catch (IOException ignored) { }
                }
            });
            t.setDaemon(true);
            t.start();
            String to = "127.0.0.1:" + origin.getLocalPort();
            String[] cut = {
                "POST http://" + to + "/a HTTP/1.1\r\nHost: " + to + "\r\nContent-Length: 5000000\r\n\r\nabc",
                "POST http://" + to + "/b HTTP/1.1\r\nHost: " + to + "\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n",
                "GET http://" + to + "/c HTTP/1.1\r\nHost: " + to + "\r\nX-",
            };
            for (String request : cut) {
                try (Socket c = new Socket(InetAddress.getLoopbackAddress(), port)) {
                    c.getOutputStream().write(Bytes.bytes(request));
                    c.getOutputStream().flush();
                }
            }
            Thread.sleep(1500);
            Expect.equal(reached.get(), 0, "no server was reached by a request that did not arrive whole");
            Expect.equal(ctx.store().size(), 3, "each is in the history, as the browser sent it");
            for (osertsuite.core.LogEntry e : ctx.store().all()) {
                Expect.isTrue(e.response() == null, "with no response: " + e.request().startLine());
                Expect.isTrue(e.notes().contains("It was not sent"), "and a note saying it was not sent: " + e.notes());
            }
        } finally {
            server.stopAll();
        }
    }

    private interface Read { void go() throws IOException; }

    private static boolean throwsEof(Read r) {
        try { r.go(); return false; } catch (EOFException e) { return true; } catch (IOException e) { return false; }
    }

    private static HttpMessage head(String raw) {
        return new HttpMessage(Bytes.bytes(raw));
    }
}
