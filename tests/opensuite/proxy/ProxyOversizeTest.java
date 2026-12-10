package opensuite.proxy;

import opensuite.core.HttpMessage;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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

        Harness.test("the proxy answers an oversized head with 431 and closes", () -> {
            try { over(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void over() throws Exception {
        Path caDir = Files.createTempDirectory("opensuite-oversize-ca");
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
