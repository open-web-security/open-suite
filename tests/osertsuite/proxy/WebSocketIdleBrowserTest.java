package osertsuite.proxy;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A proxied WebSocket whose browser only listens (a feed, a ticker, notifications) is still live
 * however long the browser stays quiet: the relay must not hold the browser's side to the 120 s
 * read timeout the proxy gives an HTTP connection, or the feed is cut after two minutes.
 *
 * Set -Dosertsuite.test.wsIdleSlow=true to also wait out the 120 s and watch a frame sent after it.
 */
public final class WebSocketIdleBrowserTest {

    public void run() {
        Harness.suite("websocket relay idle browser");

        Harness.test("a relayed WebSocket has no read timeout on the browser's side", () -> {
            boolean wasIntercepting = WebSocketConnection.intercepting;
            WebSocketConnection.intercepting = false;
            try { idleBrowser(Boolean.getBoolean("osertsuite.test.wsIdleSlow")); }
            catch (Exception e) { throw new RuntimeException(e); }
            finally { WebSocketConnection.intercepting = wasIntercepting; }
        });
    }

    private static void idleBrowser(boolean slow) throws Exception {
        long pushAfter = slow ? 125_000 : 0;
        // The upstream: accept the upgrade, then push one message, at once or after the proxy's timeout.
        ServerSocket upstream = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread srv = new Thread(() -> {
            try (ServerSocket ss = upstream; Socket s = ss.accept()) {
                readUntilBlankLine(s.getInputStream());
                OutputStream o = s.getOutputStream();
                o.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: x\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                o.flush();
                Thread.sleep(pushAfter);
                o.write(WebSocketFrame.encode(true, 1, "tick".getBytes(StandardCharsets.UTF_8), false));
                o.flush();
                Thread.sleep(10_000);
            } catch (Exception ignored) { }
        }, "ws-feed-server");
        srv.setDaemon(true);
        srv.start();

        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        Path caDir = Files.createTempDirectory("ot-ws-idle");
        ProxyServer server = new ProxyServer(new SuiteContext(), caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        int before = WebSocketConnection.live().size();
        try (Socket c = new Socket(InetAddress.getLoopbackAddress(), port)) {
            c.setSoTimeout((int) pushAfter + 10_000);
            OutputStream out = c.getOutputStream();
            InputStream in = c.getInputStream();
            String host = "127.0.0.1:" + upstream.getLocalPort();
            out.write(("GET http://" + host + "/feed HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            Expect.isTrue(readUntilBlankLine(in).startsWith("HTTP/1.1 101"), "the upgrade is relayed");

            if (slow) {
                // The browser says nothing; the server pushes after 125 s.
                WebSocketFrame f;
                try { f = WebSocketFrame.read(in); } catch (java.io.IOException e) { f = null; }
                Expect.isTrue(f != null, "the server's message, pushed after 125 s of browser silence, arrives");
                return;
            }

            long end = System.currentTimeMillis() + 3000;
            while (WebSocketConnection.live().size() <= before && System.currentTimeMillis() < end) Thread.sleep(20);
            Expect.isTrue(WebSocketConnection.live().size() > before, "the relay is live");
            WebSocketConnection relay = WebSocketConnection.live().get(WebSocketConnection.live().size() - 1);
            Field f = WebSocketConnection.class.getDeclaredField("clientSide");
            f.setAccessible(true);
            Socket browserSide = (Socket) f.get(relay);
            Expect.equal(browserSide.getSoTimeout(), 0,
                    "the browser's side of a live WebSocket has no read timeout (ms)");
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
