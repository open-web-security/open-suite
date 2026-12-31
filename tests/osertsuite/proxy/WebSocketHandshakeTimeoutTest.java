package osertsuite.proxy;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * An upstream that accepts a WebSocket upgrade and then says nothing must
 * not hold the relay (and one of the proxy's connection permits) forever:
 * the handshake read carries a timeout, lifted only once upgraded.
 */
public final class WebSocketHandshakeTimeoutTest {

    public void run() {
        Harness.suite("websocket handshake timeout");

        Harness.test("a silent upstream ends the browser's connection instead of hanging the relay", () -> {
            try { silentUpstream(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void silentUpstream() throws Exception {
        ServerSocket upstream = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread srv = new Thread(() -> {
            try (ServerSocket ss = upstream; Socket s = ss.accept()) {
                readUntilBlankLine(s.getInputStream());
                // Say nothing, and hold the socket open: the proxy is waiting
                // for a 101 head that never comes.
                Thread.sleep(60000);
            } catch (Exception ignored) { }
        }, "ws-silent-server");
        srv.setDaemon(true);
        srv.start();

        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        Path caDir = Files.createTempDirectory("ot-ws-silent");
        SuiteContext ctx = new SuiteContext();
        ProxyServer server = new ProxyServer(ctx, caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        try (Socket c = new Socket(InetAddress.getLoopbackAddress(), port)) {
            // Longer than the handshake timeout the proxy is expected to apply.
            c.setSoTimeout(30000);
            OutputStream out = c.getOutputStream();
            InputStream in = c.getInputStream();
            String host = "127.0.0.1:" + upstream.getLocalPort();
            out.write(("GET http://" + host + "/ws HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            boolean ended;
            try { ended = in.read() < 0; }
            catch (SocketTimeoutException e) { ended = false; }
            catch (java.io.IOException e) { ended = true; }
            Expect.isTrue(ended, "the browser's connection ends when the upstream never answers the upgrade");
        } finally {
            server.stopAll();
            upstream.close();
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
