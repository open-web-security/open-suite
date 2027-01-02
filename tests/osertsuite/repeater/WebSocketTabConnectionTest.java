package osertsuite.repeater;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.proxy.WebSocketConnection;
import osertsuite.proxy.WebSocketFrame;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;
import osertsuite.ui.SmallSwitch;

import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.JPopupMenu;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.Container;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

/** A WebSocket tab's connections, one after another and at odd moments, and its history as it grows, is searched and is used. */
public final class WebSocketTabConnectionTest {

    /**
     * A server for WebSockets. What it does depends on the path: /echo sends back what it gets, /held answers the handshake
     * only once it is let go, /silent never does, /deaf reads nothing after it, and /small says that a message is too big
     * as it begins to come, and takes no more of it.
     */
    private static final class Server implements AutoCloseable {
        final List<String> heads = new CopyOnWriteArrayList<>();
        final Map<String, Socket> open = new ConcurrentHashMap<>();   // by path and number
        final CountDownLatch letGo = new CountDownLatch(1);
        private final ServerSocket socket;
        private final List<Socket> all = new CopyOnWriteArrayList<>();

        private final boolean tls;

        Server() throws java.io.IOException { this(null); }

        /** One over TLS, or without. */
        Server(javax.net.ssl.SSLContext tls) throws java.io.IOException {
            this.tls = tls != null;
            InetAddress here = InetAddress.getLoopbackAddress();
            socket = tls == null ? new ServerSocket(0, 50, here) : tls.getServerSocketFactory().createServerSocket(0, 50, here);
            Thread t = new Thread(() -> {
                while (true) {
                    try { Socket s = socket.accept(); all.add(s); Thread one = new Thread(() -> serve(s), "ws-test-connection"); one.setDaemon(true); one.start(); }
                    catch (java.io.IOException closed) { return; }
                }
            }, "ws-test-server");
            t.setDaemon(true);
            t.start();
        }

        int port() { return socket.getLocalPort(); }
        String at(String path) { return (tls ? "wss" : "ws") + "://127.0.0.1:" + port() + path; }
        long open(String path) { return open.keySet().stream().filter(k -> k.startsWith(path + " ")).count(); }

        private void serve(Socket s) {
            String me = null;
            try (s) {
                InputStream in = new BufferedInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                ByteArrayOutputStream read = new ByteArrayOutputStream();
                while (!read.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) { int b = in.read(); if (b < 0) return; read.write(b); }
                String head = read.toString(StandardCharsets.ISO_8859_1), path = head.split(" ")[1];
                heads.add(head);
                me = path + " " + heads.size();
                open.put(me, s);
                if (path.equals("/silent")) { in.read(); return; }
                if (path.equals("/held")) letGo.await();
                out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                        + WebSocketTab.accept(header(head, "Sec-WebSocket-Key")) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                if (path.equals("/deaf")) { letGo.await(); return; }
                if (path.equals("/small")) {
                    in.readNBytes(1000);
                    byte[] why = "\003\361too big".getBytes(StandardCharsets.ISO_8859_1);
                    out.write(WebSocketFrame.encode(true, 0x8, why, false));
                    Thread.sleep(500);   // it has been read by then, and the rest of the message still waits to be written
                    s.setSoLinger(true, 0);
                    return;
                }
                for (WebSocketFrame f; (f = WebSocketFrame.read(in)) != null; ) {
                    out.write(WebSocketFrame.encode(true, f.opcode, f.payload, false));
                    if (f.opcode == 0x8) return;
                }
            } catch (Exception gone) { }
            finally { if (me != null) open.remove(me); }
        }

        @Override public void close() throws java.io.IOException { letGo.countDown(); socket.close(); for (Socket s : all) s.close(); }
    }

    private static String header(String head, String name) {
        for (String line : head.split("\r\n")) if (line.regionMatches(true, 0, name + ":", 0, name.length() + 1)) return line.substring(name.length() + 1).trim();
        return null;
    }

