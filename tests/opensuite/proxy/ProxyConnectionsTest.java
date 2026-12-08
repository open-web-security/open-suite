package opensuite.proxy;

import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
    }

    private static void idle() throws Exception {
        Path caDir = Files.createTempDirectory("opensuite-conn-ca");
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
