package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.core.SuiteContext;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * When the browser's connection may carry another exchange.
 *
 * <p>A response with no Content-Length and no chunked encoding is delimited by
 * the connection closing. The proxy relayed such a response and then kept the
 * connection, so the browser had no way to tell where the body ended and read
 * the next response as part of it. A 200 that says nothing about its length is
 * the case that broke; the framed cases and the bodiless ones must keep the
 * connection as they did.
 */
public final class ResponseFramingTest {

    public void run() {
        Harness.suite("response framing");

        Harness.test("an unframed response ends the connection; a framed one keeps it", () -> {
            HttpMessage get = req("GET", "/");
            HttpMessage head = req("HEAD", "/");

            // Unframed: no Content-Length, no chunked. Only the close ends it.
            Expect.isFalse(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nhello")),
                    "a 200 with neither Content-Length nor chunked ends the connection");

            // Framed by Content-Length.
            Expect.isTrue(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello")),
                    "a Content-Length response may be followed by another");

            // Framed by chunked encoding, even when the proxy kept the framing.
            Expect.isTrue(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n")),
                    "a chunked response may be followed by another");

            // Bodiless statuses, and a HEAD whose body was never going to come.
            Expect.isTrue(ProxyServer.keepConnectionAfter(get, resp("HTTP/1.1 204 No Content\r\n\r\n")),
                    "204 carries no body");
            Expect.isTrue(ProxyServer.keepConnectionAfter(get, resp("HTTP/1.1 304 Not Modified\r\n\r\n")),
                    "304 carries no body");
            Expect.isTrue(ProxyServer.keepConnectionAfter(head, resp("HTTP/1.1 200 OK\r\n\r\n")),
                    "a HEAD response has no body to end");

            // The server asking to close wins over any framing.
            Expect.isFalse(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nConnection: close\r\n\r\nhello")),
                    "Connection: close is obeyed");
            Expect.isFalse(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nConnection: Close\r\n\r\nhello")),
                    "and it is matched without regard to case");
        });

        runClientClose();
    }

    private void runClientClose() {
        Harness.test("a client that asks to close, or speaks HTTP/1.0 without keep-alive, is answered and then let go", () -> {
            Expect.isTrue(ProxyServer.clientEndsConnection(raw("GET / HTTP/1.1\r\nHost: h\r\nConnection: close\r\n\r\n")), "Connection: close");
            Expect.isTrue(ProxyServer.clientEndsConnection(raw("GET / HTTP/1.1\r\nHost: h\r\nConnection: Keep-Alive, Close\r\n\r\n")), "close among tokens, any case");
            Expect.isTrue(ProxyServer.clientEndsConnection(raw("GET http://h/ HTTP/1.1\r\nHost: h\r\nProxy-Connection: close\r\n\r\n")), "Proxy-Connection: close");
            Expect.isTrue(ProxyServer.clientEndsConnection(raw("GET / HTTP/1.0\r\n\r\n")), "HTTP/1.0 closes by default");
            Expect.isFalse(ProxyServer.clientEndsConnection(raw("GET / HTTP/1.0\r\nConnection: keep-alive\r\n\r\n")), "HTTP/1.0 that asked to keep it");
            Expect.isFalse(ProxyServer.clientEndsConnection(raw("GET http://h/ HTTP/1.0\r\nProxy-Connection: Keep-Alive\r\n\r\n")), "HTTP/1.0 that asked the proxy to keep it");
            Expect.isFalse(ProxyServer.clientEndsConnection(raw("GET / HTTP/1.1\r\nHost: h\r\nConnection: x-closed\r\n\r\n")), "a token that only contains the word");
            Expect.isFalse(ProxyServer.clientEndsConnection(raw("GET / HTTP/1.1\r\nHost: h\r\n\r\n")), "HTTP/1.1 keeps by default");
            Expect.isFalse(ProxyServer.clientEndsConnection(raw("GET / HTTP/1.1\r\nHost: h\r\nConnection: keep-alive\r\n\r\n")), "HTTP/1.1 keep-alive");
        });

        Harness.test("through the proxy, a request that asked to close gets its answer and the connection ends; others stay open", () -> {
            try { clientClose(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    /** Four clients, one origin that answers with a Content-Length and never closes by itself. */
    private static void clientClose() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-close-ca");
        caDir.toFile().deleteOnExit();
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
        ProxyServer server = new ProxyServer(new SuiteContext(), caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        try (ServerSocket origin = new ServerSocket(0, 20, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                while (!origin.isClosed()) {
                    try {
                        Socket c = origin.accept();
                        Thread.startVirtualThread(() -> {
                            try (c) {
                                InputStream in = c.getInputStream();
                                byte[] b = new byte[4096];
                                while (in.read(b) > 0) {
                                    c.getOutputStream().write(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"));
                                    c.getOutputStream().flush();
                                }
                            } catch (IOException ignored) { }
                        });
                    } catch (IOException ignored) { }
                }
            });
            t.setDaemon(true);
            t.start();
            String to = "127.0.0.1:" + origin.getLocalPort();
            String[][] cases = {
                { "HTTP/1.1 + Connection: close", "GET http://" + to + "/a HTTP/1.1\r\nHost: " + to + "\r\nConnection: close\r\n\r\n", "ends" },
                { "HTTP/1.0 alone", "GET http://" + to + "/b HTTP/1.0\r\n\r\n", "ends" },
                { "HTTP/1.1 alone", "GET http://" + to + "/c HTTP/1.1\r\nHost: " + to + "\r\n\r\n", "stays" },
                { "HTTP/1.0 + keep-alive", "GET http://" + to + "/d HTTP/1.0\r\nConnection: keep-alive\r\n\r\n", "stays" },
            };
            for (String[] k : cases) {
                try (Socket c = new Socket(InetAddress.getLoopbackAddress(), port)) {
                    c.setSoTimeout(2000);
                    c.getOutputStream().write(Bytes.bytes(k[1]));
                    c.getOutputStream().flush();
                    StringBuilder got = new StringBuilder();
                    boolean eof = false;
                    byte[] buf = new byte[4096];
                    try {
                        int n;
                        while ((n = c.getInputStream().read(buf)) >= 0) {
                            if (n == 0) continue;
                            got.append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
                        }
                        eof = true;
                    } catch (SocketTimeoutException waiting) { /* judged below */ }
                    Expect.isTrue(got.toString().contains("ok"), k[0] + ": the answer came: " + got);
                    if (k[2].equals("ends")) Expect.isTrue(eof, k[0] + ": the proxy ended the connection after the answer");
                    else Expect.isFalse(eof, k[0] + ": the connection stayed open for another request");
                }
            }
        } finally {
            server.stopAll();
        }
    }

    private static HttpMessage raw(String text) {
        return new HttpMessage(Bytes.bytes(text));
    }

    private static HttpMessage req(String method, String path) {
        return new HttpMessage(Bytes.bytes(method + " " + path + " HTTP/1.1\r\nHost: example.test\r\n\r\n"));
    }

    private static HttpMessage resp(String raw) {
        return new HttpMessage(Bytes.bytes(raw));
    }
}