    private interface Visit { void to(WebSocketTab tab, Server server, SuiteContext ctx) throws Exception; }

    private static void tab(Visit visit) {
        SuiteContext ctx = new SuiteContext();
        WebSocketTab tab = Screen.onEdt(() -> new WebSocketTab(ctx, ""));
        JFrame window = Screen.onEdt(() -> {
            JFrame w = new JFrame();
            w.setContentPane(tab);
            w.setSize(1000, 600);
            w.setVisible(true);
            return w;
        });
        try (Server server = new Server()) { visit.to(tab, server, ctx); }
        catch (Exception e) { throw new RuntimeException(e); }
        finally { Screen.onEdt(() -> { window.dispose(); return null; }); }
    }

    /** Connect the tab to an address by way of the pencil: Select WebSocket, New WebSocket. */
    private static void connect(WebSocketTab tab, String url, Consumer<Container> also) {
        Screen.inDialog("Select WebSocket", (Runnable) () -> ((AbstractButton) Screen.tipped(tab, "Select WebSocket")).doClick(0), select ->
            Screen.inDialog(select, "New WebSocket", form -> {
                Screen.onEdt(() -> { Screen.first(form, JTextField.class).setText(url); return null; });
                also.accept(form);
                Screen.press(form, "Connect");
            }));
    }

    private static void connected(WebSocketTab tab, String url) {
        connect(tab, url, form -> { });
        Screen.await("the connection to " + url, () -> tab.url().equals(url) && tab.connected());
    }

    private static SmallSwitch toggle(WebSocketTab tab) { return Screen.first(tab, SmallSwitch.class); }
    private static void flip(WebSocketTab tab) { Screen.onEdt(() -> { toggle(tab).getActionMap().get("flip").actionPerformed(null); return null; }); }

    private static JTable history(WebSocketTab tab) {
        return Screen.onEdt(() -> Screen.all(tab, JTable.class).stream().filter(t -> t.getColumnCount() > 0 && "Message".equals(t.getColumnName(0))).findFirst().orElseThrow());
    }

    private static List<String> shown(WebSocketTab tab) {
        return Screen.onEdt(() -> {
            JTable t = history(tab);
            List<String> out = new java.util.ArrayList<>();
            for (int r = 0; r < t.getRowCount(); r++) out.add(t.getValueAt(r, 1) + String.valueOf(t.getValueAt(r, 0)));
            return out;
        });
    }

    private static void send(WebSocketTab tab, String words) { Expect.isTrue(Screen.onEdt(() -> tab.send(1, words.getBytes(StandardCharsets.UTF_8))), "sent: " + words); }
    private static void select(WebSocketTab tab, int row) { Screen.onEdt(() -> { history(tab).setRowSelectionInterval(row, row); return null; }); }

    /** A connection the proxy has, for as long as {@code during} takes, and after that one it has had. */
    private static void relay(SuiteContext ctx, Server server, String handshake, Consumer<WebSocketConnection> during) throws Exception {
        WebSocketConnection c = new WebSocketConnection(ctx, new HttpService("127.0.0.1", server.port(), false), new ByteArrayOutputStream(), new ByteArrayOutputStream(), List.of());
        c.setHandshakeRequest(new HttpMessage(handshake.getBytes(StandardCharsets.ISO_8859_1)));
        CountDownLatch end = new CountDownLatch(1);
        InputStream quiet = new InputStream() {
            @Override public int read() { try { end.await(); } catch (InterruptedException e) { } return -1; }
        };
        Thread pump = new Thread(() -> c.run(quiet, quiet), "ws-test-relay");
        pump.setDaemon(true);
        pump.start();
        try {
            Screen.await("the relay", () -> WebSocketConnection.live().contains(c));
            during.accept(c);
        } finally {
            end.countDown();
            pump.join(10_000);
            WebSocketConnection.seen().remove(c);
        }
    }

