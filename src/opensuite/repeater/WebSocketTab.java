package opensuite.repeater;

import opensuite.core.HttpClient;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.core.WebSocketMessage;
import opensuite.proxy.WebSocketConnection;
import opensuite.proxy.WebSocketFrame;
import opensuite.ui.Glyphs;
import opensuite.ui.Hotkeys;
import opensuite.ui.MessageEditor;
import opensuite.ui.Theme;
import opensuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A Repeater tab for a WebSocket endpoint, shown in a Repeater
 * WebSocket view. The frame being composed is edited in a message editor, and
 * every frame sent or received is a row in the history table. Selecting a row
 * loads that frame for editing; sending goes to the server or, with an
 * attached live connection, to the client as well. A message in history can be
 * "sent again" with a right-click (Edit and resend).
 *
 * <p>A tab can drive its own connection, which goes through the suite's own
 * socket path ({@link HttpClient#openSocket}, so the upstream proxy, SOCKS
 * settings, DNS overrides, TLS trust, client certificates and SNI apply
 * exactly as they do to an HTTP request), or be attached to a connection the
 * proxy already has open, so injected frames are inserted into the relay.
 *
 * <p>Own connections do not send {@code Sec-WebSocket-Extensions}: no
 * per-message deflate, frames are plain RFC 6455. Attaching to a proxy
 * connection injects plain frames; the proxy's own relay, match-and-replace and
 * interception are unaffected.
 */
public class WebSocketTab extends JPanel {

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_FRAMES = 5_000;

    /** Send history rows this tab cannot inject, and why. */
    public static final String SEND_TO_SERVER = "Send to server";
    public static final String SEND_TO_CLIENT = "Send to client";
    public static final String SEND_AGAIN = "Edit and resend";
    public static final String RECONNECT = "Reconnect WebSocket";
    public static final String DISCONNECT = "Disconnect WebSocket";
    public static final String NEXT_RECEIVED = "Select next message received";
    public static final String EDIT_CONNECTION = "Edit connection";
    public static final String ATTACH = "Attach to connection";
    public static final String CLONE = "Clone connection";
    public static final String NEW_CONNECTION = "Create new connection";

    private final SuiteContext ctx;
    private final JTextField urlField;
    private final JButton connect = Ui.primaryButton("Connect", "Open the WebSocket connection");
    private final JLabel status = Ui.label("Not connected");
    private final MessageEditor editor;
    private final HistoryModel model = new HistoryModel();
    private final JTable table = new JTable(model);
    private final JComboBox<String> kind = Ui.combo(new String[]{"Text", "Binary"});
    private final JButton send = Ui.primaryButton("Send", "Send the editor's bytes as one WebSocket message");
    private final JComboBox<String> direction = Ui.combo(new String[]{SEND_TO_SERVER, SEND_TO_CLIENT});
    private final JCheckBox nextReceived = Ui.check(NEXT_RECEIVED, false);
    private final JButton handshake = Ui.button("⚙", "Edit the connection's handshake; attach or clone a live connection");
    private final JLabel connLabel = Ui.label("no connection");
    private final JPanel connRow = new JPanel(new BorderLayout(6, 0));

    private final Object writeLock = new Object();
    private volatile Socket socket;
    private volatile InputStream in;
    private volatile OutputStream out;
    private volatile boolean connected;
    private volatile boolean closedByUser;

    /** The relay this tab is attached to, instead of owning a connection, or null. */
    private volatile WebSocketConnection attached;
    /** The proxy connection we created with Edit connection > Create new connection, to keep it live. */
    private volatile WebSocketConnection createdByUs;
    /** Last history row auto-selected by Select next message received. */
    private int lastAutoSelected = -1;

    /** The handshake this connection used, for Edit connection to show and reconnect with. */
    private String handshakeHost = "";
    private int handshakePort;
    private boolean handshakeSecure;
    private String handshakePath = "/";
    private List<String[]> handshakeExtraHeaders = List.of();
    private String handshakeSubprotocols = "";
    private String lastHandshakeRequest = "";

    /** Set while a tab group has folded this tab away, so the socket survives the move. */
    private boolean hiddenByGroup;

    public WebSocketTab(SuiteContext ctx, String url) {
        super(new BorderLayout());
        this.ctx = ctx;
        this.urlField = Ui.field(url == null || url.isBlank() ? "ws://" : url);
        this.editor = new MessageEditor(ctx, MessageEditor.REQUEST, true);
        editor.setTitleVisible(false);
        // RFC 6455 text frames are UTF-8, and these messages have no headers to say so.
        editor.setCharset(StandardCharsets.UTF_8);

        add(targetPanel(), BorderLayout.NORTH);
        add(body(), BorderLayout.CENTER);

        send.setEnabled(false);
        connect.addActionListener(e -> {
            if (isConnected()) disconnect();
            else new Thread(this::connect, "ws-connect").start();
        });
        send.addActionListener(e -> sendComposed());
        urlField.addActionListener(e -> {
            if (!isConnected()) new Thread(this::connect, "ws-connect").start();
        });
        handshake.addActionListener(e -> editConnection());
        // Ctrl+Space sends from anywhere in the editor, as in Repeater.
        editor.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_SPACE,
                        Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "send-frame");
        editor.getActionMap().put("send-frame", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { sendComposed(); }
        });
        // The hotkey for "Send to Repeater" reaches the editor's context menu, and
        // in this tab it carries the WebSocket send rather than an HTTP one.
        editor.putClientProperty(Hotkeys.MENU, (java.util.function.Supplier<JPopupMenu>) this::hotkeysMenu);
        table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            int row = table.getSelectedRow();
            if (row < 0 || row >= model.frames.size()) return;
            FrameState f = model.frames.get(row);
            editor.setMessage(service(), new HttpMessage(f.payload == null ? new byte[0] : f.payload));
            if (f.opcode == 0x1) kind.setSelectedIndex(0);
            else if (f.opcode == 0x2) kind.setSelectedIndex(1);
            status.setText("Frame " + (row + 1) + " · " + f.direction + " " + typeName(f.opcode)
                    + " · " + (f.payload == null ? 0 : f.payload.length) + " bytes");
        });

        // Right-click in history: send again, pick where it goes, or edit it in the editor.
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { maybeMenu(e); }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { maybeMenu(e); }
            private void maybeMenu(java.awt.event.MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                int row = table.rowAtPoint(e.getPoint());
                if (row >= 0) table.setRowSelectionInterval(row, row);
                historyMenu().show(table, e.getX(), e.getY());
            }
        });

        refreshConnectionControls();
    }

    private JPanel targetPanel() {
        JPanel target = new JPanel(new BorderLayout(6, 0));
        target.setBorder(Ui.pad(8, 10, 8, 10));
        target.add(urlField, BorderLayout.CENTER);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        right.setOpaque(false);
        right.add(connect);
        right.add(status);
        target.add(right, BorderLayout.EAST);

        JPanel head = new JPanel(new BorderLayout(6, 4));
        head.setOpaque(false);
        // The WebSocket ID header: which connection, a toggle, edit/clone/attach/create.
        connRow.setOpaque(false);
        connRow.add(Ui.bold("WebSocket ID"), BorderLayout.WEST);
        connRow.add(connLabel, BorderLayout.CENTER);
        connRow.add(handshake, BorderLayout.EAST);
        head.add(target, BorderLayout.NORTH);
        head.add(connRow, BorderLayout.SOUTH);
        return head;
    }

    private JComponent body() {
        Ui.styleTable(table);
        Ui.distributeWidths(table, 46, 74, 86, 70, 78, 420);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        JScrollPane history = Ui.scroll(table);

        JButton clear = Ui.button("Clear", "Remove every row from this tab's history");
        clear.addActionListener(e -> {
            model.frames.clear();
            model.fireTableDataChanged();
        });
        JPanel historyHead = new JPanel(new BorderLayout());
        historyHead.setOpaque(false);
        historyHead.setBorder(Ui.pad(4, 10, 2, 10));
        historyHead.add(Ui.bold("Frames"), BorderLayout.WEST);
        historyHead.add(clear, BorderLayout.EAST);

        JPanel north = new JPanel(new BorderLayout());
        north.setOpaque(false);
        north.add(historyHead, BorderLayout.NORTH);
        north.add(history, BorderLayout.CENTER);

        JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        tools.setOpaque(false);
        tools.add(Ui.label("Send as"));
        tools.add(kind);
        tools.add(Ui.label("to"));
        tools.add(direction);
        tools.add(send);
        tools.add(Ui.label("Ctrl+Space sends one message"));
        tools.add(nextReceived);

        JPanel bottom = new JPanel(new BorderLayout(0, 4));
        bottom.setOpaque(false);
        bottom.setBorder(Ui.pad(6, 10, 8, 10));
        bottom.add(editor, BorderLayout.CENTER);
        bottom.add(tools, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, north, bottom);
        split.setResizeWeight(0.55);
        split.setBorder(null);
        split.setOpaque(false);
        return split;
    }

    /**
     * The editor's context menu for hotkeys: the usual editor menu, with its
     * "Send to Repeater" item carrying this tab's WebSocket send, so the
     * "Send to Repeater" hotkey does in a WebSocket tab what the menu item does.
     */
    private JPopupMenu hotkeysMenu() {
        JPopupMenu menu = editor.buildMenu();
        for (int i = 0; i < menu.getComponentCount(); i++) {
            if (menu.getComponent(i) instanceof JMenuItem mi) {
                String text = mi.getText();
                if (text != null && text.strip().equalsIgnoreCase("Send to Repeater")) {
                    mi.addActionListener(e -> sendFrame());
                    break;
                }
            }
        }
        return menu;
    }

    /** Send this tab's frame, as the history menu's Send to Repeater would. */
    private void sendFrame() {
        byte[] payload = editor.bytes();
        WebSocketMessage frame = new WebSocketMessage(attached != null ? attached.id : 0,
                attached != null && attached.service != null ? attached.service.host() : "",
                WebSocketMessage.Direction.C2S, payload.length > 0 && kind.getSelectedIndex() == 1 ? WebSocketMessage.Op.BINARY : WebSocketMessage.Op.TEXT, payload, false);
        ctx.sendFrame("repeater", frame, attached);
    }

    /** Keep the send state in sync with an attached relay; called by Repeater when a group changes. */
    void refreshAfterMove() { onEdt(this::refreshConnectionControls); }

    /** The right-click menu on a history row. */
    private JPopupMenu historyMenu() {
        JPopupMenu m = new JPopupMenu();
        JMenuItem again = item(m, SEND_AGAIN, Glyphs.swap(15, Theme.ICON), this::sendAgain);
        again.setEnabled(table.getSelectedRow() >= 0);
        JMenuItem server = item(m, SEND_TO_SERVER, Glyphs.arrow(15, Theme.ICON, 0), () -> sendSelected(0x1, true));
        server.setEnabled(canSendToServer());
        JMenuItem client = item(m, SEND_TO_CLIENT, Glyphs.arrow(15, Theme.ICON, 2), () -> sendSelected(0x1, false));
        client.setEnabled(canSendToClient());
        m.addSeparator();
        boolean connectedNow = isConnected();
        item(m, connectedNow ? DISCONNECT : RECONNECT, Glyphs.restore(15, Theme.ICON), () -> {
            if (isConnected()) disconnect();
            else new Thread(this::connect, "ws-reconnect").start();
        });
        return m;
    }

    private static JMenuItem item(JPopupMenu m, String text, Icon icon, Runnable r) {
        JMenuItem mi = new JMenuItem(text, icon);
        mi.setFont(Ui.PLAIN);
        mi.addActionListener(e -> r.run());
        m.add(mi);
        return mi;
    }

    private void sendAgain() { if (table.getSelectedRow() >= 0) sendComposed(); }

    /** Send the selected history row, unedited, to the server or client. */
    void sendSelected(int opcode, boolean toServer) {
        int row = table.getSelectedRow();
        if (row < 0 || row >= model.frames.size()) return;
        FrameState f = model.frames.get(row);
        int op = f.opcode == 0x2 ? 0x2 : 0x1;
        byte[] payload = f.payload == null ? new byte[0] : f.payload;
        if (toServer) sendToServer(op, payload); else sendToClient(op, payload);
    }

    /**
     * Load a frame handed over from proxy history into the editor, as "send to
     * Repeater" does, so the operator can change it and send it again.
     */
    void loadFrame(WebSocketMessage m) {
        if (m == null) return;
        editor.setMessage(service(), new HttpMessage(m.payload() == null ? new byte[0] : m.payload()));
        kind.setSelectedIndex(m.op == WebSocketMessage.Op.BINARY ? 1 : 0);
        direction.setSelectedItem(m.direction == WebSocketMessage.Direction.C2S ? SEND_TO_SERVER : SEND_TO_CLIENT);
        status.setText("Frame from history");
    }

    private boolean canSendToServer() {
        return table.getSelectedRow() >= 0 && (isConnected() || (attached != null && attached.isOpen()));
    }

    private boolean canSendToClient() { return table.getSelectedRow() >= 0 && attached != null && attached.isOpen(); }

    // ---------------- connection ----------------

    /** The URL the tab is set to, for saving with the tab. */
    public String url() { return urlField.getText(); }

    /** Whether this tab currently holds an open connection. */
    public boolean connected() { return isConnected(); }

    boolean isConnected() { return attached != null ? attached.isOpen() : connected; }

    /** The frames in the history, newest last, for saving with the project. */
    public List<FrameState> history() { return new ArrayList<>(model.frames); }

    /** Put saved frames back into the table without connecting. */
    public void setHistory(List<FrameState> rows) {
        model.frames.clear();
        if (rows != null) model.frames.addAll(rows);
        model.fireTableDataChanged();
        if (!model.frames.isEmpty()) {
            table.scrollRectToVisible(table.getCellRect(model.frames.size() - 1, 0, true));
        }
    }

    /** One frame in the history, in the form the project file keeps. */
    public static final class FrameState implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        String direction;
        int opcode;
        long time;
        byte[] payload;
        /** A message generated by Repeater or injected, marked as a manually generated message. */
        boolean manuallyGenerated;

        public FrameState() { }

        FrameState(String direction, int opcode, long time, byte[] payload) {
            this(direction, opcode, time, payload, false);
        }

        FrameState(String direction, int opcode, long time, byte[] payload, boolean manuallyGenerated) {
            this.direction = direction;
            this.opcode = opcode;
            this.time = time;
            this.payload = payload;
            this.manuallyGenerated = manuallyGenerated;
        }
    }

    /**
     * A tab group is folding this tab away. Swing calls {@link #removeNotify()}
     * when that happens, and the socket must stay open until the tab is closed
     * for good or the group is folded back.
     */
    void setHiddenByGroup(boolean hidden) { hiddenByGroup = hidden; }

    @Override public void removeNotify() {
        if (!hiddenByGroup) disconnect();
        super.removeNotify();
    }

    /** Connect now, blocking the calling thread; the tab's own button uses a worker. */
    void connectNow() { connect(); }

    // ---------------- send ----------------

    /** Send what the editor holds with the chosen type and direction. */
    void sendComposed() {
        byte[] payload = editor.bytes();
        int opcode = kind.getSelectedIndex() == 1 ? 0x2 : 0x1;
        boolean toServer = !SEND_TO_CLIENT.equals(direction.getSelectedItem());
        if (toServer) sendToServer(opcode, payload);
        else sendToClient(opcode, payload);
    }

    /** Send one frame towards the server. Returns false when there is no open connection. */
    boolean send(int opcode, byte[] payload) { return sendToServer(opcode, payload); }

    /** Send one frame towards the upstream server (or the attached relay). */
    boolean sendToServer(int opcode, byte[] payload) {
        byte[] p = payload == null ? new byte[0] : payload;
        WebSocketConnection relay = attached;
        try {
            if (relay != null) {
                relay.sendToServer(opcode, p);
            } else {
                writeFrame(opcode, p);
            }
            addFrame("→", opcode, p, true);
            return true;
        } catch (IOException e) {
            String why = "Send failed: " + message(e);
            onEdt(() -> {
                status.setText(why);
                if (relay == null) ended(why);
            });
            return false;
        }
    }

    /** Send one frame towards the client; only possible on an attached live connection. */
    boolean sendToClient(int opcode, byte[] payload) {
        byte[] p = payload == null ? new byte[0] : payload;
        WebSocketConnection relay = attached;
        if (relay == null) {
            status.setText("Sending to client needs an attached live connection");
            return false;
        }
        try {
            relay.sendToClient(opcode, p);
            addFrame("←", opcode, p, true);
            return true;
        } catch (IOException e) {
            status.setText("Send failed: " + message(e));
            return false;
        }
    }

    /** Close the connection from this side, or leave the attached relay. */
    public void disconnect() {
        closedByUser = true;
        WebSocketConnection relay = attached;
        if (relay != null) {
            attached = null;
            // We don't close the proxy's own relay here; just stop attaching.
        } else {
            try {
                if (connected) writeFrame(0x8, new byte[]{0x03, (byte) 0xE8});
            } catch (Exception ignored) {
                // The other side may already be gone; closing the socket still ends it.
            }
            closeSocket();
            connected = false;
        }
        onEdt(this::showDisconnected);
    }

    private void connect() {
        // Remember what was asked for, so Edit connection can show it and reconnect with changes.
        URI uri = webSocketUri(urlField.getText());
        if (uri == null) {
            onEdt(() -> status.setText("Enter a ws:// or wss:// URL with a host"));
            return;
        }
        disconnect();   // clear any old connection first
        attached = null;
        onEdt(() -> {
            connect.setEnabled(false);
            send.setEnabled(false);
            status.setText("Connecting...");
        });
        Socket opened = null;
        try {
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            boolean secure = "wss".equals(scheme);
            int port = uri.getPort() > 0 ? uri.getPort() : (secure ? 443 : 80);
            String hostName = uri.getHost();
            String connectHost = hostName.startsWith("[") && hostName.endsWith("]")
                    ? hostName.substring(1, hostName.length() - 1) : hostName;
            // The suite's own connect path: proxy, SOCKS, DNS overrides, TLS,
            // client certificates and SNI all come from here.
            opened = HttpClient.openSocket(new HttpService(connectHost, port, secure), 15_000, 0);
            opened.setSoTimeout(0);
            InputStream input = new BufferedInputStream(opened.getInputStream());
            OutputStream output = new BufferedOutputStream(opened.getOutputStream());

            String key = newKey();
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
            boolean defaultPort = port == (secure ? 443 : 80);
            String host = hostName + (defaultPort ? "" : ":" + port);

            // Edit connection: extra headers and subprotocols are manipulated on the handshake.
            StringBuilder request = new StringBuilder();
            request.append("GET ").append(path).append(" HTTP/1.1\r\n");
            request.append("Host: ").append(host).append("\r\n");
            request.append("Upgrade: websocket\r\n");
            request.append("Connection: Upgrade\r\n");
            request.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
            request.append("Sec-WebSocket-Version: 13\r\n");
            if (!handshakeSubprotocols.isBlank()) {
                request.append("Sec-WebSocket-Protocol: ").append(handshakeSubprotocols).append("\r\n");
            }
            for (String[] h : handshakeExtraHeaders) {
                if (h.length >= 2 && !h[0].isBlank()) request.append(h[0].trim()).append(": ").append(h[1].trim()).append("\r\n");
            }
            request.append("\r\n");
            output.write(request.toString().getBytes(StandardCharsets.US_ASCII));
            output.flush();
            lastHandshakeRequest = request.toString();
            handshakeHost = connectHost;
            handshakePort = port;
            handshakeSecure = secure;
            handshakePath = path;

            String head = readHead(input);
            Map<String, String> headers = headers(head);
            String first = head.substring(0, head.indexOf("\r\n"));
            if (!first.matches("HTTP/\\d(?:\\.\\d)? 101(?: .*)?")) {
                throw new IOException("the server answered " + first);
            }
            String expected = accept(key);
            String got = headers.get("sec-websocket-accept");
            if (got == null || !got.trim().equals(expected)) {
                throw new IOException("the server's Sec-WebSocket-Accept did not match");
            }

            socket = opened;
            in = input;
            out = output;
            closedByUser = false;
            onEdt(() -> {
                connected = true;
                connect.setText("Disconnect");
                connect.setEnabled(true);
                send.setEnabled(true);
                status.setText("Connected to " + hostName);
                refreshConnectionControls();
            });
            Thread reader = new Thread(() -> readLoop(input), "ws-reader");
            reader.setDaemon(true);
            reader.start();
        } catch (Exception e) {
            closeQuietly(opened);
            onEdt(() -> {
                connected = false;
                connect.setText("Connect");
                connect.setEnabled(true);
                send.setEnabled(false);
                status.setText("Could not connect: " + message(e));
                refreshConnectionControls();
            });
        }
    }

    private void readLoop(InputStream input) {
        ByteArrayOutputStream partial = new ByteArrayOutputStream();
        int partialOpcode = -1;
        try {
            WebSocketFrame f;
            while (!closedByUser && (f = WebSocketFrame.read(input)) != null) {
                switch (f.opcode) {
                    case 0x0 -> {
                        if (partialOpcode >= 0) {
                            partial.writeBytes(f.payload);
                            if (f.fin) {
                                emit(partialOpcode, partial.toByteArray(), false);
                                partial.reset();
                                partialOpcode = -1;
                            }
                        }
                    }
                    case 0x1, 0x2 -> {
                        if (f.fin) {
                            emit(f.opcode, f.payload, false);
                        } else {
                            partial.reset();
                            partial.writeBytes(f.payload);
                            partialOpcode = f.opcode;
                        }
                    }
                    case 0x8 -> {
                        int code = f.payload.length >= 2
                                ? ((f.payload[0] & 0xFF) << 8) | (f.payload[1] & 0xFF) : 0;
                        String reason = f.payload.length > 2
                                ? new String(f.payload, 2, f.payload.length - 2, StandardCharsets.UTF_8) : "";
                        String why = "Closed" + (code == 0 ? "" : " (" + code
                                + (reason.isEmpty() ? "" : " " + reason) + ")");
                        try { writeFrame(0x8, f.payload); } catch (IOException ignored) { }
                        emit(0x8, f.payload, false);
                        onEdt(() -> ended(why));
                        return;
                    }
                    case 0x9 -> {
                        try { writeFrame(0xA, f.payload); } catch (IOException ignored) { }
                    }
                    default -> {
                        // Pong, and any opcode the server should not have sent, is shown as it came.
                    }
                }
            }
            if (!closedByUser) onEdt(() -> ended("Connection closed"));
        } catch (Exception e) {
            if (!closedByUser) onEdt(() -> ended("Connection lost: " + message(e)));
        }
    }

    private void emit(int opcode, byte[] payload, boolean manuallyGenerated) {
        onEdt(() -> addFrame("←", opcode, payload, manuallyGenerated));
    }

    private void addFrame(String direction, int opcode, byte[] payload, boolean manuallyGenerated) {
        FrameState f = new FrameState(direction, opcode, System.currentTimeMillis(),
                payload == null ? new byte[0] : payload, manuallyGenerated);
        model.frames.add(f);
        while (model.frames.size() > MAX_FRAMES) model.frames.remove(0);
        model.fireTableDataChanged();
        int row = model.frames.size() - 1;
        if (!model.frames.isEmpty()) table.scrollRectToVisible(table.getCellRect(row, 0, true));
        // Automatically select the next message that is received in the history table.
        if (nextReceived.isSelected() && "←".equals(direction) && row != lastAutoSelected) {
            lastAutoSelected = row;
            table.setRowSelectionInterval(row, row);
        }
    }

    private void writeFrame(int opcode, byte[] payload) throws IOException {
        synchronized (writeLock) {
            OutputStream o = out;
            if (o == null) throw new IOException("not connected");
            o.write(WebSocketFrame.encode(true, opcode, payload == null ? new byte[0] : payload, true));
            o.flush();
        }
    }

    private void ended(String why) {
        connected = false;
        closeSocket();
        connect.setText("Connect");
        connect.setEnabled(true);
        send.setEnabled(false);
        status.setText(why);
        onEdt(this::refreshConnectionControls);
    }

    private void showDisconnected() {
        connect.setText("Connect");
        connect.setEnabled(true);
        send.setEnabled(false);
        status.setText("Disconnected");
        refreshConnectionControls();
    }

    private void closeSocket() {
        Socket s = socket;
        socket = null;
        in = null;
        out = null;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    // ---------------- WebSocket ID header ----------------

    /** Live proxy connections to attach to, ordered. */
    private List<WebSocketConnection> liveConnections() { return new ArrayList<>(WebSocketConnection.live()); }

    private void attach(WebSocketConnection c) { attachLive(c); }

    /** Attach to a live proxy relay: frames are injected into it; used by Send to Repeater. */
    void attachLive(WebSocketConnection c) {
        if (c == null) return;
        disconnect();
        attached = c;
        connected = true;
        onEdt(() -> {
            connect.setText("Disconnect");
            send.setEnabled(true);
            status.setText("Attached to " + c);
            refreshConnectionControls();
        });
    }

    /** Reflect which connection, or none, in the header. */
    private void refreshConnectionControls() {
        WebSocketConnection relay = attached;
        if (relay != null) {
            connLabel.setText("#" + relay.id + " " + relay.service.host() + (relay.isOpen() ? "" : " (closed)"));
            connLabel.setForeground(Theme.TEXT);
            connect.setText("Disconnect");
            send.setEnabled(relay.isOpen());
        } else {
            connLabel.setText(isConnected() ? "own #" + handshakeHost : "no connection");
            connLabel.setForeground(isConnected() ? Theme.TEXT : Theme.MUTED);
            connect.setText(isConnected() ? "Disconnect" : "Connect");
            send.setEnabled(isConnected());        }
        connRow.revalidate();
    }

    private void editConnection() {
        Window window = SwingUtilities.getWindowAncestor(this);

        JTextField wsUrl = Ui.field(urlField.getText());
        JTextField extra = Ui.field(joinHeaders(handshakeExtraHeaders));
        JTextField protocols = Ui.field(handshakeSubprotocols);
        JComboBox<WebSocketConnection> attachTo = Ui.combo(liveConnections().toArray(new WebSocketConnection[0]));
        attachTo.setFont(Ui.PLAIN);

        JPanel form = new JPanel(new GridLayout(0, 2, 8, 6));
        form.setBorder(Ui.pad(12, 12, 12, 12));
        form.add(Ui.label("WebSocket URL"));
        form.add(wsUrl);
        form.add(Ui.label("Extra handshake headers (Name: value, comma-separated)"));
        form.add(extra);
        form.add(Ui.label("Sec-WebSocket-Protocol (comma-separated)"));
        form.add(protocols);
        form.add(Ui.label("Attach to live connection"));
        form.add(attachTo);

        JButton newConn = Ui.button(NEW_CONNECTION, "Connect with the URL and handshake above");
        JButton clone = Ui.button(CLONE, "Copy this connection's handshake and reconnect");
        JButton reconnect = Ui.button(RECONNECT, "Close and reopen the connection");

        JDialog dlg = new JDialog(window, EDIT_CONNECTION, JDialog.ModalityType.APPLICATION_MODAL);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 6));
        JButton attachBtn = Ui.button(ATTACH, "Inject into the selected proxy connection");
        JButton ok = Ui.button("Close");
        attachBtn.addActionListener(e -> {
            WebSocketConnection c = (WebSocketConnection) attachTo.getSelectedItem();
            if (c != null) attach(c);
            dlg.dispose();
        });
        newConn.addActionListener(e -> {
            applyHandshakeEdits(wsUrl, extra, protocols);
            new Thread(this::connect, "ws-connect").start();
            dlg.dispose();
        });
        clone.addActionListener(e -> {
            // Keep this tab's handshake, reconnect fresh with the same target and headers.
            applyHandshakeEdits(wsUrl, extra, protocols);
            urlField.setText(wsUrl.getText());
            new Thread(this::connect, "ws-connect").start();
            dlg.dispose();
        });
        reconnect.addActionListener(e -> {
            applyHandshakeEdits(wsUrl, extra, protocols);
            new Thread(this::connect, "ws-connect").start();
            dlg.dispose();
        });
        ok.addActionListener(e -> dlg.dispose());

        JPanel top = new JPanel(new BorderLayout(0, 6));
        top.add(form, BorderLayout.CENTER);
        JPanel middle = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        middle.add(newConn); middle.add(clone); middle.add(reconnect);
        top.add(middle, BorderLayout.SOUTH);

        // The negotiation request used to create the connection, read-only.
        JTextArea shown = new JTextArea(lastHandshakeRequest.isEmpty() ? "Not connected" : lastHandshakeRequest);
        shown.setEditable(false);
        shown.setFont(Ui.MONO);
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.add(top, BorderLayout.NORTH);
        root.add(Ui.scroll(shown), BorderLayout.CENTER);
        buttons.add(attachBtn); buttons.add(ok);
        root.add(buttons, BorderLayout.SOUTH);

        dlg.setContentPane(root);
        dlg.pack();
        dlg.setSize(Math.max(560, dlg.getWidth()), Math.max(420, dlg.getHeight()));
        dlg.setLocationRelativeTo(window);
        dlg.setVisible(true);
    }

    private void applyHandshakeEdits(JTextField wsUrl, JTextField extra, JTextField protocols) {
        urlField.setText(wsUrl.getText());
        handshakeExtraHeaders = parseExtraHeaders(extra.getText());
        handshakeSubprotocols = protocols.getText().trim();
    }

    private static List<String[]> parseExtraHeaders(String text) {
        List<String[]> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        for (String part : text.split(",")) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            out.add(new String[]{part.substring(0, colon).trim(), part.substring(colon + 1).trim()});
        }
        return out;
    }

    private static String joinHeaders(List<String[]> headers) {
        StringBuilder b = new StringBuilder();
        for (String[] h : headers) {
            if (b.length() > 0) b.append(", ");
            b.append(h[0]).append(": ").append(h.length > 1 ? h[1] : "");
        }
        return b.toString();
    }

    // ---------------- helpers ----------------

    private HttpService service() {
        URI uri = webSocketUri(urlField.getText());
        if (uri == null) return new HttpService("", 0, false);
        boolean secure = "wss".equalsIgnoreCase(uri.getScheme());
        String host = uri.getHost();
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        return new HttpService(host, uri.getPort() > 0 ? uri.getPort() : (secure ? 443 : 80), secure);
    }

    private static void onEdt(Runnable r) {
        if (SwingUtilities.isEventDispatchThread()) r.run();
        else SwingUtilities.invokeLater(r);
    }

    /**
     * The URI of a ws:// or wss:// URL, or null when the text is not one. The
     * scheme is kept as typed; a host is required.
     */
    static URI webSocketUri(String typed) {
        if (typed == null) return null;
        URI uri;
        try { uri = URI.create(typed.trim()); }
        catch (IllegalArgumentException e) { return null; }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("ws") && !scheme.equals("wss")) return null;
        return uri.getHost() == null ? null : uri;
    }

    /** The base64 key a client puts in Sec-WebSocket-Key. */
    static String newKey() {
        byte[] key = new byte[16];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    /** The value a server must echo in Sec-WebSocket-Accept for {@code key}. */
    static String accept(String key) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] hash = sha1.digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is required by RFC 6455", e);
        }
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int match = 0;
        byte[] end = "\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        while (head.size() < 65_536) {
            int b = in.read();
            if (b < 0) throw new IOException("the connection closed before the handshake reply");
            head.write(b);
            if (b == end[match]) {
                match++;
                if (match == end.length) return head.toString(StandardCharsets.ISO_8859_1);
            } else {
                match = b == '\r' ? 1 : 0;
            }
        }
        throw new IOException("the handshake reply was too large");
    }

    private static Map<String, String> headers(String head) {
        Map<String, String> out = new java.util.HashMap<>();
        String[] lines = head.split("\r\n");
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                out.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        lines[i].substring(colon + 1).trim());
            }
        }
        return out;
    }

    private static String message(Throwable t) {
        String s = t.getMessage();
        return s == null || s.isBlank() ? t.toString() : s;
    }

    /** A frame's type as the table names it. */
    static String typeName(int opcode) {
        return switch (opcode) {
            case 0x0 -> "Continuation";
            case 0x1 -> "Text";
            case 0x2 -> "Binary";
            case 0x8 -> "Close";
            case 0x9 -> "Ping";
            case 0xA -> "Pong";
            default -> String.format("0x%X", opcode);
        };
    }

    private final class HistoryModel extends AbstractTableModel {
        private final String[] columns = {"#", "Direction", "Type", "Length", "Time", "Preview"};
        private final List<FrameState> frames = new ArrayList<>();

        @Override public int getRowCount() { return frames.size(); }
        @Override public int getColumnCount() { return columns.length; }
        @Override public String getColumnName(int c) { return columns[c]; }
        @Override public Class<?> getColumnClass(int c) { return c == 0 || c == 3 ? Integer.class : String.class; }

        @Override public Object getValueAt(int r, int c) {
            FrameState f = frames.get(r);
            byte[] payload = f.payload == null ? new byte[0] : f.payload;
            return switch (c) {
                case 0 -> r + 1;
                case 1 -> f.direction;
                case 2 -> typeName(f.opcode) + (f.manuallyGenerated ? " (manually generated)" : "");
                case 3 -> payload.length;
                case 4 -> java.time.Instant.ofEpochMilli(f.time)
                        .atZone(java.time.ZoneId.systemDefault())
                        .toLocalTime()
                        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
                default -> preview(payload);
            };
        }

        private String preview(byte[] payload) {
            if (payload.length == 0) return "";
            if (isText(payload)) {
                String text = new String(payload, StandardCharsets.UTF_8)
                        .replace("\r", " ")
                        .replace("\n", " ")
                        .replace("\t", " ");
                return text.length() > 140 ? text.substring(0, 139) + "…" : text;
            }
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < Math.min(payload.length, 24); i++) {
                hex.append(String.format("%02X ", payload[i]));
            }
            return hex.toString().trim() + (payload.length > 24 ? " …" : "");
        }

        private boolean isText(byte[] payload) {
            try {
                StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(payload));
                return true;
            } catch (java.nio.charset.CharacterCodingException e) {
                return false;
            }
        }
    }
}
