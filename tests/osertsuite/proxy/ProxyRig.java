package osertsuite.proxy;

import osertsuite.core.SuiteContext;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** A proxy on a free loopback port and a small HTTP/1.1 client that talks to it as a browser does: absolute-form requests on one kept connection. */
final class ProxyRig implements AutoCloseable {
    final SuiteContext ctx = new SuiteContext();
    final ProxyServer server;
    final int port;
    private final boolean keptBefore = osertsuite.core.HttpClient.defaultKeepAlive;

    /** A proxy with "Use keep-alive for HTTP/1" ticked, so its connections to the server are kept. */
    ProxyRig() throws Exception { this(true); }

    /** A proxy with "Use keep-alive for HTTP/1" ticked or not; the setting is put back on close. */
    ProxyRig(boolean keepAlive) throws Exception {
        osertsuite.core.HttpClient.defaultKeepAlive = keepAlive;
        java.nio.file.Path dir = Files.createTempDirectory("osertsuite-rig-ca");
        dir.toFile().deleteOnExit();
        dir.resolve("ca.p12").toFile().deleteOnExit();
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
        server = new ProxyServer(ctx, dir);
        server.listeners().get(0).port = port;
        server.startAll();
    }

    /** What a response came to. */
    record Response(int status, String head, String body, boolean closes) {}

    /** One browser connection to the proxy. */
    final class Browser implements AutoCloseable {
        private Socket s;
        private InputStream in;
        private OutputStream out;

        Browser() throws Exception { open(); }

        private void open() throws Exception {
            s = new Socket();
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
            s.setSoTimeout(15_000);
            in = s.getInputStream();
            out = s.getOutputStream();
        }

        /** Send a request for {@code path} on the origin at {@code originPort} and read its answer; a connection the proxy ended is opened again first. */
        Response send(String method, int originPort, String path, String body) throws Exception {
            if (s.isClosed()) open();
            write(method, originPort, path, body);
            return read(method.equals("HEAD"));
        }

        /** Send exactly these bytes. */
        void writeRaw(String text) throws Exception {
            if (s.isClosed()) open();
            out.write(text.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }

        void write(String method, int originPort, String path, String body) throws Exception {
            if (s.isClosed()) open();
            String target = "http://127.0.0.1:" + originPort + path;
            out.write((method + " " + target + " HTTP/1.1\r\nHost: 127.0.0.1:" + originPort + "\r\nContent-Length: " + body.length() + "\r\n\r\n" + body)
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }

        Response read(boolean head) throws Exception {
            String h = readHead(in);
            if (h == null) { s.close(); return new Response(0, "", "", true); }
            int status = Integer.parseInt(h.substring(9, 12));
            String lower = h.toLowerCase();
            boolean none = head || status == 204 || status == 304;
            boolean closes = lower.contains("connection: close");
            String body = "";
            if (!none && lower.contains("transfer-encoding: chunked")) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                while (true) {
                    int n = Integer.parseInt(readLine(in).trim(), 16);
                    if (n == 0) { readLine(in); break; }
                    b.write(in.readNBytes(n));
                    readLine(in);
                }
                body = b.toString(StandardCharsets.ISO_8859_1);
            } else if (!none && lower.contains("content-length:")) {
                int at = lower.indexOf("content-length:");
                body = new String(in.readNBytes(Integer.parseInt(h.substring(at + 15, h.indexOf('\r', at)).trim())), StandardCharsets.ISO_8859_1);
            } else if (!none) {
                body = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
                closes = true;
            }
            if (closes) s.close();
            return new Response(status, h, body, closes);
        }

        /** Leave without waiting for an answer, the way a browser whose tab was closed does: the connection is reset, so the proxy's next write to it fails. */
        void leave() throws Exception { s.setSoLinger(true, 0); s.close(); }

        @Override public void close() throws Exception { s.close(); }
    }

    Browser browser() throws Exception { return new Browser(); }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') if (c != '\r') sb.append((char) c);
        return sb.toString();
    }

    private static String readHead(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) return sb.toString();
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** Wait until the history holds {@code n} exchanges, or five seconds. */
    boolean awaitLogged(int n) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (ctx.store().size() < n && System.currentTimeMillis() < end) Thread.sleep(10);
        return ctx.store().size() >= n;
    }

    @Override public void close() { server.stopAll(); osertsuite.core.HttpClient.defaultKeepAlive = keptBefore; }
}
