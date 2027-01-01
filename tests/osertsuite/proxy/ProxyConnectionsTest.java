package osertsuite.proxy;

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
import java.util.ArrayList;
import java.util.List;

/**
 * Connections the client holds open without sending anything (a browser's
 * spare keep-alive sockets, idle tunnels) must not stop the proxy from
 * answering a new one. With a pool of 400 threads the 401st such connection
 * ran on the accept loop itself, and every connection after it waited.
 */
public final class ProxyConnectionsTest {

    /** More than the old pool held, plus its listen backlog of 100. */
    private static final int IDLE = 520;

    public void run() {
        Harness.suite("proxy connections");

        Harness.test("hundreds of idle connections do not keep a new request waiting", () -> {
            try { idle(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("at the cap a silent connection gives way to a new one, the longest silent first, and a busy one is left alone", () -> {
            try { atTheCap(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a client that speaks plainly inside a tunnel is served and recorded, on any port", () -> {
            try { plainInsideATunnel(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a half-sent head and a kept connection between requests give way too, the longer waiting first", () -> {
            try { halfAndKept(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    /**
     * A browser sends ws:// through a proxy as a CONNECT, then speaks plain HTTP inside the tunnel. The proxy took every tunnel
     * for TLS and answered the plain request with a TLS alert, so the page's socket closed at once and nothing was recorded.
     */
    private static void plainInsideATunnel() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-plain-ca");
        caDir.toFile().deleteOnExit();
        caDir.resolve("ca.p12").toFile().deleteOnExit();
        try (ServerSocket origin = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket c = origin.accept()) {
                    String head = readUntilBlankLine(c.getInputStream());
                    String body = head.startsWith("GET /chat HTTP/1.1") && head.contains("X-Probe: 1") ? "seen" : "wrong";
                    c.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body).getBytes(StandardCharsets.ISO_8859_1));
                    c.getOutputStream().flush();
                } catch (Exception ignored) {}
            });
            t.setDaemon(true);
            t.start();
            int port;
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
            SuiteContext ctx = new SuiteContext();
            String target = "127.0.0.1:" + origin.getLocalPort();
            ProxyServer server = new ProxyServer(ctx, caDir);
            server.listeners().get(0).port = port;
            server.startAll();
            try (Socket client = new Socket()) {
                client.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
                client.setSoTimeout(5000);
                OutputStream out = client.getOutputStream();
                out.write(("CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                Expect.isTrue(readUntilBlankLine(client.getInputStream()).startsWith("HTTP/1.1 200"), "the tunnel is open");
                out.write(("GET /chat HTTP/1.1\r\nHost: " + target + "\r\nX-Probe: 1\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                String head = readUntilBlankLine(client.getInputStream());
                Expect.isTrue(head.startsWith("HTTP/1.1 200"), "the plain request is answered, not met with a TLS alert: " + head.lines().findFirst().orElse(""));
                byte[] body = client.getInputStream().readNBytes(4);
                Expect.equal(new String(body, StandardCharsets.ISO_8859_1), "seen", "the server saw the request as the client sent it");
                boolean listed = false;
                for (int i = 0; i < 40 && !listed; i++) {
                    for (osertsuite.core.LogEntry e : ctx.store().all()) if (e.url().equals("http://" + target + "/chat")) listed = true;
                    if (!listed) Thread.sleep(50);
                }
                Expect.isTrue(listed, "the exchange is in the history, as plain HTTP to the tunnel's host and port");
            } finally {
                server.stopAll();
            }
        }
    }

    /**
     * At the cap on connections, one that has said nothing (or not yet a whole request) gives way to a new one, the one that has
     * waited longest first. Connections holding an exchange are left alone. Without it a process that opens the cap's worth of
     * silent sockets keeps every honest client out for as long as the proxy tolerates silence.
     */
    private static void atTheCap() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-cap-ca");
        caDir.toFile().deleteOnExit();
        caDir.resolve("ca.p12").toFile().deleteOnExit();
        int before = ProxyServer.maxConnections;
        ProxyServer.maxConnections = 4;
        try (ServerSocket echo = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket c = echo.accept()) {
                    InputStream in = c.getInputStream();
                    OutputStream out = c.getOutputStream();
                    byte[] buf = new byte[1024];
                    int n;
                    while ((n = in.read(buf)) >= 0) { out.write(buf, 0, n); out.flush(); }
                } catch (Exception ignored) {}
            });
            t.setDaemon(true);
            t.start();
            int port;
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
            SuiteContext ctx = new SuiteContext();
            String target = "127.0.0.1:" + echo.getLocalPort();
            TlsPassThrough.add(ctx.settings(), target);
            ProxyServer server = new ProxyServer(ctx, caDir);
            server.listeners().get(0).port = port;
            server.startAll();
            List<Socket> held = new ArrayList<>();
            try {
                java.net.InetSocketAddress at = new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port);
                // One connection is a tunnel in use: it has been answered, and is relaying.
                Socket busy = new Socket();
                held.add(busy);
                busy.connect(at, 5000);
                busy.setSoTimeout(5000);
                busy.getOutputStream().write(("CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                busy.getOutputStream().flush();
                Expect.isTrue(readUntilBlankLine(busy.getInputStream()).startsWith("HTTP/1.1 200"), "the tunnel is open");
                // Three that say nothing, the first the longest.
                Socket[] silent = new Socket[3];
                for (int i = 0; i < silent.length; i++) {
                    silent[i] = new Socket();
                    held.add(silent[i]);
                    silent[i].connect(at, 5000);
                    Thread.sleep(150);
                }
                Thread.sleep(300);   // the proxy has them all, and is at its cap of four
                try (Socket honest = new Socket()) {
                    honest.connect(at, 5000);
                    honest.setSoTimeout(5000);
                    honest.getOutputStream().write(("CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    honest.getOutputStream().flush();
                    String reply;
                    try { reply = readUntilBlankLine(honest.getInputStream()); }
                    catch (java.net.SocketTimeoutException e) { reply = "(no answer in 5 s)"; }
                    Expect.isTrue(reply.startsWith("HTTP/1.1 200") || reply.startsWith("HTTP/1.1 502"), "a new connection at the cap is answered: " + reply.lines().findFirst().orElse(""));
                }
                // The one that waited longest was the one that gave way; the others were not touched.
                silent[0].setSoTimeout(2000);
                Expect.equal(silent[0].getInputStream().read(), -1, "the silent connection that waited longest was closed");
                silent[2].setSoTimeout(300);
                boolean stillOpen;
                try { stillOpen = silent[2].getInputStream().read() != -1; } catch (java.net.SocketTimeoutException quiet) { stillOpen = true; }
                Expect.isTrue(stillOpen, "the newest silent connection was left open");
                // The tunnel in use was never a candidate: bytes still go through it.
                busy.getOutputStream().write("ping".getBytes(StandardCharsets.ISO_8859_1));
                busy.getOutputStream().flush();
                byte[] got = new byte[4];
                int n = 0;
                while (n < 4) { int r = busy.getInputStream().read(got, n, 4 - n); if (r < 0) break; n += r; }
                Expect.equal(new String(got, 0, n, StandardCharsets.ISO_8859_1), "ping", "a connection in the middle of an exchange is not evicted");
            } finally {
                for (Socket s : held) try { s.close(); } catch (Exception ignored) {}
                server.stopAll();
                ctx.settings().remove(TlsPassThrough.LIST_KEY);
                ProxyServer.maxConnections = before;
            }
        }
    }

    /** A request head half sent, and a kept connection between two requests, are waiting too: both give way, the longer first. */
    private static void halfAndKept() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-cap2-ca");
        caDir.toFile().deleteOnExit();
        caDir.resolve("ca.p12").toFile().deleteOnExit();
        int before = ProxyServer.maxConnections;
        ProxyServer.maxConnections = 2;
        com.sun.net.httpserver.HttpServer web = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        web.createContext("/", x -> { byte[] b = "hi".getBytes(StandardCharsets.ISO_8859_1); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
        web.start();
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
        SuiteContext ctx = new SuiteContext();
        ProxyServer server = new ProxyServer(ctx, caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        List<Socket> held = new ArrayList<>();
        try {
            java.net.InetSocketAddress at = new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port);
            String site = "127.0.0.1:" + web.getAddress().getPort();
            Socket half = new Socket(); held.add(half); half.connect(at, 5000);
            half.getOutputStream().write(("GET http://" + site + "/ HTTP/1.1\r\nHost: " + site + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            half.getOutputStream().flush();
            Thread.sleep(200);
            Socket kept = new Socket(); held.add(kept); kept.connect(at, 5000); kept.setSoTimeout(5000);
            kept.getOutputStream().write(("GET http://" + site + "/ HTTP/1.1\r\nHost: " + site + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            kept.getOutputStream().flush();
            byte[] buf = new byte[4096];
            int got = kept.getInputStream().read(buf);
            Expect.isTrue(new String(buf, 0, Math.max(got, 0), StandardCharsets.ISO_8859_1).startsWith("HTTP/1.1 200"), "the kept connection has been answered");
            Thread.sleep(300);   // it now waits for a second request; the proxy is at its cap of two
            for (int round = 0; round < 2; round++) {
                // Each new connection is answered and stays open and quiet, so it fills the place it was given.
                {
                    Socket honest = new Socket();
                    held.add(honest);
                    honest.connect(at, 5000);
                    honest.setSoTimeout(5000);
                    honest.getOutputStream().write(("GET http://" + site + "/ HTTP/1.1\r\nHost: " + site + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    honest.getOutputStream().flush();
                    int n;
                    try { n = honest.getInputStream().read(buf); } catch (java.net.SocketTimeoutException e) { n = -2; }
                    Expect.isTrue(n > 0 && new String(buf, 0, n, StandardCharsets.ISO_8859_1).startsWith("HTTP/1.1 200"), "a new connection at the cap is answered, round " + round);
                    Thread.sleep(200);
                }
                if (round == 0) {
                    half.setSoTimeout(2000);
                    Expect.equal(half.getInputStream().read(), -1, "the half-sent head, which waited longest, was closed first");
                    kept.setSoTimeout(300);
                    boolean open;
                    try { open = kept.getInputStream().read() != -1; } catch (java.net.SocketTimeoutException quiet) { open = true; }
                    Expect.isTrue(open, "the kept connection was left open");
                }
            }
            kept.setSoTimeout(2000);
            Expect.equal(kept.getInputStream().read(), -1, "then the kept connection, idle between requests, was closed");
        } finally {
            for (Socket s : held) try { s.close(); } catch (Exception ignored) {}
            server.stopAll();
            web.stop(0);
            ProxyServer.maxConnections = before;
        }
    }

    private static void idle() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-conn-ca");
        caDir.toFile().deleteOnExit();
        caDir.resolve("ca.p12").toFile().deleteOnExit();
        try (ServerSocket echo = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket c = echo.accept()) {
                    InputStream in = c.getInputStream();
                    OutputStream out = c.getOutputStream();
                    byte[] buf = new byte[1024];
                    int n;
                    while ((n = in.read(buf)) >= 0) { out.write(buf, 0, n); out.flush(); }
                } catch (Exception ignored) {}
            });
            t.setDaemon(true);
            t.start();

            int port;
            try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                port = probe.getLocalPort();
            }
            SuiteContext ctx = new SuiteContext();
            String target = "127.0.0.1:" + echo.getLocalPort();
            TlsPassThrough.add(ctx.settings(), target);
            ProxyServer server = new ProxyServer(ctx, caDir);
            ProxyListener l = server.listeners().get(0);
            l.port = port;
            server.startAll();
            List<Socket> held = new ArrayList<>();
            try {
                for (int i = 0; i < IDLE; i++) {
                    Socket s = new Socket();
                    held.add(s);
                    try { s.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000); }
                    catch (java.io.IOException e) {
                        Expect.isTrue(false, "the proxy stopped taking connections after " + i + ": " + e.getMessage());
                    }
                }
                try (Socket c = new Socket()) {
                    c.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
                    c.setSoTimeout(5000);
                    OutputStream out = c.getOutputStream();
                    InputStream in = c.getInputStream();
                    out.write(("CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    String reply;
                    try { reply = readUntilBlankLine(in); }
                    catch (java.net.SocketTimeoutException e) { reply = "(no answer in 5 s)"; }
                    Expect.isTrue(reply.startsWith("HTTP/1.1 200"), "the new connection is answered: " + reply.lines().findFirst().orElse(""));
                }
            } finally {
                for (Socket s : held) try { s.close(); } catch (Exception ignored) {}
                server.stopAll();
                ctx.settings().remove(TlsPassThrough.LIST_KEY);
            }
        }
    }

    private static String readUntilBlankLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) break;
        }
        return sb.toString();
    }
}
