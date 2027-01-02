package osertsuite.repeater;


import osertsuite.i18n.I18n;
import osertsuite.core.Digests;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.core.WebSocketMessage;
import osertsuite.core.WebSocketStore;
import osertsuite.proxy.WebSocketConnection;
import osertsuite.proxy.WebSocketFrame;
import osertsuite.ui.Glyphs;
import osertsuite.ui.Hotkeys;
import osertsuite.ui.MessageEditor;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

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
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A Repeater tab for a WebSocket endpoint, the Repeater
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
    /** The most message bytes the history holds; past it the oldest rows go. */
    private static final long MAX_HISTORY_BYTES = 64L << 20;
    /** The largest message put together from fragments, the same as the largest single frame. */
    private static final long MAX_MESSAGE = WebSocketFrame.MAX_PAYLOAD;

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
    /** The connection's ws:// or wss:// URL. Not a field on screen: the header line names it. */
    private final JTextField urlField;
    /** What went wrong goes to the event log, since the tab has no status line. */
    private final JLabel status = new JLabel() {
        @Override public void setText(String text) {
            super.setText(text);
            SuiteContext c = WebSocketTab.this.ctx;
            if (c != null && text != null && (text.startsWith("Could not") || text.startsWith("Send failed")
                    || text.startsWith("Sending to client") || text.startsWith("Closed"))) c.alert("repeater", "WebSocket: " + text);
        }
    };
    private final MessageEditor editor;
    /** The chosen history row, read-only, under the table. */
    private final MessageEditor viewer;
    /** The history row the viewer has. */
    private FrameState viewed;
    private final HistoryModel model = new HistoryModel();
    private final JTable table = new JTable(model);
    private final javax.swing.table.TableRowSorter<HistoryModel> sorter = new javax.swing.table.TableRowSorter<>(model);
    private final JTextField search = Ui.searchField(18);
    /** Text (1) or binary (2): the type of the message last loaded into the editor, text otherwise. */
    private int sendOpcode = 0x1;
    private final JButton send = Ui.primaryButton(I18n.t("Send"), I18n.t("Send the message"));
    private final JButton reconnect = Ui.button(I18n.t("Reconnect"));
    private final JComboBox<String> direction = Ui.combo(new String[0]);
    private final JCheckBox nextReceived = Ui.check(NEXT_RECEIVED, true);   // ticked from the start
    /** On while the connection is open; turning it off closes it, on again reconnects. */
    private final osertsuite.ui.SmallSwitch toggle = osertsuite.ui.SmallSwitch.large(false);   // 42 by 24
    private final JLabel idLabel = Ui.label(I18n.t("WebSocket ID:"));
    /** The ID this tab's own connection was given, numbered with the proxy's connections; 0 before one. */
    private volatile int ownId;
    /** Builds the history row menu. Repeater sets it, since most of its items act on the tabs. */
    java.util.function.Function<WebSocketTab, JPopupMenu> rowMenu;
    /** The URL offered first when a new connection is made from this tab. */
    String suggestedUrl = "";

    private final Object writeLock = new Object();
    /**
     * Writes the frames the tester sends, one at a time and in order, so the
     * event thread never waits on the socket. Its one thread ends when idle.
     */
    private final java.util.concurrent.ThreadPoolExecutor writer = new java.util.concurrent.ThreadPoolExecutor(
            0, 1, 5, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "ws-writer");
                t.setDaemon(true);
                return t;
            });
    private volatile Socket socket;
    private volatile InputStream in;
    private volatile OutputStream out;
    private volatile boolean connected;
    /** Held while the connection is taken up or given up, so that one begun before is never taken up after. */
    private final Object turn = new Object();
    /** Counts connections begun and given up: one that is being opened is wanted only while this stands where it did when it began. */
    private int attempt;
    /** The socket of the connection being opened. */
    private Socket opening;
    /** How long a server may send nothing while a connection is being opened, over TLS or not. */
    static volatile int handshakeMs = 15_000;

    /** The relay this tab is attached to, instead of owning a connection, or null. */
    private volatile WebSocketConnection attached;
    /** The proxy connection we created with Edit connection > Create new connection, to keep it live. */
    private volatile WebSocketConnection createdByUs;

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
        this.urlField = new JTextField(url == null ? "" : url.trim());
        // Both panes carry the Inspector strip.
        this.editor = new MessageEditor(ctx, MessageEditor.REQUEST | MessageEditor.RESPONSE, true);
        editor.setTitleVisible(false);
        editor.setHeaderless();
        editor.setInspectorOnly();
        // RFC 6455 text frames are UTF-8, and these messages have no headers to say so.
        editor.setCharset(StandardCharsets.UTF_8);
        editor.selectView("Raw");
        this.viewer = new MessageEditor(ctx, MessageEditor.REQUEST | MessageEditor.RESPONSE, false);
        viewer.setTitleVisible(false);
        viewer.setHeaderless();
        viewer.setInspectorOnly();
        viewer.setCharset(StandardCharsets.UTF_8);
        viewer.selectView("Raw");

        // Sending on the left, the history and the chosen message on the right.
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, sendSide(), historySide());
        split.setBorder(null);
        split.setDividerSize(1);
        Ui.balance(split, 0.5);
        add(split, BorderLayout.CENTER);

        send.addActionListener(e -> sendComposed());
        reconnect.addActionListener(e -> reconnectNow());
        toggle.setOnToggle(() -> { if (toggle.isOn()) reconnectNow(); else disconnect(); });
        // Ctrl+Space (Cmd+Enter on a Mac, where Cmd+Space is Spotlight) sends from anywhere in the editor, as in Repeater.
        editor.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(KeyStroke.getKeyStroke(osertsuite.core.Os.MAC ? java.awt.event.KeyEvent.VK_ENTER : java.awt.event.KeyEvent.VK_SPACE,
                        Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "send-frame");
        editor.getActionMap().put("send-frame", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { sendComposed(); }
        });
        // The hotkey for "Send to Repeater" reaches the editor's context menu, and
        // in this tab it carries the WebSocket send rather than an HTTP one.
        editor.putClientProperty(Hotkeys.MENU, (java.util.function.Supplier<JPopupMenu>) editor::buildMenu);
        editor.setSendToRepeater(this::sendFrame);
        viewer.setSendToRepeater(() -> {
            WebSocketMessage m = selectedMessage();
            if (m != null) ctx.sendFrame("repeater", m, attached);
        });
        table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            FrameState f = selectedFrame();
            if (f == viewed) return;   // the same row, moved by others: what is marked in it stays marked
            viewed = f;
            if (f != null) viewer.setMessage(service(), new HttpMessage(f.payload == null ? new byte[0] : f.payload));
        });
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { maybeMenu(e); }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { maybeMenu(e); }
            private void maybeMenu(java.awt.event.MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                int row = table.rowAtPoint(e.getPoint());
                if (row >= 0) table.setRowSelectionInterval(row, row);
                JPopupMenu m = rowMenu != null ? rowMenu.apply(WebSocketTab.this) : null;
                if (m != null) m.show(table, e.getX(), e.getY());
            }
        });
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { filter(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { filter(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { filter(); }
        });

        refreshConnectionControls();
    }

    /** The left half: the connection line, "Send WebSocket message" and the editor. */
    private JComponent sendSide() {
        JButton pencil = Glyphs.button(Glyphs.headerPencil(Theme.TEXT), I18n.t("Select WebSocket"), this::selectWebSocket);
        pencil.setBorder(null);
        JButton help = Glyphs.button(Glyphs.headerHelp(Theme.TEXT), I18n.t("About WebSocket tabs"), () ->
                JOptionPane.showMessageDialog(this, I18n.t("Edit a message in the left pane and click Send to send it on the connection.\n"
                        + "The history on the right lists every message on the connection. Use the pencil to choose the connection."),
                        I18n.t("Repeater"), JOptionPane.INFORMATION_MESSAGE));
        help.setBorder(null);
        JPanel marks = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        marks.setOpaque(false);
        marks.add(toggle);
        // 6px from the switch to the pencil, 8px from the pencil to the help ring.
        marks.add(Box.createHorizontalStrut(6));
        marks.add(pencil);
        marks.add(Box.createHorizontalStrut(8));
        marks.add(help);
        marks.add(Box.createRigidArea(new Dimension(0, Ui.tall(23))));
        JPanel head = new JPanel(new BorderLayout());
        head.setBackground(Theme.BG);
        head.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER), Ui.pad(10, 10, 9, 10)));
        // The address takes the room the marks leave, cut short with "..." when long, never under the marks.
        idLabel.setMinimumSize(new Dimension(0, 0));
        head.add(idLabel, BorderLayout.CENTER);
        head.add(marks, BorderLayout.EAST);

        send.setBorder(Ui.pad(0, 0, 0, 0));
        send.setPreferredSize(new Dimension(Ui.column(61, send.getFont(), "Send"), Ui.tall(23)));
        reconnect.setBorder(Ui.pad(0, 10, 0, 10));
        reconnect.setPreferredSize(new Dimension(reconnect.getPreferredSize().width, Ui.tall(23)));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttons.setOpaque(false);
        buttons.add(send);
        buttons.add(Box.createHorizontalStrut(10));
        buttons.add(direction);
        buttons.add(Box.createHorizontalStrut(10));
        buttons.add(reconnect);
        nextReceived.setOpaque(false);
        JPanel row = new JPanel(new BorderLayout());
        row.setOpaque(false);
        row.add(buttons, BorderLayout.WEST);
        row.add(nextReceived, BorderLayout.EAST);
        JLabel title = new JLabel(I18n.t("Send WebSocket message"));
        title.setFont(Ui.HEADING);
        title.setForeground(Theme.TEXT);
        JPanel compose = new JPanel(new BorderLayout(0, 10));
        compose.setBackground(Theme.BG);
        compose.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER), Ui.pad(12, 10, 10, 10)));
        compose.add(title, BorderLayout.NORTH);
        compose.add(row, BorderLayout.CENTER);

        JPanel top = new JPanel(new BorderLayout());
        top.add(head, BorderLayout.NORTH);
        top.add(compose, BorderLayout.CENTER);
        JPanel side = new JPanel(new BorderLayout());
        side.setBackground(Theme.BG);
        side.add(top, BorderLayout.NORTH);
        side.add(editor, BorderLayout.CENTER);
        return side;
    }

    /** The right half: "History", its search and menu, the table, and the chosen message under it. */
    private JComponent historySide() {
        Ui.styleTable(table);
        table.setRowSorter(sorter);
        Ui.distributeWidths(table, 330, 130, 110, 110, 220, 160);
        table.getColumnModel().getColumn(1).setCellRenderer(new javax.swing.table.DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int r, int c) {
                super.getTableCellRendererComponent(t, v, sel, focus, r, c);
                boolean toServer = "→".equals(v);
                setText(toServer ? "To server" : "To client");
                setIcon(Glyphs.arrow(13, Theme.TEXT, toServer ? 0 : 3));
                setIconTextGap(5);
                return this;
            }
        });

        JButton more = Glyphs.button(Glyphs.kebab(), I18n.t("More actions"), null);
        more.setBorder(null);
        more.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            item(m, "Clear history", null, this::clearHistory);
            m.show(more, 0, more.getHeight());
        });
        JPanel tools = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        tools.setOpaque(false);
        tools.add(search);
        tools.add(Box.createHorizontalStrut(10));
        tools.add(more);
        tools.add(Box.createRigidArea(new Dimension(0, Ui.tall(23))));
        JLabel title = new JLabel(I18n.t("History"));
        title.setFont(Ui.HEADING);
        title.setForeground(Theme.TEXT);
        JPanel head = new JPanel(new BorderLayout());
        head.setBackground(Theme.BG);
        head.setBorder(Ui.pad(10, 10, 8, 10));
        head.add(title, BorderLayout.WEST);
        head.add(tools, BorderLayout.EAST);

        JPanel list = new JPanel(new BorderLayout());
        list.add(head, BorderLayout.NORTH);
        list.add(Ui.scroll(table), BorderLayout.CENTER);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, list, viewer);
        split.setBorder(null);
        split.setDividerSize(1);
        Ui.balance(split, 0.5);
        return split;
    }

    private void filter() {
        String text = search.getText().trim();
        sorter.setRowFilter(text.isEmpty() ? null
                : javax.swing.RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(text), 0));
    }

    /** The history row chosen in the table, or null. */
    FrameState selectedFrame() {
        int v = table.getSelectedRow();
        if (v < 0) return null;
        int i = table.convertRowIndexToModel(v);
        return i >= 0 && i < model.frames.size() ? model.frames.get(i) : null;
    }

    /** Send this tab's frame, as the history menu's Send to Repeater would. */
    private void sendFrame() {
        byte[] payload = editor.bytes();
        WebSocketMessage frame = new WebSocketMessage(attached != null ? attached.id : 0,
                attached != null && attached.service != null ? attached.service.host() : "",
                WebSocketMessage.Direction.C2S, sendOpcode == 0x2 ? WebSocketMessage.Op.BINARY : WebSocketMessage.Op.TEXT, payload, false);
        ctx.sendFrame("repeater", frame, attached);
    }

    /** Keep the send state in sync with an attached relay; called by Repeater when a group changes. */
    void refreshAfterMove() { onEdt(this::refreshConnectionControls); }

    static JMenuItem item(JPopupMenu m, String text, Icon icon, Runnable r) {
        JMenuItem mi = new JMenuItem(text, icon);
        mi.setFont(Ui.PLAIN);
        mi.addActionListener(e -> r.run());
        m.add(mi);
        return mi;
    }

    /** "Edit and resend": the chosen message goes into the editor, ready to change and send. */
    void editAndResend() {
        FrameState f = selectedFrame();
        if (f == null) return;
        editor.setMessage(service(), new HttpMessage(f.payload == null ? new byte[0] : f.payload));
        sendOpcode = f.opcode == 0x2 ? 0x2 : 0x1;
    }

    /** The chosen row as a message another tool can take. */
    WebSocketMessage selectedMessage() {
        FrameState f = selectedFrame();
        if (f == null) return null;
        WebSocketConnection relay = attached;
        return new WebSocketMessage(relay != null ? relay.id : ownId, service().host(),
                "→".equals(f.direction) ? WebSocketMessage.Direction.C2S : WebSocketMessage.Direction.S2C,
                f.opcode == 0x2 ? WebSocketMessage.Op.BINARY : WebSocketMessage.Op.TEXT,
                f.payload == null ? new byte[0] : f.payload, f.manuallyGenerated);
    }

    /** The connection this tab uses, if it is a proxy one; Send to Repeater carries it along. */
    WebSocketConnection attachedConnection() { return attached; }

    /** The chosen row's message as bytes, for Comparer and Decoder. */
    byte[] selectedPayload() {
        FrameState f = selectedFrame();
        return f == null || f.payload == null ? null : f.payload;
    }

    /** The service the tab's messages belong to. */
    HttpService serviceForTools() { return service(); }

    void copySelected() {
        byte[] p = selectedPayload();
        if (p == null) return;
        osertsuite.ui.MessageActions.clip(new String(p, StandardCharsets.UTF_8));
    }

    void saveSelected() {
        byte[] p = selectedPayload();
        if (p == null) return;
        JFileChooser fc = new osertsuite.ui.FileChooser();
        fc.setDialogTitle("Save selected text to file");
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try { java.nio.file.Files.write(fc.getSelectedFile().toPath(), p); }
        catch (IOException ex) {
            JOptionPane.showMessageDialog(this, I18n.t("Could not write the file: {0}", ex.getMessage()), I18n.t("Save selected text to file"), JOptionPane.ERROR_MESSAGE);
        }
    }

    void deleteSelected() {
        FrameState f = selectedFrame();
        if (f == null) return;
        model.frames.remove(f);
        model.fireTableDataChanged();
    }

    void clearHistory() {
        model.frames.clear();
        model.fireTableDataChanged();
        viewer.setMessage(service(), new HttpMessage(new byte[0]));
    }

    boolean hasSelection() { return selectedFrame() != null; }

    /**
     * Load a frame handed over from proxy history into the editor, as "send to
     * Repeater" does, so the operator can change it and send it again.
     */
    void loadFrame(WebSocketMessage m) {
        if (m == null) return;
        editor.setMessage(service(), new HttpMessage(m.payload() == null ? new byte[0] : m.payload()));
        sendOpcode = m.op == WebSocketMessage.Op.BINARY ? 0x2 : 0x1;
        refreshConnectionControls();
        if (direction.getItemCount() == 2) direction.setSelectedIndex(m.direction == WebSocketMessage.Direction.C2S ? 0 : 1);
    }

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
        /** A message generated by Repeater or injected: a manually generated message. */
        boolean manuallyGenerated;
        /** The connection the message rode, as the WebSocket ID column shows it; 0 when not known. */
        int connectionId;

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
        // Not when the tab is only being moved or kept off the strip: the connection belongs to the tool, not to the window.
        if (!hiddenByGroup && !osertsuite.ui.TabArranger.reparenting()) disconnect();
        super.removeNotify();
    }

    /** Connect now, blocking the calling thread; the tab's own button uses a worker. */
    void connectNow() {
        Asked a = begin();
        if (a != null) open(a);
    }

    /** Connect on a thread of its own. What is asked for after this, even at once, is what counts. */
    private void connect() {
        Asked a = begin();
        if (a == null) return;
        Thread t = new Thread(() -> open(a), "ws-connect");
        t.setDaemon(true);
        t.start();
    }

    // ---------------- send ----------------

    /** Send what the editor holds with the chosen type and direction. */
    void sendComposed() {
        byte[] payload = editor.bytes();
        int opcode = sendOpcode;
        boolean toServer = direction.getSelectedIndex() != 1;
        if (toServer) sendToServer(opcode, payload);
        else sendToClient(opcode, payload);
    }

    /** Send one frame towards the server. Returns false when there is no open connection. */
    boolean send(int opcode, byte[] payload) { return sendToServer(opcode, payload); }

    /** Send one frame towards the upstream server (or the attached relay). */
    boolean sendToServer(int opcode, byte[] payload) {
        byte[] p = payload == null ? new byte[0] : payload;
        WebSocketConnection relay = attached;
        if (relay != null) return inject(relay, true, opcode, p);
        try {
            // Written on the tab's writer thread, not here: a server that
            // stops reading fills the socket's buffers, and a write then
            // waits until it reads again, which may be never. On the event
            // thread that froze the whole suite.
            OutputStream o = out;
            if (o == null) throw new IOException("not connected");
            writer.execute(() -> {
                try { writeFrame(o, opcode, p); }
                catch (IOException e) {
                    String why = "Send failed: " + message(e);
                    // The reader tells the end: the server may have said why before it stopped taking messages.
                    onEdt(() -> { if (out == o) status.setText(why); });
                }
            });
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
            status.setText(I18n.t("Sending to client needs an attached live connection"));
            return false;
        }
        return inject(relay, false, opcode, p);
    }

    /**
     * Frames this tab injects into an attached proxy relay are written by one
     * thread of their own, in the order they were sent. The relay shares its
     * streams with its own pump, which holds a stream's lock while it writes; if
     * the server (or the browser) has stopped reading, that write never ends,
     * and a send made on the event thread would wait on the lock behind it and
     * freeze the whole window. The thread goes away when there is nothing to send.
     */
    private final java.util.concurrent.ExecutorService relayWriter = new java.util.concurrent.ThreadPoolExecutor(
            0, 1, 30, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(),
            r -> Thread.ofVirtual().name("ws-inject").unstarted(r));

    private boolean inject(WebSocketConnection relay, boolean toServer, int opcode, byte[] p) {
        if (!relay.isOpen()) {
            status.setText(I18n.t("Send failed: the connection is not open"));
            return false;
        }
        relayWriter.execute(() -> {
            injecting.set(Boolean.TRUE);
            try {
                if (toServer) relay.sendToServer(opcode, p); else relay.sendToClient(opcode, p);
            } catch (IOException e) {
                String why = "Send failed: " + message(e);
                onEdt(() -> status.setText(why));
                return;
            } finally {
                injecting.remove();
            }
            onEdt(() -> addFrame(toServer ? "→" : "←", opcode, p, true));
        });
        return true;
    }

    /** Close the connection from this side, or leave the attached relay. */
    public void disconnect() {
        synchronized (turn) { giveUp(); }
        onEdt(this::showDisconnected);
    }

    /** Leave the connection there is, and any that is being opened. Called with the turn held. */
    private void giveUp() {
        attempt++;
        closeQuietly(opening);
        opening = null;
        WebSocketConnection relay = attached;
        if (relay != null) {
            attached = null;
            // We don't close the proxy's own relay here; just stop attaching.
            if (following != null) ctx.wsStore().removeListener(following);
            following = null;
        } else {
            // The Close frame is written after any sends still queued, then the
            // socket is closed, all off the event thread. A server that has
            // stopped reading would hold that write for ever, so the socket is
            // closed anyway after a moment, which also ends the blocked write.
            Socket s = socket;
            OutputStream o = out;
            boolean wasConnected = connected;
            socket = null;
            in = null;
            out = null;
            connected = false;
            java.util.concurrent.Future<?> bye = writer.submit(() -> {
                try {
                    if (wasConnected && o != null) writeFrame(o, 0x8, new byte[]{0x03, (byte) 0xE8});
                } catch (Exception ignored) {
                    // The other side may already be gone; closing the socket still ends it.
                } finally {
                    closeQuietly(s);
                }
            });
            cutOff(s, bye);
        }
    }

    /** Give a socket two seconds to be closed, and then cut it off. */
    private static void cutOff(Socket s, java.util.concurrent.Future<?> closing) {
        Thread watch = new Thread(() -> {
            try { closing.get(2, java.util.concurrent.TimeUnit.SECONDS); }
            catch (Exception e) {
                // Closing a TLS socket waits for a write that is stuck in it, unless the socket is not to linger.
                try { if (s != null) s.setSoLinger(true, 0); } catch (IOException gone) { }
                closeQuietly(s);
            }
        }, "ws-disconnect");
        watch.setDaemon(true);
        watch.start();
    }

    /** A connection as it was asked for: what is set for the tab after that is not for this one. */
    private record Asked(int attempt, URI uri, List<String[]> headers, String subprotocols) {}

    /** Leave the connection there is, for one to the tab's URL; null when that is not one. */
    private Asked begin() {
        URI uri = webSocketUri(urlField.getText());
        if (uri == null) {
            onEdt(() -> status.setText(I18n.t("Enter a ws:// or wss:// URL with a host")));
            return null;
        }
        final int mine;
        synchronized (turn) {
            giveUp();   // any old connection first
            mine = attempt;
        }
        onEdt(() -> {
            if (!wanted(mine)) return;
            refreshConnectionControls();
            send.setEnabled(false);
            toggle.setEnabled(false);
        });
        return new Asked(mine, uri, handshakeExtraHeaders, handshakeSubprotocols);
    }

    private void open(Asked asked) {
        final int mine = asked.attempt();
        final URI uri = asked.uri();
        Socket opened = null;
        try {
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            boolean secure = "wss".equals(scheme);
            int port = uri.getPort() > 0 ? uri.getPort() : (secure ? 443 : 80);
            String hostName = uri.getHost();
            String connectHost = hostName.startsWith("[") && hostName.endsWith("]")
                    ? hostName.substring(1, hostName.length() - 1) : hostName;
            // "Drop out-of-scope requests" covers a WebSocket as it does any request.
            String gatePath = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            String refused = HttpClient.refusedReason(new HttpService(connectHost, port, secure),
                    new HttpMessage(("GET " + gatePath + " HTTP/1.1\r\nHost: " + connectHost + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)));
            if (refused != null) throw new java.io.IOException(refused);
            // The suite's own connect path: proxy, SOCKS, DNS overrides, TLS,
            // client certificates and SNI all come from here.
            opened = HttpClient.openSocket(new HttpService(connectHost, port, secure), 15_000, handshakeMs);
            synchronized (turn) {
                if (mine != attempt) { closeQuietly(opened); return; }
                opening = opened;
            }
            InputStream input = new BufferedInputStream(opened.getInputStream());
            OutputStream output = new BufferedOutputStream(opened.getOutputStream());

            String key = newKey();
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
            boolean defaultPort = port == (secure ? 443 : 80);
            String host = hostName + (defaultPort ? "" : ":" + port);

            // New WebSocket and Clone: extra headers and subprotocols go on the handshake.
            StringBuilder request = new StringBuilder();
            request.append("GET ").append(path).append(" HTTP/1.1\r\n");
            request.append("Host: ").append(host).append("\r\n");
            request.append("Upgrade: websocket\r\n");
            request.append("Connection: Upgrade\r\n");
            request.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
            request.append("Sec-WebSocket-Version: 13\r\n");
            if (!asked.subprotocols().isBlank()) {
                request.append("Sec-WebSocket-Protocol: ").append(asked.subprotocols()).append("\r\n");
            }
            for (String[] h : asked.headers()) {
                if (h.length >= 2 && !h[0].isBlank()) request.append(h[0].trim()).append(": ").append(h[1].trim()).append("\r\n");
            }
            request.append("\r\n");
            output.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
            output.flush();
            lastHandshakeRequest = request.toString();
            handshakeHost = connectHost;
            handshakePort = port;
            handshakeSecure = secure;
            handshakePath = path;

            String head;
            try { head = readHead(input); }
            catch (java.net.SocketTimeoutException e) { throw new IOException("the server did not answer the handshake"); }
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

            opened.setSoTimeout(0);
            synchronized (turn) {
                if (mine != attempt) { closeQuietly(opened); return; }
                opening = null;
                socket = opened;
                in = input;
                out = output;
            }
            int id = WebSocketConnection.nextId();
            onEdt(() -> {
                if (in != input) return;
                connected = true;
                ownId = id;
                refreshConnectionControls();
            });
            Thread reader = new Thread(() -> readLoop(input, output), "ws-reader");
            reader.setDaemon(true);
            reader.start();
        } catch (Exception e) {
            closeQuietly(opened);
            onEdt(() -> {
                if (!wanted(mine)) return;   // another was asked for meanwhile, or none
                connected = false;
                status.setText("Could not connect: " + message(e));
                refreshConnectionControls();
            });
        }
    }

    private boolean wanted(int mine) { synchronized (turn) { return mine == attempt; } }

    /** Read one connection to its end. Once the tab has left it, or has another, nothing of it reaches the tab. */
    private void readLoop(InputStream input, OutputStream output) {
        ByteArrayOutputStream partial = new ByteArrayOutputStream();
        int partialOpcode = -1;
        try {
            WebSocketFrame f;
            while ((f = WebSocketFrame.read(input)) != null && in == input) {
                switch (f.opcode) {
                    case 0x0 -> {
                        if (partialOpcode >= 0) {
                            if ((long) partial.size() + f.payload.length > MAX_MESSAGE) {
                                // A message whose fragments add up past the limit is not held: close as RFC 6455 says (1009, too big).
                                try { writeFrame(output, 0x8, new byte[]{0x03, (byte) 0xF1}); } catch (IOException ignored) { }
                                ended(input, "Closed (1009 message too big)");
                                return;
                            }
                            partial.writeBytes(f.payload);
                            if (f.fin) {
                                emit(input, partialOpcode, partial.toByteArray());
                                partial.reset();
                                partialOpcode = -1;
                            }
                        }
                    }
                    case 0x1, 0x2 -> {
                        if (f.fin) {
                            emit(input, f.opcode, f.payload);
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
                        emit(input, 0x8, f.payload);
                        try { writeFrame(output, 0x8, f.payload); } catch (IOException ignored) { }
                        ended(input, why);
                        return;
                    }
                    case 0x9 -> {
                        try { writeFrame(output, 0xA, f.payload); } catch (IOException ignored) { }
                    }
                    default -> {
                        // Pong, and any opcode the server should not have sent, is shown as it came.
                    }
                }
            }
            ended(input, "Connection closed");
        } catch (Exception e) {
            ended(input, "Connection lost: " + message(e));
        }
    }

    private void emit(InputStream from, int opcode, byte[] payload) { onEdt(() -> { if (in == from) addFrame("←", opcode, payload, false); }); }
    private void ended(InputStream from, String why) { onEdt(() -> { if (in == from) ended(why); }); }

    private void addFrame(String direction, int opcode, byte[] payload, boolean manuallyGenerated) {
        FrameState f = new FrameState(direction, opcode, System.currentTimeMillis(),
                payload == null ? new byte[0] : payload, manuallyGenerated);
        WebSocketConnection relay = attached;
        f.connectionId = relay != null ? relay.id : ownId;
        model.frames.add(f);
        long held = 0;
        for (FrameState k : model.frames) held += k.payload == null ? 0 : k.payload.length;
        int row = model.frames.size() - 1;
        model.fireTableRowsInserted(row, row);   // the row that is selected stays selected
        int old = 0;
        while (row - old > 0 && (row - old + 1 > MAX_FRAMES || held > MAX_HISTORY_BYTES)) {
            FrameState gone = model.frames.get(old++);
            held -= gone.payload == null ? 0 : gone.payload.length;
        }
        if (old > 0) {
            model.frames.subList(0, old).clear();
            model.fireTableRowsDeleted(0, old - 1);
            row -= old;
        }
        int view = row < 0 ? -1 : table.convertRowIndexToView(row);
        if (view >= 0) table.scrollRectToVisible(table.getCellRect(view, 0, true));
        // Automatically select the next message that is received in the history table.
        if (nextReceived.isSelected() && "←".equals(direction) && view >= 0) table.setRowSelectionInterval(view, view);
    }

    private void writeFrame(OutputStream o, int opcode, byte[] payload) throws IOException {
        synchronized (writeLock) {
            o.write(WebSocketFrame.encode(true, opcode, payload == null ? new byte[0] : payload, true));
            o.flush();
        }
    }

    private void ended(String why) {
        connected = false;
        closeSocket();
        status.setText(why);
        onEdt(this::refreshConnectionControls);
    }

    private void showDisconnected() { refreshConnectionControls(); }

    private void closeSocket() {
        Socket s = socket;
        socket = null;
        in = null;
        out = null;
        if (s == null) return;
        // Off the event thread, as a write may be stuck in it.
        java.util.concurrent.FutureTask<Void> closing = new java.util.concurrent.FutureTask<>(() -> closeQuietly(s), null);
        Thread t = new Thread(closing, "ws-close");
        t.setDaemon(true);
        t.start();
        cutOff(s, closing);
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    // ---------------- WebSocket ID header ----------------

    /** Live proxy connections to attach to, ordered. */
    /** Attach to a live proxy relay: frames are injected into it; used by Send to Repeater. */
    void attachLive(WebSocketConnection c) {
        if (c == null) return;
        synchronized (turn) {
            giveUp();
            attached = c;
        }
        useHandshakeOf(c);   // for a connection of the tab's own to the same place, once it has left this one
        ownId = 0;
        follow(c);
        onEdt(this::refreshConnectionControls);
    }

    private WebSocketStore.Listener following;

    /** Set while this tab injects a frame, so the copy the relay records is not shown twice. */
    private final ThreadLocal<Boolean> injecting = new ThreadLocal<>();

    /**
     * Show every message on an attached connection in History:
     * the browser's and the server's as well as this tab's own, until the
     * tab leaves that connection.
     */
    private void follow(WebSocketConnection c) {
        WebSocketStore store = ctx.wsStore();
        if (store == null) return;
        store.addListener(following = new WebSocketStore.Listener() {
            @Override public void messageAdded(WebSocketMessage m) {
                if (attached != c) return;
                if (m.connectionId != c.id || Boolean.TRUE.equals(injecting.get())) return;
                if (m.op != WebSocketMessage.Op.TEXT && m.op != WebSocketMessage.Op.BINARY) return;
                int opcode = m.op == WebSocketMessage.Op.TEXT ? 1 : 2;
                byte[] p = m.payload();
                String dir = m.direction == WebSocketMessage.Direction.C2S ? "→" : "←";
                onEdt(() -> { if (attached == c) addFrame(dir, opcode, p, false); });
            }
        });
    }

    /** Open the connection again: the same URL and handshake, as a new connection of this tab's own. */
    void reconnectNow() {
        WebSocketConnection relay = attached;
        if (relay != null && relay.isOpen()) { refreshConnectionControls(); return; }
        attached = null;
        if (webSocketUri(urlField.getText()) == null) { refreshConnectionControls(); selectWebSocket(); return; }
        connect();
    }

    /** Take a proxy connection's URL and headers for this tab's own connections, as Clone does. */
    private void useHandshakeOf(WebSocketConnection c) {
        urlField.setText(c.webSocketUrl());
        handshakeSubprotocols = "";   // those of the connection before are not this one's
        List<String[]> extra = new ArrayList<>();
        HttpMessage h = c.handshakeRequest();
        if (h != null) {
            String head = new String(h.raw(), StandardCharsets.ISO_8859_1);
            int end = head.indexOf("\r\n\r\n");
            String[] lines = (end < 0 ? head : head.substring(0, end)).split("\r\n");
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0) continue;
                String name = lines[i].substring(0, colon).trim(), value = lines[i].substring(colon + 1).trim();
                String n = name.toLowerCase(Locale.ROOT);
                // The connect step writes these itself; the rest (cookies, origin, protocols) are kept.
                if (n.equals("host") || n.equals("upgrade") || n.equals("connection") || n.equals("sec-websocket-key")
                        || n.equals("sec-websocket-version") || n.equals("sec-websocket-extensions") || n.equals("content-length")) continue;
                if (n.equals("sec-websocket-protocol")) { handshakeSubprotocols = value; continue; }
                extra.add(new String[]{name, value});
            }
        }
        handshakeExtraHeaders = extra;
    }

    /** Reflect the connection, or none, in the header line and the send row. */
    private void refreshConnectionControls() {
        WebSocketConnection relay = attached;
        boolean open = isConnected();
        String url = urlField.getText().trim();
        boolean known = webSocketUri(url) != null;
        int id = relay != null ? relay.id : ownId;
        idLabel.setText("WebSocket ID:" + (known ? " " + (id > 0 ? id + " : " : "") + shownUrl(url) : ""));
        idLabel.setToolTipText(known ? url : null);
        toggle.setOn(open);
        toggle.setEnabled(known);
        send.setEnabled(open);
        reconnect.setVisible(known && !open);
        nextReceived.setEnabled(open);
        if (known && direction.getItemCount() == 0) {
            direction.addItem("To server");
            direction.addItem("To client");
        } else if (!known && direction.getItemCount() > 0) {
            direction.removeAllItems();
        }
        direction.setEnabled(known);
        revalidate();
        repaint();
    }

    /** The URL as the header shows it: the http form the handshake was made with. */
    private static String shownUrl(String ws) {
        // The address without its query ("https://host/socket.io/").
        int q = ws.indexOf('?');
        if (q >= 0) ws = ws.substring(0, q);
        String low = ws.toLowerCase(Locale.ROOT);
        if (low.startsWith("wss://")) return "https://" + ws.substring(6);
        if (low.startsWith("ws://")) return "http://" + ws.substring(5);
        return ws;
    }

    /**
     * The pencil: "Select WebSocket". A list of the
     * connections seen, with New WebSocket, Clone, and Attach (Reconnect when
     * the chosen one has closed).
     */
    void selectWebSocket() {
        Window window = SwingUtilities.getWindowAncestor(this);
        JDialog dlg = new JDialog(window, I18n.t("Select WebSocket"), JDialog.ModalityType.APPLICATION_MODAL);
        List<WebSocketConnection> rows = new ArrayList<>(WebSocketConnection.seen());
        java.util.Collections.reverse(rows);
        java.time.format.DateTimeFormatter when = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss d MMM yyyy");
        javax.swing.table.AbstractTableModel m = new javax.swing.table.AbstractTableModel() {
            final String[] cols = {"WebSocket ID", "Source", "Time", "Connected", "URL"};
            @Override public int getRowCount() { return rows.size(); }
            @Override public int getColumnCount() { return cols.length; }
            @Override public String getColumnName(int c) { return cols[c]; }
            @Override public Object getValueAt(int r, int c) {
                WebSocketConnection w = rows.get(r);
                return switch (c) {
                    case 0 -> w.id;
                    case 1 -> "Proxy";
                    case 2 -> java.time.Instant.ofEpochMilli(w.created).atZone(java.time.ZoneId.systemDefault()).format(when);
                    case 3 -> w.isOpen() ? "\u2713" : "";
                    default -> shownUrl(w.webSocketUrl());
                };
            }
        };
        JTable list = new JTable(m);
        Ui.styleTable(list);
        Ui.distributeWidths(list, 110, 90, 180, 100, 420);
        list.getColumnModel().getColumn(3).setCellRenderer(new javax.swing.table.DefaultTableCellRenderer() {
            { setHorizontalAlignment(CENTER); }
        });

        JButton cancel = Ui.button(I18n.t("Cancel")), fresh = Ui.button(I18n.t("New WebSocket")), clone = Ui.button(I18n.t("Clone")), attach = Ui.button(I18n.t("Attach"));
        Runnable refresh = () -> {
            int r = list.getSelectedRow();
            WebSocketConnection w = r < 0 ? null : rows.get(r);
            clone.setEnabled(w != null);
            attach.setText(w != null && !w.isOpen() ? "Reconnect" : "Attach");
            attach.setEnabled(w != null);
        };
        list.getSelectionModel().addListSelectionListener(e -> refresh.run());
        refresh.run();
        cancel.addActionListener(e -> dlg.dispose());
        fresh.addActionListener(e -> { dlg.dispose(); newWebSocket(); });
        clone.addActionListener(e -> {
            int r = list.getSelectedRow();
            if (r < 0) return;
            dlg.dispose();
            disconnect();
            attached = null;
            useHandshakeOf(rows.get(r));
            connect();
        });
        attach.addActionListener(e -> {
            int r = list.getSelectedRow();
            if (r < 0) return;
            WebSocketConnection w = rows.get(r);
            dlg.dispose();
            if (w.isOpen()) attachLive(w);
            else {
                disconnect();
                attached = null;
                useHandshakeOf(w);
                connect();
            }
        });

        JLabel note = Ui.label(I18n.t("Select a WebSocket to attach to or create a new one."));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        buttons.setOpaque(false);
        buttons.add(cancel); buttons.add(fresh); buttons.add(clone); buttons.add(attach);
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBorder(Ui.pad(14, 14, 14, 14));
        root.add(note, BorderLayout.NORTH);
        root.add(Ui.scroll(list), BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        dlg.setContentPane(root);
        dlg.setSize(Ui.tall(900), Ui.tall(560));
        dlg.setLocationRelativeTo(window);
        dlg.setVisible(true);
    }

    /** "New WebSocket": a connection of this tab's own, to a URL and with the handshake headers given. */
    private void newWebSocket() {
        String start = urlField.getText().isBlank() ? suggestedUrl : urlField.getText();
        JTextField wsUrl = Ui.field(start == null || start.isBlank() ? "wss://" : start);
        // A line for each: a value may have commas in it, as User-Agent and Accept-Language do.
        JTextArea extra = new JTextArea(joinHeaders(handshakeExtraHeaders), 4, 48);
        extra.setFont(Ui.MONO);
        JTextField protocols = Ui.field(handshakeSubprotocols);
        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.add(Ui.label("URL"));
        form.add(wsUrl);
        form.add(Ui.label(I18n.t("Extra handshake headers (Name: value, one to a line)")));
        form.add(Ui.scroll(extra));
        form.add(Ui.label(I18n.t("Sec-WebSocket-Protocol (comma-separated)")));
        form.add(protocols);
        for (Component c : form.getComponents()) ((JComponent) c).setAlignmentX(LEFT_ALIGNMENT);
        Object[] options = {"Cancel", "Connect"};
        int chosen = JOptionPane.showOptionDialog(this, form, I18n.t("New WebSocket"), JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[1]);
        if (chosen != 1) return;
        if (webSocketUri(wsUrl.getText()) == null) {
            JOptionPane.showMessageDialog(this, I18n.t("Enter a ws:// or wss:// URL."), I18n.t("New WebSocket"), JOptionPane.WARNING_MESSAGE);
            return;
        }
        disconnect();
        attached = null;
        urlField.setText(wsUrl.getText().trim());
        handshakeExtraHeaders = parseExtraHeaders(extra.getText());
        handshakeSubprotocols = protocols.getText().trim();
        connect();
    }

    private static List<String[]> parseExtraHeaders(String text) {
        List<String[]> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        for (String part : text.split("\\R")) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            out.add(new String[]{part.substring(0, colon).trim(), part.substring(colon + 1).trim()});
        }
        return out;
    }

    private static String joinHeaders(List<String[]> headers) {
        StringBuilder b = new StringBuilder();
        for (String[] h : headers) {
            if (b.length() > 0) b.append('\n');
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
        return Base64.getEncoder().encodeToString(Digests.of("SHA-1", (key + GUID).getBytes(StandardCharsets.US_ASCII)));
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

    private final class HistoryModel extends AbstractTableModel {
        private final String[] columns = {"Message", "Direction", "Manual", "Length", "Time", "WebSocket ID"};
        private final List<FrameState> frames = new ArrayList<>();
        private final java.time.format.DateTimeFormatter when = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss d MMM yyyy");

        @Override public int getRowCount() { return frames.size(); }
        @Override public int getColumnCount() { return columns.length; }
        @Override public String getColumnName(int c) { return columns[c]; }
        @Override public Class<?> getColumnClass(int c) { return c == 3 ? Integer.class : String.class; }

        @Override public Object getValueAt(int r, int c) {
            FrameState f = frames.get(r);
            byte[] payload = f.payload == null ? new byte[0] : f.payload;
            return switch (c) {
                case 0 -> preview(payload);
                case 1 -> f.direction;
                case 2 -> f.manuallyGenerated ? "\u2713" : "";
                case 3 -> payload.length;
                case 4 -> java.time.Instant.ofEpochMilli(f.time).atZone(java.time.ZoneId.systemDefault()).format(when);
                default -> f.connectionId > 0 ? String.valueOf(f.connectionId) : "";
            };
        }

        private String preview(byte[] payload) {
            if (payload.length == 0) return "";
            if (isText(payload)) {
                String text = new String(payload, StandardCharsets.UTF_8)
                        .replace("\r", " ")
                        .replace("\n", " ")
                        .replace("\t", " ");
                return text.length() > 140 ? text.substring(0, 139) + "\u2026" : text;
            }
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < Math.min(payload.length, 24); i++) {
                hex.append(String.format("%02X ", payload[i]));
            }
            return hex.toString().trim() + (payload.length > 24 ? " \u2026" : "");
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
