package opensuite.websocket;

import opensuite.core.*;
import opensuite.proxy.WebSocketConnection;
import opensuite.ui.*;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Proxy > WebSockets history, laid out in order: the filter bar, a
 * table of every message relayed, and the chosen message below with the
 * Inspector and Notes beside it. Messages are held and edited in Proxy >
 * Intercept, and sent again from Repeater.
 */
public class WebSocketsPanel extends JPanel {

    private final SuiteContext ctx;
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final TableRowSorter<Model> sorter = new NumberSorter<>(model);
    private final MessageEditor viewer;
    private final WsHistoryFilter filter = new WsHistoryFilter();
    private final JButton filterButton = Ui.filterButton();
    private final JCheckBox filterOn = Ui.switchBox("Filter on", true);

    public WebSocketsPanel(SuiteContext ctx) {
        super(new BorderLayout());
        this.ctx = ctx;
        filter.scope = ctx.scope();
        // The hotkeys reach this panel's row menu like any other.
        putClientProperty(Hotkeys.MENU, (java.util.function.Supplier<JPopupMenu>) this::rowMenu);
        ctx.wsStore().addListener(new WebSocketStore.Listener() {
            @Override public void messageAdded(WebSocketMessage m) {
                if (shown(m)) SwingUtilities.invokeLater(() -> model.add(m));
            }
            @Override public void messageRemoved(WebSocketMessage m) {
                SwingUtilities.invokeLater(() -> model.remove(m));
            }
            @Override public void reloaded(List<WebSocketMessage> all) {
                SwingUtilities.invokeLater(() -> model.reload(all));
            }
        });
        model.reload(ctx.wsStore().all());

        viewer = new MessageEditor(ctx, MessageEditor.REQUEST | MessageEditor.RESPONSE, false);
        viewer.setTitle("Message");
        viewer.setHeaderless();
        viewer.setCharset(StandardCharsets.UTF_8);
        viewer.keepInspectorClosed();
        // Send to Repeater from the message pane, its menu or Ctrl+R, opens a WebSocket tab, as from a row.
        viewer.setSendToRepeater(this::sendToRepeater);

        Ui.styleTable(table);
        table.setRowSorter(sorter);
        sorter.setSortKeys(List.of(new RowSorter.SortKey(0, SortOrder.ASCENDING)));
        // #, URL, Direction, Edited, Length, Notes, TLS, Time, Listener port, WebSocket ID: the column proportions.
        Ui.distributeWidths(table, 82, 450, 224, 120, 150, 224, 90, 180, 180, 210);
        table.getColumnModel().getColumn(2).setCellRenderer(new DirectionCell());
        DefaultTableCellRenderer left = new DefaultTableCellRenderer();
        left.setHorizontalAlignment(SwingConstants.LEFT);
        for (int c : new int[]{0, 4, 8, 9}) table.getColumnModel().getColumn(c).setCellRenderer(left);
        RowSelection.watch(table, model::at, this::showSelected);
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { maybeMenu(e); }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { maybeMenu(e); }
            private void maybeMenu(java.awt.event.MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                int row = table.rowAtPoint(e.getPoint());
                if (row >= 0 && !table.isRowSelected(row)) table.setRowSelectionInterval(row, row);
                if (table.getSelectedRow() >= 0) rowMenu().show(table, e.getX(), e.getY());
            }
        });

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, Ui.scroll(table), viewer);
        split.setDividerSize(1);
        split.setBorder(null);
        Ui.balance(split, 0.38);

        JPanel content = new JPanel(new BorderLayout());
        content.add(filterBar(), BorderLayout.NORTH);
        content.add(split, BorderLayout.CENTER);

        // Until a message has been seen the page says so.
        JButton open = Ui.primaryButton("Open browser", "Launch a browser routed through the proxy");
        open.addActionListener(e -> {
            for (Frame f : Frame.getFrames()) if (f instanceof SuiteFrame sf) { sf.launchBrowserPublic(); break; }
        });
        CardLayout cards = new CardLayout();
        JPanel body = new JPanel(cards);
        body.add(EmptyState.of(EmptyState.art(0.77), 33, "WebSockets history is empty",
                "The history of all WebSocket traffic between Open Suite's browser and your target applications. A WebSocket is a long-lived connection used for streaming data and other asynchronous traffic.",
                325, Theme.BG, EmptyState.learnMore(), open), "empty");
        body.add(content, "content");
        Runnable sync = () -> cards.show(body, model.all.isEmpty() ? "empty" : "content");
        model.addTableModelListener(e -> sync.run());
        sync.run();
        add(body, BorderLayout.CENTER);

        // Told from any thread (a project restore has one of its own); the row filter
        // is the table's, so it changes on the event thread only.
        ctx.addScopeListener(() -> {
            Runnable refilter = () -> { filter.scope = ctx.scope(); applyFilter(); };
            if (SwingUtilities.isEventDispatchThread()) refilter.run(); else SwingUtilities.invokeLater(refilter);
        });
        applyFilter();
    }

    /** The history table, for saving and restoring its custom columns. */
    public JTable table() { return table; }

    /** How a custom column gets the message behind one row: WebSocket column scripts, run on the message. */
    public opensuite.ui.ColumnRows rows() {
        return new opensuite.ui.ColumnRows() {
            @Override public Object key(int row) { return model.at(row); }
            @Override public opensuite.script.api.HttpRequestResponse message(int row) { return null; }
            @Override public opensuite.script.ScriptKind kind() { return opensuite.script.ScriptKind.WS_COLUMN; }
            @Override public opensuite.script.ColumnRun.Result run(Object fn, int row, opensuite.script.api.Utilities u) {
                WebSocketMessage m = model.at(row);
                return m == null ? null : opensuite.script.ColumnRun.value((opensuite.script.WsColumnFn) fn,
                        opensuite.script.api.WebSocketMessage.of(m), u);
            }
        };
    }

    /** Only messages a person sends and reads: text and binary. */
    private static boolean shown(WebSocketMessage m) {
        return m.op == WebSocketMessage.Op.TEXT || m.op == WebSocketMessage.Op.BINARY;
    }

    // ---------------- filter bar ----------------

    private JPanel filterBar() {
        filterButton.addActionListener(e -> new WsFilterDialog(SwingUtilities.getWindowAncestor(this), filter, this::applyFilter).setVisible(true));
        JTextField search = Ui.searchField(22);
        search.setToolTipText("Search the messages");
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            void changed() { filter.quickSearch = search.getText(); applyFilter(); }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { changed(); }
        });
        filterOn.setToolTipText("Apply the filter settings to the history");
        filterOn.addActionListener(e -> applyFilter());
        JButton help = Glyphs.button(Glyphs.help(), "About the WebSockets history", () -> JOptionPane.showMessageDialog(this,
                "All WebSocket messages that have passed through the proxy.\nClick the filter bar to choose which messages are shown.",
                "WebSockets history", JOptionPane.INFORMATION_MESSAGE));
        JButton kebab = Glyphs.menuButton("Table layout and custom columns", () -> TableLayoutMenu.build(table, rows()));
        if (Ui.fontGrowth() > 0) {
            int h = search.getPreferredSize().height;
            for (JComponent c : new JComponent[]{ filterOn, help, kebab }) {
                c.setPreferredSize(new Dimension(c.getPreferredSize().width, Math.min(h, c.getPreferredSize().height)));
            }
        }
        return Ui.filterBar(filterButton, search, filterOn, help, kebab);
    }

    private void applyFilter() {
        boolean on = filterOn.isSelected();
        sorter.setRowFilter(new RowFilter<>() {
            @Override public boolean include(Entry<? extends Model, ? extends Integer> e) {
                WebSocketMessage m = model.at(e.getIdentifier());
                if (!on) return filter.quickSearch.isBlank() || quick(m);
                return filter.test(m);
            }
        });
        filterButton.setText("Filter settings: " + (on ? filter.summary() : "Showing all items"));
    }

    private boolean quick(WebSocketMessage m) {
        WsHistoryFilter q = new WsHistoryFilter();
        q.quickSearch = filter.quickSearch;
        return q.test(m);
    }

    // ---------------- the chosen message ----------------

    private WebSocketMessage selected() {
        int r = table.getSelectedRow();
        return r < 0 ? null : model.at(table.convertRowIndexToModel(r));
    }

    private List<WebSocketMessage> selectedAll() {
        List<WebSocketMessage> out = new ArrayList<>();
        for (int r : table.getSelectedRows()) {
            WebSocketMessage m = model.at(table.convertRowIndexToModel(r));
            if (m != null) out.add(m);
        }
        return out;
    }

    private void showSelected() {
        WebSocketMessage m = selected();
        viewer.setMessage(service(m), new HttpMessage(m == null ? new byte[0] : m.payload()));
    }

    private static HttpService service(WebSocketMessage m) {
        if (m == null || m.url().isEmpty()) return null;
        try {
            java.net.URI u = java.net.URI.create(m.url());
            boolean tls = "https".equalsIgnoreCase(u.getScheme());
            return new HttpService(u.getHost(), u.getPort() > 0 ? u.getPort() : tls ? 443 : 80, tls);
        } catch (Exception e) {
            return null;
        }
    }

    private static String path(WebSocketMessage m) {
        try { String p = java.net.URI.create(m.url()).getRawPath(); return p == null || p.isEmpty() ? "/" : p; }
        catch (Exception e) { return "/"; }
    }

    // ---------------- row menu ----------------

    /** The right-click menu on a row, with its items in order. */
    JPopupMenu rowMenu() {
        JPopupMenu menu = new JPopupMenu();
        WebSocketMessage first = selected();
        if (first == null) return menu;
        List<WebSocketMessage> sel = selectedAll();

        JLabel title = new JLabel(Ui.truncate(first.url(), 60));
        title.setFont(Ui.BOLD);
        title.setForeground(Theme.TEXT);
        title.setBorder(Ui.pad(3, 29, 3, 10));
        title.setAlignmentX(Component.CENTER_ALIGNMENT);
        title.setMaximumSize(new Dimension(Integer.MAX_VALUE, title.getPreferredSize().height));
        menu.add(title);
        menu.addSeparator();

        HttpService svc = service(first);
        item(menu, "Add to scope", null, Glyphs.plusRing(17, Theme.TEXT), () -> {
            for (WebSocketMessage m : sel) { HttpService s = service(m); if (s != null) ctx.scope().includeUrl(s, path(m), false); }
            ctx.scopeChanged();
        }).setEnabled(svc != null);
        menu.addSeparator();

        item(menu, "Send to Repeater", "Ctrl+R", null, this::sendToRepeater);
        item(menu, "Send to Comparer", null, null, () -> ctx.sendTo("comparer", svc, new HttpMessage(first.payload()), null, null));
        item(menu, "Send to Decoder", null, null, () -> ctx.sendTo("decoder", svc, new HttpMessage(first.payload()), null, null));
        menu.addSeparator();

        JMenu eng = sub("Engagement tools");
        for (String t : ctx.sinkNames()) if (Engagement.isEngagement(t)) {
            WebSocketConnection c = connection(first);
            HttpMessage handshake = c == null ? null : c.handshakeRequest();
            item(eng, Engagement.label(t), null, null, () -> ctx.sendTo(t, svc, handshake == null ? null : handshake.copy(), null, null))
                    .setEnabled(handshake != null && svc != null);
        }
        if (eng.getItemCount() == 0) eng.setEnabled(false);
        menu.add(eng);
        menu.addSeparator();

        item(menu, "Add notes", null, Glyphs.note(17, Theme.TEXT), () -> {
            String v = JOptionPane.showInputDialog(table, "Notes:", first.notes());
            if (v != null) { for (WebSocketMessage m : sel) m.setNotes(v); model.fireTableDataChanged(); }
        });
        JMenu highlight = sub("Highlight");
        for (String[] c : HIGHLIGHTS) {
            JMenuItem mi = new JMenuItem(Untrusted.text(svc == null ? first.host : svc.host()));
            mi.setFont(Ui.PLAIN);
            if (!c[0].isEmpty()) { mi.setOpaque(true); mi.setBackground(Color.decode(c[0])); }
            else mi.setBorder(BorderFactory.createDashedBorder(Theme.BORDER));
            mi.addActionListener(e -> { for (WebSocketMessage m : sel) m.setHighlight(c[1].equals("none") ? "" : c[1]); model.fireTableDataChanged(); });
            highlight.add(mi);
        }
        menu.add(highlight);
        menu.addSeparator();

        item(menu, "Copy", "Ctrl+C", Glyphs.copy(17, Theme.TEXT), () -> clip(new String(first.payload(), StandardCharsets.UTF_8)));
        item(menu, "Save selected text to file", null, Glyphs.save(17, Theme.TEXT), () -> save(first));
        item(menu, "Delete item", null, Glyphs.trash(17, Theme.TEXT), () -> { for (WebSocketMessage m : sel) ctx.wsStore().remove(m); });
        menu.addSeparator();
        item(menu, "Clear history", null, null, () -> {
            if (JOptionPane.showConfirmDialog(table, "Clear the entire WebSockets history?", "Clear history",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION) {
                ctx.wsStore().clear();
                model.reload(List.of());
            }
        });
        menu.addSeparator();
        item(menu, "Show new history window", null, null, this::newHistoryWindow);
        menu.addSeparator();
        item(menu, "Copy URL", null, Glyphs.copy(17, Theme.TEXT), () -> {
            StringBuilder sb = new StringBuilder();
            for (WebSocketMessage m : sel) sb.append(m.url()).append('\n');
            clip(sb.toString().trim());
        });
        menu.addSeparator();
        item(menu, "Proxy history documentation", null, null, () -> Unbuilt.openProject(table));
        return menu;
    }

    private static final String[][] HIGHLIGHTS = {{"", "none"}, {"#ff6b6b", "red"}, {"#ffa94d", "orange"}, {"#ffe066", "yellow"},
            {"#8ce99a", "green"}, {"#66d9e8", "cyan"}, {"#74c0fc", "blue"}, {"#faa2c1", "pink"}, {"#e599f7", "magenta"}, {"#ced4da", "grey"}};

    private static Color highlightColour(String name) {
        for (String[] c : HIGHLIGHTS) if (c[1].equals(name) && !c[0].isEmpty()) return Color.decode(c[0]);
        return null;
    }

    private WebSocketConnection connection(WebSocketMessage m) {
        for (WebSocketConnection c : WebSocketConnection.seen()) if (c.id == m.connectionId) return c;
        return null;
    }

    /** Send the message to Repeater: a WebSocket tab for its connection, with the message ready to send again. */
    private void sendToRepeater() {
        WebSocketMessage m = selected();
        if (m == null) return;
        // A closed connection still goes along, so the tab shows its address and offers Reconnect.
        ctx.sendFrame("repeater", m, connection(m));
    }

    private void save(WebSocketMessage m) {
        JFileChooser fc = new JFileChooser();
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try { java.nio.file.Files.write(fc.getSelectedFile().toPath(), m.payload()); }
        catch (java.io.IOException ex) { JOptionPane.showMessageDialog(this, "Could not save: " + ex.getMessage()); }
    }

    private void newHistoryWindow() {
        JFrame f = new JFrame("WebSockets history");
        f.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        f.setContentPane(new WebSocketsPanel(ctx));
        f.setSize(1100, 700);
        f.setLocationRelativeTo(this);
        f.setVisible(true);
    }

    private static void clip(String s) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
    }

    private static JMenu sub(String text) {
        JMenu m = new JMenu(text);
        m.setFont(Ui.PLAIN);
        return m;
    }

    private JMenuItem item(JComponent menu, String label, String hotkey, Icon mark, Runnable action) {
        JMenuItem mi = mark == null ? new JMenuItem(label) : new GutterMenuItem(label, mark);
        mi.setFont(Ui.PLAIN);
        KeyStroke stroke = hotkey == null ? null : Hotkeys.keyStroke(hotkey);
        if (stroke != null) mi.setAccelerator(stroke);
        mi.addActionListener(e -> action.run());
        menu.add(mi);
        return mi;
    }

    // ---------------- table ----------------

    /** The Direction column: an arrow, then "To server" or "To client". */
    private static final class DirectionCell extends DefaultTableCellRenderer {
        private final Icon toServer = Glyphs.arrow(13, Theme.TEXT, 0), toClient = Glyphs.arrow(13, Theme.TEXT, 3);
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int row, int col) {
            super.getTableCellRendererComponent(t, v, sel, focus, row, col);
            boolean server = "To server".equals(v);
            setIcon(server ? toServer : toClient);
            setIconTextGap(6);
            return this;
        }
    }

    private final class Model extends AbstractTableModel {
        private final String[] cols = {"#", "URL", "Direction", "Edited", "Length", "Notes", "TLS", "Time", "Listener port", "WebSocket ID"};
        final List<WebSocketMessage> all = new ArrayList<>();
        private final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss d MMM yyyy");

        void add(WebSocketMessage m) { all.add(m); fireTableRowsInserted(all.size() - 1, all.size() - 1); }
        void remove(WebSocketMessage m) { if (all.remove(m)) fireTableDataChanged(); }
        void reload(List<WebSocketMessage> list) {
            all.clear();
            for (WebSocketMessage m : list) if (shown(m)) all.add(m);
            fireTableDataChanged();
        }
        WebSocketMessage at(int r) { return r >= 0 && r < all.size() ? all.get(r) : null; }
        @Override public int getRowCount() { return all.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) {
            return switch (c) { case 0, 4, 8, 9 -> Integer.class; case 3, 6 -> Boolean.class; default -> String.class; };
        }
        @Override public Object getValueAt(int r, int c) {
            WebSocketMessage m = all.get(r);
            return switch (c) {
                case 0 -> r + 1;
                case 1 -> m.url().isEmpty() ? m.host : m.url();
                case 2 -> m.direction == WebSocketMessage.Direction.C2S ? "To server" : "To client";
                case 3 -> m.edited;
                case 4 -> m.length();
                case 5 -> m.notes();
                case 6 -> m.tls();
                case 7 -> time.format(new Date(m.time));
                case 8 -> m.listenerPort() == 0 ? null : m.listenerPort();
                default -> m.connectionId;
            };
        }
    }

    /** A highlighted message's row takes its colour, as the HTTP history's does. */
    @Override public void addNotify() {
        super.addNotify();
        for (int c = 0; c < table.getColumnCount(); c++) {
            javax.swing.table.TableCellRenderer base = table.getColumnModel().getColumn(c).getCellRenderer();
            if (base == null) base = table.getDefaultRenderer(model.getColumnClass(c));
            javax.swing.table.TableCellRenderer inner = base;
            if (inner instanceof Tinted) continue;
            table.getColumnModel().getColumn(c).setCellRenderer(new Tinted(inner));
        }
    }

    private final class Tinted implements javax.swing.table.TableCellRenderer {
        private final javax.swing.table.TableCellRenderer inner;
        Tinted(javax.swing.table.TableCellRenderer inner) { this.inner = inner; }
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus, int row, int col) {
            Component c = inner.getTableCellRendererComponent(t, v, sel, focus, row, col);
            if (!sel) {
                WebSocketMessage m = model.at(t.convertRowIndexToModel(row));
                Color h = m == null ? null : highlightColour(m.highlight());
                if (h != null) { c.setBackground(h); if (c instanceof JComponent j) j.setOpaque(true); }
            }
            return c;
        }
    }
}
