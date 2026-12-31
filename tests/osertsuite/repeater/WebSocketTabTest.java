package osertsuite.repeater;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.ProjectObjectFilter;
import osertsuite.core.SuiteContext;
import osertsuite.core.WebSocketMessage;
import osertsuite.proxy.WebSocketConnection;
import osertsuite.proxy.WebSocketFrame;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.MessageEditor;

import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** The WebSocket tab: URL parsing, the handshake, the frame history and project state. */
public final class WebSocketTabTest {

    private interface OnEdt { void run() throws Exception; }

    private static void onEdt(OnEdt action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { action.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static boolean onEdt(BooleanSupplier check) {
        boolean[] out = new boolean[1];
        try {
            SwingUtilities.invokeAndWait(() -> out[0] = check.getAsBoolean());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return out[0];
    }

    private static void waitUntil(BooleanSupplier condition, long timeoutMs, String what) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (onEdt(condition)) return;
            try { Thread.sleep(10); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new IllegalStateException("timed out waiting for " + what);
    }

    private static <T extends Component> T find(Container root, Class<T> type) {
        for (Component c : root.getComponents()) {
            if (type.isInstance(c)) return type.cast(c);
            if (c instanceof Container inner) {
                T found = find(inner, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** The History table: the editors' Inspectors hold tables of their own. */
    private static JTable historyTable(Container root) {
        for (Component c : root.getComponents()) {
            if (c instanceof JTable t && t.getColumnCount() > 0 && "Message".equals(t.getColumnName(0))) return t;
            if (c instanceof Container inner) {
                JTable found = historyTable(inner);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static JTabbedPane tabsOf(RepeaterTool tool) {
        try {
            java.lang.reflect.Field f = RepeaterTool.class.getDeclaredField("tabs");
            f.setAccessible(true);
            return (JTabbedPane) f.get(tool);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static WebSocketTab webSocketOf(RepeaterTool tool) {
        JTabbedPane tabs = tabsOf(tool);
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof WebSocketTab ws) return ws;
        }
        return null;
    }

    private static String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int match = 0;
        byte[] end = "\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        while (head.size() < 65_536) {
            int b = in.read();
            if (b < 0) throw new IllegalStateException("server saw the connection close");
            head.write(b);
            if (b == end[match]) {
                match++;
                if (match == end.length) return head.toString(StandardCharsets.ISO_8859_1);
            } else {
                match = b == '\r' ? 1 : 0;
            }
        }
        throw new IllegalStateException("handshake request too large");
    }

    /** A local server that completes one handshake, says hello, and echoes data frames. */
    private static ServerSocket echoServer(AtomicReference<Throwable> failure) throws Exception {
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (ServerSocket ss = server; Socket s = ss.accept()) {
                s.setSoTimeout(8_000);
                InputStream in = new BufferedInputStream(s.getInputStream());
                OutputStream out = new BufferedOutputStream(s.getOutputStream());
                String head = readHead(in);
                String key = "";
                for (String line : head.split("\r\n")) {
                    if (line.toLowerCase().startsWith("sec-websocket-key:")) {
                        key = line.substring("sec-websocket-key:".length()).trim();
                    }
                }
                String reply = "HTTP/1.1 101 Switching Protocols\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + WebSocketTab.accept(key) + "\r\n\r\n";
                out.write(reply.getBytes(StandardCharsets.US_ASCII));
                out.write(WebSocketFrame.encode(true, 0x1, Bytes.bytes("hello"), false));
                out.flush();
                WebSocketFrame f;
                while ((f = WebSocketFrame.read(in)) != null) {
                    if (f.opcode == 0x8) {
                        out.write(WebSocketFrame.encode(true, 0x8, f.payload, false));
                        out.flush();
                        break;
                    }
                    if (f.opcode == 0x1 || f.opcode == 0x2) {
                        out.write(WebSocketFrame.encode(true, f.opcode, f.payload, false));
                        out.flush();
                    }
                }
            } catch (Exception e) {
                failure.set(e);
            }
        }, "ws-test-server");
        t.setDaemon(true);
        t.start();
        return server;
    }

    /** Wait until the named thread has sat in a frame write for a whole second. */
    private static void waitUntilStuckWriting(String name) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        int still = 0;
        while (System.currentTimeMillis() < deadline && still < 5) {
            boolean writing = false;
            for (java.util.Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
                if (!e.getKey().getName().equals(name)) continue;
                for (StackTraceElement el : e.getValue()) if (el.getMethodName().equals("writeFrame")) writing = true;
            }
            still = writing ? still + 1 : 0;
            Thread.sleep(200);
        }
        if (still < 5) throw new IllegalStateException(name + " never blocked writing");
    }

    public void run() {
        Harness.suite("repeater WebSocket tab");

        Harness.test("a ws:// or wss:// URL is required", () -> {
            Expect.notNull(WebSocketTab.webSocketUri("ws://example.test/socket"), "plain WebSocket");
            Expect.notNull(WebSocketTab.webSocketUri("wss://example.test:8443/socket"), "secure WebSocket");
            Expect.isNull(WebSocketTab.webSocketUri("http://example.test/"), "an HTTP URL");
            Expect.isNull(WebSocketTab.webSocketUri("not a URL"), "unparseable text");
        });

        Harness.test("the accept value follows RFC 6455", () -> {
            Expect.equal(WebSocketTab.accept("dGhlIHNhbXBsZSBub25jZQ=="),
                    "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", "the RFC's example handshake");
        });

        Harness.test("the handshake, the history and the editor work over a local socket", () -> {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            ServerSocket server = null;
            WebSocketTab[] tab = new WebSocketTab[1];
            try {
                server = echoServer(failure);
                int port = server.getLocalPort();
                onEdt(() -> tab[0] = new WebSocketTab(
                        new SuiteContext(), "ws://127.0.0.1:" + port + "/echo"));

                Thread connector = new Thread(tab[0]::connectNow, "ws-test-connect");
                connector.setDaemon(true);
                connector.start();
                waitUntil(tab[0]::connected, 8_000, "the connection");
                waitUntil(() -> tab[0].history().size() >= 1, 8_000, "the server's frame");

                List<WebSocketTab.FrameState> frames = tab[0].history();
                Expect.equal(frames.get(0).direction, "←", "the server's frame is received");
                Expect.equal(frames.get(0).opcode, 0x1, "it is a text frame");
                Expect.equal(new String(frames.get(0).payload, StandardCharsets.UTF_8), "hello", "its payload");

                // Choosing the row and "Edit and resend" put the frame in the message editor.
                JTable table = historyTable(tab[0]);
                Expect.notNull(table, "the history table is in the tab");
                onEdt(() -> table.setRowSelectionInterval(0, 0));
                onEdt(tab[0]::editAndResend);
                MessageEditor editor = find(tab[0], MessageEditor.class);
                Expect.notNull(editor, "the message editor is in the tab");
                Expect.equal(new String(editor.bytes(), StandardCharsets.UTF_8), "hello",
                        "the chosen frame is in the editor");

                // Sending the editor's bytes reaches the server and comes back into the history.
                onEdt(tab[0]::sendComposed);
                waitUntil(() -> tab[0].history().size() >= 3, 8_000, "the echoed frame");
                frames = tab[0].history();
                Expect.equal(frames.get(1).direction, "→", "the sent frame is recorded");
                Expect.equal(new String(frames.get(1).payload, StandardCharsets.UTF_8), "hello", "what was sent");
                Expect.equal(frames.get(2).direction, "←", "the echo is recorded");
                Expect.equal(new String(frames.get(2).payload, StandardCharsets.UTF_8), "hello", "what came back");

                // Text frames are UTF-8, not the editor's default ISO-8859-1.
                onEdt(() -> editor.setMessage(
                        new osertsuite.core.HttpService("127.0.0.1", port, false),
                        new osertsuite.core.HttpMessage("héllo".getBytes(StandardCharsets.UTF_8))));
                onEdt(tab[0]::sendComposed);
                waitUntil(() -> tab[0].history().size() >= 5, 8_000, "the Unicode echo");
                frames = tab[0].history();
                Expect.equal(new String(frames.get(3).payload, StandardCharsets.UTF_8), "héllo", "UTF-8 is sent");
                Expect.equal(new String(frames.get(4).payload, StandardCharsets.UTF_8), "héllo", "UTF-8 comes back");

                onEdt(tab[0]::disconnect);
                Expect.isFalse(tab[0].connected(), "the tab is disconnected");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                if (server != null) {
                    try { server.close(); } catch (Exception ignored) { }
                }
            }
            if (failure.get() != null) throw new RuntimeException(failure.get());
        });

        Harness.test("a server that stops reading cannot freeze the event thread on Send or Disconnect", () -> {
            AtomicReference<Socket> accepted = new AtomicReference<>();
            ServerSocket server = null;
            WebSocketTab[] tab = new WebSocketTab[1];
            try {
                server = new ServerSocket();
                server.setReceiveBufferSize(4096);
                server.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 1);
                ServerSocket ss = server;
                // The server completes the handshake, then sends pings without
                // ever reading again: the tab's pongs fill the socket's buffers.
                Thread t = new Thread(() -> {
                    try (Socket s = ss.accept()) {
                        accepted.set(s);
                        InputStream in = new BufferedInputStream(s.getInputStream());
                        OutputStream out = new BufferedOutputStream(s.getOutputStream());
                        String key = "";
                        for (String line : readHead(in).split("\r\n")) {
                            if (line.toLowerCase().startsWith("sec-websocket-key:")) key = line.substring(18).trim();
                        }
                        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                                + "Sec-WebSocket-Accept: " + WebSocketTab.accept(key) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        byte[] ping = WebSocketFrame.encode(true, 0x9, new byte[125], false);
                        while (true) { out.write(ping); out.flush(); }
                    } catch (Exception ignored) { }
                }, "ws-test-unread-server");
                t.setDaemon(true);
                t.start();
                int port = server.getLocalPort();
                onEdt(() -> tab[0] = new WebSocketTab(new SuiteContext(), "ws://127.0.0.1:" + port + "/flood"));
                Thread connector = new Thread(tab[0]::connectNow, "ws-test-connect");
                connector.setDaemon(true);
                connector.start();
                waitUntil(tab[0]::connected, 8_000, "the connection");
                waitUntilStuckWriting("ws-reader");   // the pongs have filled both buffers

                java.util.concurrent.CountDownLatch sent = new java.util.concurrent.CountDownLatch(1);
                SwingUtilities.invokeLater(() -> { tab[0].send(0x1, Bytes.bytes("hello")); sent.countDown(); });
                Expect.isTrue(sent.await(3, java.util.concurrent.TimeUnit.SECONDS), "Send returns to the event thread");

                java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
                SwingUtilities.invokeLater(() -> { tab[0].disconnect(); closed.countDown(); });
                Expect.isTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS), "Disconnect returns to the event thread");
                Expect.isFalse(onEdt(tab[0]::connected), "the tab is disconnected");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                // Closing the server's end lets a write blocked on it fail, so a frozen event thread recovers for the tests after.
                Socket s = accepted.get();
                if (s != null) try { s.close(); } catch (Exception ignored) { }
                if (server != null) try { server.close(); } catch (Exception ignored) { }
                onEdt(() -> { });
            }
        });

        Harness.test("send to repeater loads the frame into a new WebSocket tab", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            SuiteContext ctx = new SuiteContext();
            WebSocketConnection conn = null;
            try {
                onEdt(() -> {
                    tool[0] = new RepeaterTool();
                    tool[0].init(ctx);
                    tool[0].tabs();
                });
                conn = new WebSocketConnection(ctx, new HttpService("127.0.0.1", 80, false),
                        new ByteArrayOutputStream(), new ByteArrayOutputStream(), List.of());
                conn.setHandshakeRequest(new HttpMessage(Bytes.bytes(
                        "GET /ws HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                                + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n")));
                WebSocketMessage frame = new WebSocketMessage(conn.id, "127.0.0.1",
                        WebSocketMessage.Direction.C2S, WebSocketMessage.Op.TEXT, Bytes.bytes("hello"), false);
                ctx.sendFrame("repeater", frame, conn);
                waitUntil(() -> webSocketOf(tool[0]) != null, 8_000, "the WebSocket tab");
                WebSocketTab ws = webSocketOf(tool[0]);
                Expect.notNull(ws, "the send to repeater opened a WebSocket tab");
                Expect.isTrue(ws.connected(), "the tab attached to the live connection");
                MessageEditor editor = find(ws, MessageEditor.class);
                Expect.notNull(editor, "the message editor is in the tab");
                Expect.equal(new String(editor.bytes(), StandardCharsets.UTF_8), "hello",
                        "the sent frame is loaded into the editor");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        Harness.test("send to repeater opens a WebSocket tab even when no connection is live", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            SuiteContext ctx = new SuiteContext();
            WebSocketMessage frame = new WebSocketMessage(0, "127.0.0.1",
                    WebSocketMessage.Direction.C2S, WebSocketMessage.Op.TEXT, Bytes.bytes("hello"), false);
            try {
                onEdt(() -> {
                    tool[0] = new RepeaterTool();
                    tool[0].init(ctx);
                    tool[0].tabs();
                });
                ctx.sendFrame("repeater", frame, null);
                waitUntil(() -> webSocketOf(tool[0]) != null, 8_000, "the WebSocket tab");
                WebSocketTab ws = webSocketOf(tool[0]);
                Expect.notNull(ws, "the send to repeater opened a WebSocket tab without a live connection");
                MessageEditor editor = find(ws, MessageEditor.class);
                Expect.notNull(editor, "the message editor is in the tab");
                Expect.equal(new String(editor.bytes(), StandardCharsets.UTF_8), "hello",
                        "the sent frame is loaded into the editor");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        Harness.test("folding a group does not close the WebSocket", () -> {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            ServerSocket server = null;
            RepeaterTool[] tool = new RepeaterTool[1];
            WebSocketTab[] tab = new WebSocketTab[1];
            RepeaterTool.TabGroup[] group = new RepeaterTool.TabGroup[1];
            try {
                server = echoServer(failure);
                int port = server.getLocalPort();
                onEdt(() -> {
                    tool[0] = new RepeaterTool();
                    tool[0].init(new SuiteContext());
                    tool[0].tabs();
                    tool[0].newWebSocketTab("ws://127.0.0.1:" + port + "/echo");
                    tab[0] = webSocketOf(tool[0]);
                    group[0] = tool[0].createGroup("Chat", java.awt.Color.BLUE, List.of(tab[0]));
                });

                Thread connector = new Thread(tab[0]::connectNow, "ws-test-fold");
                connector.setDaemon(true);
                connector.start();
                waitUntil(tab[0]::connected, 8_000, "the connection");

                onEdt(() -> tool[0].setGroupCollapsed(group[0], true));
                Expect.isTrue(tab[0].connected(), "the socket survives folding the group");
                onEdt(() -> tool[0].setGroupCollapsed(group[0], false));
                Expect.isTrue(tab[0].connected(), "the socket survives unfolding the group");
                Expect.equal(tabsOf(tool[0]).indexOfComponent(tab[0]) >= 0, true,
                        "the tab is back in the strip");

                onEdt(tab[0]::disconnect);
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                if (server != null) {
                    try { server.close(); } catch (Exception ignored) { }
                }
            }
            if (failure.get() != null) throw new RuntimeException(failure.get());
        });

        Harness.test("sending on an attached relay whose server stopped reading does not freeze the window", () -> {
            // A server that accepts and never reads: once the socket buffers
            // fill, the relay's own pump sits in write() holding the stream's
            // lock, and anything else that writes there waits behind it.
            ServerSocket server = null;
            Socket upstream = null;
            Socket accepted = null;
            RepeaterTool[] tool = new RepeaterTool[1];
            WebSocketTab[] tab = new WebSocketTab[1];
            // Interception is a global switch an earlier test may have left on; a held frame never reaches write().
            boolean wasIntercepting = WebSocketConnection.intercepting;
            WebSocketConnection.intercepting = false;
            try {
                server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                upstream = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
                accepted = server.accept();
                SuiteContext ctx = new SuiteContext();
                WebSocketConnection conn = new WebSocketConnection(ctx, new HttpService("127.0.0.1", 80, false),
                        new ByteArrayOutputStream(), upstream.getOutputStream(), List.of());
                ByteArrayOutputStream fromBrowser = new ByteArrayOutputStream();
                byte[] chunk = new byte[64 * 1024];
                for (int i = 0; i < 256; i++) fromBrowser.write(WebSocketFrame.encode(true, 2, chunk, true));
                InputStream browserIn = new java.io.ByteArrayInputStream(fromBrowser.toByteArray());
                InputStream serverIn = upstream.getInputStream();
                Thread pump = new Thread(() -> conn.run(browserIn, serverIn), "ws-test-stuck-relay");
                pump.setDaemon(true);
                pump.start();
                long deadline = System.currentTimeMillis() + 8_000;
                while (!java.util.Arrays.toString(pump.getStackTrace()).contains("Write")) {
                    if (System.currentTimeMillis() > deadline) throw new IllegalStateException("the relay never blocked writing");
                    Thread.sleep(20);
                }
                Thread.sleep(200); // still there: the buffers are full
                Expect.isTrue(java.util.Arrays.toString(pump.getStackTrace()).contains("Write"),
                        "the relay is stuck writing to the server");

                onEdt(() -> {
                    tool[0] = new RepeaterTool();
                    tool[0].init(ctx);
                    tool[0].tabs();
                    tool[0].newWebSocketTab("ws://127.0.0.1/");
                    tab[0] = webSocketOf(tool[0]);
                    tab[0].attachLive(conn);
                });
                java.util.concurrent.CountDownLatch sent = new java.util.concurrent.CountDownLatch(1);
                SwingUtilities.invokeLater(() -> {
                    try { tab[0].sendComposed(); } finally { sent.countDown(); }
                });
                Expect.isTrue(sent.await(3, java.util.concurrent.TimeUnit.SECONDS),
                        "Send returns to the event thread while the server is not reading");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                WebSocketConnection.intercepting = wasIntercepting;
                for (java.io.Closeable c : new java.io.Closeable[]{accepted, upstream, server}) {
                    if (c != null) try { c.close(); } catch (Exception ignored) { }
                }
            }
        });

        Harness.test("a project keeps a WebSocket tab's URL, history and group", () -> {
            RepeaterTool[] first = new RepeaterTool[1];
            RepeaterTool[] second = new RepeaterTool[1];
            java.io.Serializable[] saved = new java.io.Serializable[1];
            onEdt(() -> {
                first[0] = new RepeaterTool();
                first[0].init(new SuiteContext());
                first[0].tabs();
                first[0].newWebSocketTab("wss://example.test/socket");
                WebSocketTab ws = webSocketOf(first[0]);
                Expect.notNull(ws, "the WebSocket tab was made");
                ws.setHistory(List.of(
                        new WebSocketTab.FrameState("←", 0x1, 1_700_000_000_000L, Bytes.bytes("one")),
                        new WebSocketTab.FrameState("→", 0x1, 1_700_000_001_000L, Bytes.bytes("two"))));
                first[0].createGroup("Chat", java.awt.Color.RED, List.of(ws));
                saved[0] = ProjectObjectFilter.copyForSnapshot(first[0].saveState());
            });

            onEdt(() -> {
                second[0] = new RepeaterTool();
                second[0].init(new SuiteContext());
                second[0].tabs();
                second[0].restoreState(saved[0]);
            });

            WebSocketTab restored = webSocketOf(second[0]);
            Expect.notNull(restored, "the WebSocket tab came back");
            Expect.equal(restored.url(), "wss://example.test/socket", "the URL is kept");
            List<WebSocketTab.FrameState> frames = restored.history();
            Expect.equal(frames.size(), 2, "both frames came back");
            Expect.equal(new String(frames.get(0).payload, StandardCharsets.UTF_8), "one", "the first payload");
            Expect.equal(new String(frames.get(1).payload, StandardCharsets.UTF_8), "two", "the second payload");
            Expect.equal(second[0].groups().size(), 1, "the group came back");
            Expect.equal(second[0].groups().get(0).members.contains(restored), true,
                    "the WebSocket tab is still in its group");
        });
    }
}
