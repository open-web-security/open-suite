package osertsuite.proxy;

import osertsuite.core.HttpMessage;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

/** A request head or a packed body past the proxy's limit is refused or left alone, never cut and passed on. */
public final class ProxyOversizeTest {

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    /** A request head of about this many bytes. */
    private static byte[] head(int size) {
        StringBuilder sb = new StringBuilder("GET / HTTP/1.1\r\nHost: h\r\nX-Pad: ");
        while (sb.length() < size - 4) sb.append('a');
        return bytes(sb.append("\r\n\r\n").toString());
    }

    public void run() {
        Harness.suite("proxy oversize");

        Harness.test("a head at the limit is read whole", () -> {
            byte[] h = head(ProxyServer.MAX_HEAD);
            try { Expect.equal(ProxyServer.readHead(new ByteArrayInputStream(h)).length, h.length, "the whole head"); }
            catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a head past the limit is refused, and not handed on cut short", () -> {
            byte[] h = head(ProxyServer.MAX_HEAD + 10);
            boolean refused = false;
            try { ProxyServer.readHead(new ByteArrayInputStream(h)); }
            catch (ProxyServer.HeadTooLarge e) { refused = true; }
            catch (IOException e) { throw new RuntimeException(e); }
            Expect.isTrue(refused, "HeadTooLarge");
        });

        Harness.test("a packed request body that unpacks past the limit is passed on as it came", () -> {
            ByteArrayOutputStream packed = new ByteArrayOutputStream();
            try (GZIPOutputStream z = new GZIPOutputStream(packed)) { z.write(new byte[1000]); }
            catch (IOException e) { throw new RuntimeException(e); }
            byte[] hd = bytes("POST /x HTTP/1.1\r\nHost: h\r\nContent-Encoding: gzip\r\nContent-Length: " + packed.size() + "\r\n\r\n");
            byte[] raw = new byte[hd.length + packed.size()];
            System.arraycopy(hd, 0, raw, 0, hd.length);
            System.arraycopy(packed.toByteArray(), 0, raw, hd.length, packed.size());
            HttpMessage request = new HttpMessage(raw.clone());
            ProxyServer.unpackRequestBody(request, 999);
            Expect.isTrue(java.util.Arrays.equals(request.raw(), raw), "untouched, not a cut-short body with a new length");
            request = new HttpMessage(raw.clone());
            ProxyServer.unpackRequestBody(request, 1000);
            Expect.equal(request.body().length, 1000, "exactly at the limit is unpacked");
        });

        Harness.test("the request line is read on its own, and nothing after it", () -> {
            try {
                ByteArrayInputStream in = new ByteArrayInputStream(bytes("GET / HTTP/1.1\r\nHost: h\r\n\r\nbody"));
                Expect.equal(new String(ProxyServer.readStartLine(in), StandardCharsets.ISO_8859_1), "GET / HTTP/1.1\r\n", "the request line");
                Expect.equal(new String(in.readAllBytes(), StandardCharsets.ISO_8859_1), "Host: h\r\n\r\nbody", "the rest is left to read");
                Expect.isFalse(ProxyServer.isConnect(bytes("GET / HTTP/1.1\r\n")), "a GET is read through a buffer");
            } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        });

        Harness.test("a CONNECT after blank lines is still seen, so its TLS bytes are not read ahead", () -> {
            try {
                ByteArrayInputStream in = new ByteArrayInputStream(bytes("\r\n\r\nCONNECT h:443 HTTP/1.1\r\n\r\n\u0016\u0003\u0001"));
                byte[] line = ProxyServer.readStartLine(in);
                Expect.equal(new String(line, StandardCharsets.ISO_8859_1), "\r\n\r\nCONNECT h:443 HTTP/1.1\r\n", "read past the blank lines to the request line");
                Expect.isTrue(ProxyServer.isConnect(line), "seen as a CONNECT");
                Expect.equal(new String(in.readAllBytes(), StandardCharsets.ISO_8859_1), "\r\n\u0016\u0003\u0001", "the handshake bytes are left where they were");
            } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        });

        Harness.test("a response past the body limit ends honestly: what was kept, then the connection closed, with no framing that says it is whole", () -> {
            try { cutResponse(); } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a cut response is written as its head with one framing, what was kept as one chunk, and no last chunk", () -> {
            try {
                HttpMessage cut = new HttpMessage(bytes("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 99999\r\n\r\nhello"));
                ByteArrayOutputStream wire = new ByteArrayOutputStream();
                ProxyServer.writeCutResponse(wire, cut);
                String text = wire.toString(StandardCharsets.ISO_8859_1);
                Expect.isTrue(text.startsWith("HTTP/1.1 200 OK\r\n"), "the status line");
                Expect.isTrue(text.contains("Transfer-Encoding: chunked\r\n") && text.contains("Connection: close\r\n"), "chunked, and closing: " + text);
                Expect.isFalse(text.toLowerCase().contains("content-length"), "no length to contradict the chunks");
                Expect.isTrue(text.endsWith("\r\n\r\n5\r\nhello\r\n"), "the kept bytes as one chunk, with no last chunk: " + text);
                ByteArrayOutputStream none = new ByteArrayOutputStream();
                ProxyServer.writeCutResponse(none, new HttpMessage(bytes("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n")));
                Expect.isTrue(none.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n"), "a cut with nothing kept is a head and no chunk");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a response a rule or an edit has put in place of the server's cut one is not treated as cut", () -> {
            HttpMessage server = new HttpMessage(bytes("HTTP/1.1 200 OK\r\nContent-Length: 99999\r\n\r\nhello"));
            Expect.isTrue(ProxyServer.stillCut(true, server, server.copy()), "the server's own, unchanged");
            Expect.isFalse(ProxyServer.stillCut(true, server, new HttpMessage(bytes("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nedit!"))), "an edited body");
            Expect.isFalse(ProxyServer.stillCut(false, server, server.copy()), "not cut at all");
        });

        Harness.test("the proxy answers an oversized head with 431 and closes", () -> {
            try { over(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    /** A server that sends 3 MB, Content-Length or chunked, to a proxy that keeps 1 MB. */
    private static void cutResponse() throws Exception {
        long before = osertsuite.core.HttpClient.bodyLimitBytes;
        osertsuite.core.HttpClient.bodyLimitBytes = 1 << 20;
        Path caDir = Files.createTempDirectory("osertsuite-cut-ca");
        caDir.toFile().deleteOnExit();
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
        SuiteContext ctx = new SuiteContext();
        ProxyServer server = new ProxyServer(ctx, caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        try (ServerSocket origin = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                while (!origin.isClosed()) {
                    try (Socket c = origin.accept()) {
                        InputStream in = c.getInputStream();
                        StringBuilder head = new StringBuilder();
                        int b;
                        while ((b = in.read()) >= 0) { head.append((char) b); if (head.toString().endsWith("\r\n\r\n")) break; }
                        OutputStream out = c.getOutputStream();
                        byte[] piece = new byte[65536];
                        java.util.Arrays.fill(piece, (byte) 'h');
                        if (head.toString().contains("/chunked")) {
                            out.write(bytes("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"));
                            for (int i = 0; i < 48; i++) { out.write(bytes("10000\r\n")); out.write(piece); out.write(bytes("\r\n")); }
                            out.write(bytes("0\r\n\r\n"));
                        } else {
                            out.write(bytes("HTTP/1.1 200 OK\r\nContent-Length: 3145728\r\n\r\n"));
                            for (int i = 0; i < 48; i++) out.write(piece);
                        }
                        out.flush();
                    } catch (Exception ignored) { }
                }
            });
            t.setDaemon(true);
            t.start();
            for (String path : new String[] { "/length", "/chunked" }) {
                try (Socket c = new Socket()) {
                    c.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
                    c.setSoTimeout(10000);
                    c.getOutputStream().write(bytes("GET http://127.0.0.1:" + origin.getLocalPort() + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + origin.getLocalPort() + "\r\n\r\n"));
                    c.getOutputStream().flush();
                    ByteArrayOutputStream got = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    boolean closed = false;
                    try { while ((n = c.getInputStream().read(buf)) >= 0) got.write(buf, 0, n); closed = true; }
                    catch (java.net.SocketTimeoutException hung) { /* judged below */ }
                    Expect.isTrue(closed, path + ": the proxy closed the connection, and did not leave the browser waiting for the rest");
                    String text = got.toString(StandardCharsets.ISO_8859_1);
                    Expect.isTrue(text.startsWith("HTTP/1.1 200"), path + ": the head came: " + text.lines().findFirst().orElse(""));
                    Expect.isTrue(got.size() < 2 * 1024 * 1024, path + ": no more than was kept came: " + got.size());
                    Expect.isTrue(got.size() > 512 * 1024, path + ": what was kept came: " + got.size());
                    Expect.isFalse(text.endsWith("0\r\n\r\n"), path + ": no last chunk, so the browser does not take it for the whole");
                    Expect.isFalse(text.toLowerCase().contains("content-length: 3145728") && closed && got.size() < 3145728 && text.toLowerCase().contains("transfer-encoding"),
                            path + ": one framing, not two");
                }
            }
        } finally {
            server.stopAll();
            osertsuite.core.HttpClient.bodyLimitBytes = before;
        }
    }

    private static void over() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-oversize-ca");
        caDir.toFile().deleteOnExit();
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
        SuiteContext ctx = new SuiteContext();
        ProxyServer server = new ProxyServer(ctx, caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        try (Socket c = new Socket()) {
            c.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
            c.setSoTimeout(5000);
            OutputStream out = c.getOutputStream();
            try { out.write(head(ProxyServer.MAX_HEAD + 100)); out.flush(); } catch (IOException tooLate) { /* closed after the 431 */ }
            InputStream in = c.getInputStream();
            StringBuilder sb = new StringBuilder();
            int b;
            try { while ((b = in.read()) >= 0 && sb.length() < 400) sb.append((char) b); } catch (IOException e) { /* reset after the reply */ }
            Expect.isTrue(sb.toString().startsWith("HTTP/1.1 431"), "431, got: " + sb.toString().lines().findFirst().orElse("(nothing)"));
        } finally {
            server.stopAll();
        }
    }
}
