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

/** How a proxied WebSocket ends when one side goes away. */
public final class WebSocketRelayCloseTest {

    public void run() {
        Harness.suite("websocket relay close");

        Harness.test("a server that drops its connection without a Close frame ends the relay towards the browser", () -> {
            // Interception is a global switch an earlier test may have left on; it would hold the server's message.
            boolean wasIntercepting = WebSocketConnection.intercepting;
            WebSocketConnection.intercepting = false;
            try { serverDropEndsRelay(); } catch (Exception e) { throw new RuntimeException(e); }
            finally { WebSocketConnection.intercepting = wasIntercepting; }
        });
    }

    private static void serverDropEndsRelay() throws Exception {
        // The upstream: accept the upgrade, send one message, then drop the TCP
        // connection without a Close frame, as a crashed or restarted server does.
        ServerSocket upstream = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread srv = new Thread(() -> {
            try (ServerSocket ss = upstream; Socket s = ss.accept()) {
                readUntilBlankLine(s.getInputStream());
                OutputStream o = s.getOutputStream();
                o.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: x\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                o.write(WebSocketFrame.encode(true, 1, "hi".getBytes(StandardCharsets.UTF_8), false));
                o.flush();
            } catch (Exception ignored) { }
        }, "ws-dropping-server");
        srv.setDaemon(true);
        srv.start();

        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        Path caDir = Files.createTempDirectory("ot-ws-close");
        SuiteContext ctx = new SuiteContext();
        ProxyServer server = new ProxyServer(ctx, caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        int before = WebSocketConnection.live().size();
        try (Socket c = new Socket(InetAddress.getLoopbackAddress(), port)) {
            c.setSoTimeout(5000);
            OutputStream out = c.getOutputStream();
            InputStream in = c.getInputStream();
            String host = "127.0.0.1:" + upstream.getLocalPort();
            out.write(("GET http://" + host + "/ws HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            Expect.isTrue(readUntilBlankLine(in).startsWith("HTTP/1.1 101"), "the upgrade is relayed");
            WebSocketFrame f = WebSocketFrame.read(in);
            Expect.equal(new String(f.payload, StandardCharsets.UTF_8), "hi", "the server's message arrives");
            // The server is gone: the browser must be told, by its connection
            // ending, rather than be left talking to a relay with nobody behind it.
            boolean ended;
            try { ended = in.read() < 0; }
            catch (SocketTimeoutException e) { ended = false; }
            catch (java.io.IOException e) { ended = true; }
            Expect.isTrue(ended, "the browser's connection ends within 5 s of the server dropping");
            long end = System.currentTimeMillis() + 3000;
            while (WebSocketConnection.live().size() > before && System.currentTimeMillis() < end) Thread.sleep(20);
            Expect.equal(WebSocketConnection.live().size(), before, "the connection is no longer listed as live");
        } finally {
            server.stopAll();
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