    public void run() {
        Harness.suite("repeater WebSocket connections");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a tab attached to a proxy connection can leave it, and the connection stays", () -> tab((tab, server, ctx) ->
            relay(ctx, server, "GET /chat HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", c -> {
                Screen.onEdt(() -> { tab.attachLive(c); return null; });
                Expect.isTrue(tab.connected() && toggle(tab).isOn(), "attached");
                flip(tab);
                Expect.isFalse(toggle(tab).isOn() || tab.connected(), "switched off, it is off");
                Expect.isFalse(Screen.button(tab, "Send").isEnabled(), "and there is nothing to send on");
                Expect.isTrue(c.isOpen(), "the browser still has its connection");
                Screen.onEdt(() -> { tab.attachLive(c); tab.disconnect(); tab.attachLive(c); return null; });
                try { c.sendToClient(1, "news".getBytes()); } catch (java.io.IOException e) { throw new RuntimeException(e); }
                Screen.await("its message", () -> !shown(tab).isEmpty());
                Screen.onEdt(() -> null);
                Expect.equal(shown(tab), List.of("\u2190news"), "attached a third time, it shows a message once");
            })));

        Harness.test("after a proxy connection, Reconnect goes to its server with its headers, and not with those the tab had before", () -> tab((tab, server, ctx) -> {
            connect(tab, server.at("/echo"), form -> Screen.onEdt(() -> {
                Screen.all(form, JTextArea.class).stream().filter(JTextArea::isEditable).findFirst().orElseThrow().setText("Authorization: Bearer for-the-first");
                return null;
            }));
            Screen.await("the tab's own connection", tab::connected);
            relay(ctx, server, "GET /echo?relay HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: sid=of-the-browser\r\n\r\n", c -> {
                Screen.onEdt(() -> { tab.attachLive(c); return null; });
                flip(tab);
                flip(tab);
                Screen.await("a connection of its own", () -> server.heads.size() == 2 && tab.connected());
            });
            Expect.equal(server.heads.get(1).split(" ")[1] + " " + header(server.heads.get(1), "Cookie") + " " + header(server.heads.get(1), "Authorization"),
                    "/echo?relay sid=of-the-browser null", "what its server was sent");
        }));

        Harness.test("what was asked for last is what counts, even in the same moment", () -> tab((tab, server, ctx) -> {
            connected(tab, server.at("/echo"));
            Screen.onEdt(() -> { tab.disconnect(); tab.reconnectNow(); tab.disconnect(); return null; });
            Screen.await("every connection to end", () -> server.open("/echo") == 0
                    && Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("ws-connect")));
            Expect.isFalse(tab.connected() || toggle(tab).isOn(), "it was given up last");
        }));

        Harness.test("why a server closed is shown when it stops a message that is still being sent", () -> tab((tab, server, ctx) -> {
            connected(tab, server.at("/small"));
            Screen.onEdt(() -> tab.send(2, new byte[30 << 20]));
            Screen.await("the end", () -> !tab.connected());
            List<WebSocketTab.FrameState> rows = Screen.onEdt(tab::history);
            Expect.isTrue(rows.get(rows.size() - 1).opcode == 0x8 && new String(rows.get(rows.size() - 1).payload, StandardCharsets.ISO_8859_1).endsWith("too big"), "its Close message is in the history");
        }));

        Harness.test("over TLS a server that is silent, or stops reading, is let go like any other", () -> {
            Path dir;
            try { dir = Files.createTempDirectory("ot-ws-ca"); } catch (java.io.IOException e) { throw new RuntimeException(e); }
            int usual = WebSocketTab.handshakeMs;
            try (ServerSocket mute = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
                 Server tls = new Server(new osertsuite.proxy.CertificateAuthority(dir).contextFor("127.0.0.1"))) {
                tab((tab, plain, ctx) -> {
                    WebSocketTab.handshakeMs = 400;
                    connect(tab, "wss://127.0.0.1:" + mute.getLocalPort() + "/", form -> { });
                    Screen.await("the tab to give up", () -> toggle(tab).isEnabled() && Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("ws-connect")));
                    WebSocketTab.handshakeMs = usual;
                    connected(tab, tls.at("/deaf"));
                    Screen.onEdt(() -> { for (int i = 0; i < 40; i++) tab.send(2, new byte[1 << 20]); return null; });
                    connected(tab, tls.at("/echo"));
                    send(tab, "through");
                    Screen.await("its answer, once the first is cut off", () -> shown(tab).contains("\u2190through"));
                });
            } catch (Exception e) { throw new RuntimeException(e); }
            finally {
                WebSocketTab.handshakeMs = usual;
                try (var all = Files.walk(dir)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); } catch (java.io.IOException e) { throw new RuntimeException(e); }
            }
        });

        Harness.test("a connection that is still being opened when its tab is closed is not kept", () -> tab((tab, server, ctx) -> {
            connect(tab, server.at("/held"), form -> { });
            Screen.await("the handshake to arrive", () -> server.open("/held") == 1);
            Screen.onEdt(() -> { tab.getParent().remove(tab); return null; });
            server.letGo.countDown();
            Screen.await("the server to be rid of it", () -> server.open("/held") == 0);
            Expect.isFalse(tab.connected(), "nor does the tab have it");
        }));

        Harness.test("Reconnect pressed twice makes one connection", () -> tab((tab, server, ctx) -> {
            connected(tab, server.at("/echo"));
            flip(tab);
            Screen.await("the first to end", () -> server.open("/echo") == 0);
            Screen.onEdt(() -> { AbstractButton b = Screen.button(tab, "Reconnect"); b.doClick(0); b.doClick(0); return null; });
            Screen.await("the tab to be connected", tab::connected);
            Screen.await("one connection", () -> server.open("/echo") == 1);
            Thread.sleep(200);
            Expect.equal(server.open("/echo"), 1L, "and no other after it");
            send(tab, "still here");
            Screen.await("its answer", () -> shown(tab).contains("\u2190still here"));
        }));

        Harness.test("the end of the connection before does not end the one that took its place", () -> tab((tab, server, ctx) -> {
            connected(tab, server.at("/deaf"));
            Screen.onEdt(() -> { for (int i = 0; i < 40; i++) tab.send(2, new byte[1 << 20]); return null; });   // more than it will take, so its goodbye has to wait
            connected(tab, server.at("/echo"));
            Screen.await("the first to be given up", () -> Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("ws-disconnect")));
            Thread.sleep(300);
            Expect.isTrue(tab.connected(), "the second is still open");
            send(tab, "here");
            Screen.await("its answer", () -> shown(tab).contains("\u2190here"));
        }));

        Harness.test("a server that does not answer the handshake is given up on, and the tab can be used again", () -> tab((tab, server, ctx) -> {
            int usual = WebSocketTab.handshakeMs;
            WebSocketTab.handshakeMs = 400;
            try {
                connect(tab, server.at("/silent"), form -> { });
                Screen.await("the tab to give up", () -> server.heads.size() == 1 && toggle(tab).isEnabled() && !tab.connected());
                Screen.await("the server to be rid of it", () -> server.open("/silent") == 0);
            } finally { WebSocketTab.handshakeMs = usual; }
            connected(tab, server.at("/echo"));
        }));

        Harness.test("handshake headers are sent as they were given, commas and all, and the next connection has only its own", () -> tab((tab, server, ctx) -> {
            String agent = "Mozilla/5.0 (KHTML, like Gecko), \u00fcber";
            connect(tab, server.at("/echo"), form -> Screen.onEdt(() -> {
                Screen.all(form, JTextArea.class).stream().filter(JTextArea::isEditable).findFirst().orElseThrow().setText("User-Agent: " + agent + "\nAccept-Language: en-US,en;q=0.9");
                List<JTextField> boxes = Screen.all(form, JTextField.class);
                boxes.get(boxes.size() - 1).setText("chat.v1, chat.v2");
                return null;
            }));
            Screen.await("the connection", tab::connected);
            String head = server.heads.get(0);
            Expect.equal(header(head, "User-Agent") + " | " + header(head, "Accept-Language") + " | " + header(head, "Sec-WebSocket-Protocol"),
                    agent + " | en-US,en;q=0.9 | chat.v1, chat.v2", "what the server was sent");
            connected(tab, server.at("/echo?again"));
            Expect.equal(header(server.heads.get(1), "User-Agent"), agent, "offered again as they were");
            relay(ctx, server, "GET /echo?clone HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: a=1, b=\u00e9\r\nSec-WebSocket-Key: x\r\n\r\n", c ->
                Screen.inDialog("Select WebSocket", (Runnable) tab::selectWebSocket, select -> {
                    JTable seen = Screen.first(select, JTable.class);
                    Expect.isFalse(Screen.button(select, "Clone").isEnabled(), "one is to be chosen first");
                    Screen.onEdt(() -> { seen.setRowSelectionInterval(0, 0); return null; });
                    Expect.isTrue(Screen.button(select, "Attach").isEnabled(), "an open one can be attached to");
                    Screen.press(select, "Clone");
                }));
            Screen.await("the clone", () -> server.heads.size() == 3 && tab.connected());
            head = server.heads.get(2);
            Expect.equal(head.split(" ")[1] + " " + header(head, "Cookie") + " " + header(head, "User-Agent") + " " + header(head, "Sec-WebSocket-Protocol"),
                    "/echo?clone a=1, b=\u00e9 null null", "the headers of the one that was cloned, and no others");
        }));

        Harness.test("the row that is selected stays selected as messages come, or the newest received is, as was chosen", () -> tab((tab, server, ctx) -> {
            connected(tab, server.at("/echo"));
            send(tab, "one");
            Screen.await("its answer, selected", () -> history(tab).getSelectedRow() == 1);
            Screen.onEdt(() -> { tab.clearHistory(); return null; });
            send(tab, "two");
            Screen.await("the next, after the history was cleared", () -> history(tab).getSelectedRow() == 1);
            Screen.press(tab, "Select next message received");
            select(tab, 0);
            send(tab, "three");
            Screen.await("the answer to three", () -> shown(tab).contains("\u2190three"));
            Expect.equal(Screen.onEdt(() -> history(tab).getSelectedRow()), 0, "the row that was chosen");
            Expect.equal(shown(tab), List.of("\u2192two", "\u2190two", "\u2192three", "\u2190three"), "in order");
            // The newest first, so each message that comes moves the row that is selected.
            Screen.onEdt(() -> { history(tab).getRowSorter().setSortKeys(List.of(new javax.swing.RowSorter.SortKey(3, javax.swing.SortOrder.DESCENDING))); return null; });
            select(tab, 3);
            javax.swing.text.JTextComponent viewer = Screen.onEdt(() -> Screen.all(tab, javax.swing.text.JTextComponent.class).stream().filter(t -> !t.isEditable() && t.isShowing() && t.getText().equals("two")).findFirst().orElseThrow());
            Screen.onEdt(() -> { viewer.select(0, 2); return null; });
            send(tab, "a longer one");
            Screen.await("its answer", () -> shown(tab).contains("\u2190a longer one"));
            Expect.equal(Screen.onEdt(viewer::getSelectedText), "tw", "what is marked in the message stays marked");
        }));

        Harness.test("History is searched, and a row is used from its menu", () -> tab((tab, server, ctx) -> {
            connected(tab, server.at("/echo"));
            for (String w : new String[]{"apple", "pear"}) { send(tab, w); Screen.await("the answer to " + w, () -> shown(tab).contains("\u2190" + w)); }
            JTextField search = Screen.onEdt(() -> Screen.all(tab, JTextField.class).stream().filter(f -> f.isShowing() && f.getColumns() == 18).findFirst().orElseThrow());
            Screen.onEdt(() -> { search.setText("PEA"); return null; });
            Expect.equal(shown(tab), List.of("\u2192pear", "\u2190pear"), "found in either case");
            select(tab, 1);
            Path file = Files.createTempFile("ot-message", ".txt").toRealPath();
            Files.delete(file);
            try {
                Screen.inDialog("Save selected text to file", (Runnable) tab::saveSelected, picker -> {
                    Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(1).setText(file.toString()); return null; });
                    Screen.press(picker, "Save");
                });
                Expect.equal(Files.readString(file), "pear", "saved");
            } finally { Files.deleteIfExists(file); }
            Screen.onEdt(() -> { tab.editAndResend(); tab.sendComposed(); return null; });
            Screen.await("it to be sent again", () -> Collections.frequency(shown(tab), "\u2192pear") == 2);
            Screen.await("and answered", () -> Collections.frequency(shown(tab), "\u2190pear") == 2);
            select(tab, 0);
            Screen.onEdt(() -> { tab.deleteSelected(); search.setText(""); return null; });
            Expect.equal(shown(tab), List.of("\u2192apple", "\u2190apple", "\u2190pear", "\u2192pear", "\u2190pear"), "the one that was deleted is gone");
        }));

        Harness.test("a WebSocket row's menu acts on its tab: groups, other tabs, and other tools", () -> {
            SuiteContext ctx = new SuiteContext();
            RepeaterTool tool = new RepeaterTool();
            Screen.onEdt(() -> { tool.init(ctx); tool.tabs(); tool.newWebSocketTab("ws://127.0.0.1/a"); tool.newWebSocketTab("ws://127.0.0.1/b"); return null; });
            List<WebSocketTab> tabs = Screen.onEdt(() -> Screen.all(tool.tabs()[0].component(), WebSocketTab.class));
            WebSocketTab a = tabs.get(0), b = tabs.get(1);
            String[] got = new String[1];
            ctx.registerSink("decoder", (svc, req, resp, cap) -> got[0] = new String(req.raw(), StandardCharsets.UTF_8));
            Screen.onEdt(() -> {
                Expect.isFalse(Screen.button(a.rowMenu.apply(a), "Send to Decoder").isEnabled(), "with no row there is nothing to send");
                a.setHistory(List.of(new WebSocketTab.FrameState("\u2190", 1, 1, "hello".getBytes()), new WebSocketTab.FrameState("\u2192", 1, 2, "bye".getBytes())));
                return null;
            });
            select(a, 0);
            press(a, "Send to Decoder");
            Expect.equal(got[0], "hello", "what the decoder got");
            press(a, "Delete item");
            Expect.equal(shown(a), List.of("\u2192bye"), "one row less");
            Screen.onEdt(() -> { tool.createGroup("g", java.awt.Color.RED, List.of(b)); return null; });
            Screen.onEdt(() -> { Screen.button(((javax.swing.JMenu) Screen.button(a.rowMenu.apply(a), "Add tab to group")).getPopupMenu(), "g").doClick(0); return null; });
            Expect.isTrue(tool.groupOfTab(a) != null && tool.groupOfTab(a) == tool.groupOfTab(b), "in the group");
            press(a, "Close other tabs in group");
            Expect.isTrue(tool.groupOfTab(a).members.equals(List.of(a)), "alone in it");
            press(a, "Remove tab from group");
            Expect.isTrue(tool.groupOfTab(a) == null && tool.groups().isEmpty(), "out of it, and the empty group gone");
            press(a, "Clear history");
            Expect.equal(shown(a), List.of(), "nothing left");
        });
    }

    private static void press(WebSocketTab tab, String item) { Screen.onEdt(() -> { JPopupMenu m = tab.rowMenu.apply(tab); Screen.button(m, item).doClick(0); return null; }); }
}
