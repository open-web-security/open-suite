package osertsuite.ui;


import osertsuite.i18n.I18n;
import osertsuite.core.ClipboardHistory;

import javax.swing.*;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Paste from history: the box Ctrl+Shift+V opens from a message editor that can
 * be typed in. Under a search field it lists the text recently copied, cut or
 * pasted in the editors, newest first. Typing narrows the list, Up and Down move
 * through it, and Enter or a click pastes the entry in place of the selection as
 * one undo step; the entry pasted goes on the clipboard and to the top of the
 * list. Escape, or a click anywhere else, closes the box.
 *
 * <p>The box is drawn inside the window at the top, not as a window of its own,
 * so a desktop that keeps uninvited windows underneath cannot hide it. Entries
 * are drawn by hand as plain text: copied text comes from the sites being tested
 * and is never read as markup.
 */
public final class PasteHistory {
    private PasteHistory() {}

    /** The layered pane's property holding the box open in it. */
    private static final String OPEN = "osertsuite.pasteHistory";

    /** Put what is on the system clipboard now in the history, when it is text. */
    public static void recordClipboard() {
        try {
            java.awt.datatransfer.Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
            if (cb.isDataFlavorAvailable(DataFlavor.stringFlavor) && cb.getData(DataFlavor.stringFlavor) instanceof String s)
                ClipboardHistory.shared().add(s);
        } catch (Exception ignored) {
            // No clipboard, or another program holds it at this moment: there is nothing to record.
        }
    }

    /** Open the box for an editor, when it is on screen and can be typed in. */
    public static void open(JTextComponent target) {
        if (!target.isShowing() || !target.isEditable()) return;
        JRootPane root = SwingUtilities.getRootPane(target);
        if (root == null) return;
        JLayeredPane layers = root.getLayeredPane();
        if (layers.getClientProperty(OPEN) instanceof Box old) old.close(false);
        // What another program left on the clipboard is offered too.
        recordClipboard();
        new Box(target, ClipboardHistory.shared().entries()).showIn(layers, top(target, layers));
    }

    /** The box open in this window, or null. */
    static Box openIn(JRootPane root) {
        return root != null && root.getLayeredPane().getClientProperty(OPEN) instanceof Box b ? b : null;
    }

    /**
     * Where the box's top edge goes: a little below the top of the area the
     * tools are shown in (under the row of tool tabs), or of the window's
     * content when the editor is not in a tool's tab.
     */
    static int top(Component target, JLayeredPane layers) {
        Component area = null;
        for (Component c = target; c != null && !(c instanceof JRootPane); c = c.getParent())
            if (c instanceof JTabbedPane t && t.getSelectedComponent() != null) area = t.getSelectedComponent();
        if (area == null) {
            JRootPane root = SwingUtilities.getRootPane(target);
            if (root != null) area = root.getContentPane();
        }
        int y = area == null || area.getParent() == null ? 0
                : SwingUtilities.convertPoint(area.getParent(), area.getLocation(), layers).y;
        return y + Ui.em(40);
    }

    /** An entry as the list shows it: on one line, cut short for drawing, with its number of lines. */
    record Item(String entry, String folded, String shown, int lines) {
        /** No more of an entry is ever drawn than this: a row is far narrower. */
        static final int SHOWN = 400;

        static Item of(String entry) {
            String f = ClipboardHistory.folded(entry);
            int cut = f.length() <= SHOWN ? f.length() : Character.isHighSurrogate(f.charAt(SHOWN - 1)) ? SHOWN - 1 : SHOWN;
            return new Item(entry, f, f.substring(0, cut), ClipboardHistory.lines(entry));
        }
    }

    /** Where {@code q} first appears in {@code text}, without regard to case, or -1. */
    static int find(String text, String q) {
        if (q.isEmpty()) return 0;
        for (int i = 0, last = text.length() - q.length(); i <= last; i++)
            if (text.regionMatches(true, i, q, 0, q.length())) return i;
        return -1;
    }

    /** The box. It is built apart from any window, so a test can paint it and press its keys. */
    static final class Box extends JPanel {
        final JTextComponent target;
        final JTextField field;
        final JLabel mark;
        final DefaultListModel<Item> model = new DefaultListModel<>();
        final JList<Item> list;
        final JScrollPane scroll;
        private final List<Item> items = new ArrayList<>();

        private JLayeredPane layers;
        private int top;
        private AWTEventListener outside;
        private ComponentListener resized;
        private HierarchyListener hidden;

        Box(JTextComponent target, List<String> entries) {
            super(new BorderLayout());
            this.target = target;
            for (String e : entries) items.add(Item.of(e));
            setBackground(Theme.BG);
            setOpaque(true);

            field = Ui.field("");
            field.setFont(Ui.PLAIN.deriveFont(Ui.PLAIN.getSize2D() + 3f));
            field.putClientProperty("JTextField.placeholderText", I18n.t("Search clipboard history..."));
            field.setBorder(BorderFactory.createEmptyBorder(0, Ui.em(16), 0, 0));
            field.setOpaque(false);
            mark = new JLabel(Glyphs.search(Ui.em(12), Theme.ICON));
            mark.setBorder(Ui.pad(0, Ui.em(8), 0, Ui.em(15)));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            head.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER));
            head.setPreferredSize(new Dimension(Ui.em(553), headHeight()));
            head.add(field, BorderLayout.CENTER);
            head.add(mark, BorderLayout.EAST);
            add(head, BorderLayout.NORTH);

            list = new JList<>(model);
            list.setFocusable(false);
            list.setBackground(Theme.BG);
            list.setFixedCellHeight(rowHeight());
            list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            list.setCellRenderer(new Row(this));
            scroll = Ui.scrollPlain(list);
            scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            scroll.getViewport().setBackground(Theme.BG);
            scroll.setFocusable(false);
            scroll.getVerticalScrollBar().setFocusable(false);
            add(scroll, BorderLayout.CENTER);

            key(KeyEvent.VK_ESCAPE, "close", () -> close(true));
            key(KeyEvent.VK_ENTER, "paste", () -> pick(list.getSelectedIndex()));
            key(KeyEvent.VK_DOWN, "next", () -> move(1));
            key(KeyEvent.VK_UP, "previous", () -> move(-1));
            key(KeyEvent.VK_PAGE_DOWN, "next page", () -> move(Math.max(1, scroll.getViewport().getHeight() / rowHeight())));
            key(KeyEvent.VK_PAGE_UP, "previous page", () -> move(-Math.max(1, scroll.getViewport().getHeight() / rowHeight())));
            field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { filter(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { filter(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { filter(); }
            });
            mark.addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    if (!field.getText().isEmpty()) field.setText("");
                    field.requestFocusInWindow();
                }
            });
            // The row under the pointer is the one Enter would paste; a click pastes it.
            list.addMouseMotionListener(new MouseMotionAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    int i = rowAt(e.getPoint());
                    if (i >= 0 && i != list.getSelectedIndex()) list.setSelectedIndex(i);
                }
            });
            list.addMouseListener(new MouseAdapter() {
                @Override public void mouseReleased(MouseEvent e) {
                    int i = rowAt(e.getPoint());
                    if (i >= 0 && SwingUtilities.isLeftMouseButton(e)) pick(i);
                }
            });
            field.addFocusListener(new FocusAdapter() {
                @Override public void focusLost(FocusEvent e) {
                    if (e.isTemporary()) return;
                    Component to = e.getOppositeComponent();
                    if (to == null || !SwingUtilities.isDescendingFrom(to, Box.this)) close(false);
                }
            });
            filter();
        }

        static int headHeight() { return Ui.tall(40) + 1; }
        static int rowHeight() { return Ui.tall(25); }
        /** The empty strip under the field when no entry is listed. */
        static int emptyHeight() { return Ui.em(8); }

        private void key(int code, String name, Runnable r) {
            field.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, 0), "osertsuite.history." + name);
            field.getActionMap().put("osertsuite.history." + name, new AbstractAction() {
                @Override public void actionPerformed(ActionEvent e) { r.run(); }
            });
        }

        private int rowAt(Point p) {
            int i = list.locationToIndex(p);
            return i >= 0 && list.getCellBounds(i, i).contains(p) ? i : -1;
        }

        /** What is typed in the search field. */
        String query() { return field.getText(); }

        /** List the entries that hold what is typed, the first of them highlighted. */
        void filter() {
            String q = query();
            model.clear();
            for (Item it : items) if (find(it.folded(), q) >= 0) model.addElement(it);
            if (!model.isEmpty()) list.setSelectedIndex(0);
            scroll.setVisible(!model.isEmpty());
            mark.setIcon(q.isEmpty() ? Glyphs.search(Ui.em(12), Theme.ICON) : Glyphs.cross(Ui.em(12), Theme.ICON));
            mark.setCursor(Cursor.getPredefinedCursor(q.isEmpty() ? Cursor.DEFAULT_CURSOR : Cursor.HAND_CURSOR));
            if (layers != null) place();
            revalidate();
            repaint();
        }

        private void move(int by) {
            if (model.isEmpty()) return;
            int i = Math.max(0, Math.min(model.size() - 1, list.getSelectedIndex() + by));
            list.setSelectedIndex(i);
            list.ensureIndexIsVisible(i);
        }

        /** The box's height when {@code room} is all the height it may take. */
        int heightFor(int room) {
            if (model.isEmpty()) return headHeight() + emptyHeight();
            int rows = model.size() * rowHeight();
            return headHeight() + Math.max(rowHeight(), Math.min(rows, room - headHeight()));
        }

        /** Paste entry {@code i} of the list in place of the editor's selection, and close. */
        void pick(int i) {
            if (i < 0 || i >= model.size()) return;
            String entry = model.get(i).entry();
            close(true);
            EditorKeys.asOneEdit(target, () -> target.replaceSelection(entry));
            // On the clipboard too, and so first in the list the next time.
            MessageActions.clip(entry);
        }

        void showIn(JLayeredPane layers, int top) {
            this.layers = layers;
            this.top = top;
            layers.putClientProperty(OPEN, this);
            layers.add(this, JLayeredPane.POPUP_LAYER);
            place();
            outside = ev -> {
                if (ev.getID() == MouseEvent.MOUSE_PRESSED && ev.getSource() instanceof Component c
                        && !SwingUtilities.isDescendingFrom(c, this)) close(false);
            };
            Toolkit.getDefaultToolkit().addAWTEventListener(outside, AWTEvent.MOUSE_EVENT_MASK);
            resized = new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent e) { place(); }
            };
            layers.addComponentListener(resized);
            hidden = e -> {
                if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !target.isShowing()) close(false);
            };
            target.addHierarchyListener(hidden);
            SwingUtilities.invokeLater(field::requestFocusInWindow);
        }

        private void place() {
            int w = Math.max(Math.min(Ui.em(200), layers.getWidth()), Math.min(Ui.em(553), layers.getWidth() - Ui.em(32)));
            int room = layers.getHeight() - top - Ui.em(25);
            setBounds((layers.getWidth() - w) / 2, top, w, heightFor(room));
            revalidate();
            repaint();
        }

        /** Take the box away; with {@code refocus}, the editor has the keyboard again. */
        void close(boolean refocus) {
            JLayeredPane l = layers;
            if (l == null) return;
            layers = null;
            Toolkit.getDefaultToolkit().removeAWTEventListener(outside);
            l.removeComponentListener(resized);
            target.removeHierarchyListener(hidden);
            Rectangle was = getBounds();
            l.remove(this);
            if (l.getClientProperty(OPEN) == this) l.putClientProperty(OPEN, null);
            l.revalidate();
            l.repaint(was);
            if (refocus) target.requestFocusInWindow();
        }

        boolean isOpen() { return layers != null; }
    }

    /**
     * A row of the list: a clipboard mark, the entry on one line with the part
     * that matches the search in bold, cut with "..." where the row ends, and
     * how many lines it has when more than one.
     */
    private static final class Row extends JComponent implements ListCellRenderer<Item> {
        private final Box box;
        private Item item;
        private boolean selected;

        Row(Box box) { this.box = box; setOpaque(true); }

        @Override public Component getListCellRendererComponent(JList<? extends Item> l, Item value, int index,
                                                                boolean isSelected, boolean focused) {
            item = value;
            selected = isSelected;
            return this;
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            try {
                int w = getWidth(), h = getHeight();
                g.setColor(selected ? Theme.ACCENT_LIGHT : Theme.BG);
                g.fillRect(0, 0, w, h);
                Icon icon = Glyphs.clipboard(Ui.em(14), Theme.ICON);
                icon.paintIcon(this, g, Ui.em(12), (h - icon.getIconHeight()) / 2);
                if (item == null) return;
                Theme.textSmoothing(g);
                FontMetrics plain = g.getFontMetrics(Ui.PLAIN), bold = g.getFontMetrics(Ui.BOLD);
                int x = Ui.em(34), base = (h - plain.getHeight()) / 2 + plain.getAscent();
                String note = item.lines() > 1 ? item.lines() + " lines" : null;
                int noteGap = Ui.em(10);
                int room = w - Ui.em(28) - x - (note == null ? 0 : noteGap + plain.stringWidth(note));

                String s = item.shown(), q = box.query();
                int at = q.isEmpty() ? -1 : find(s, q);
                int end = at < 0 ? -1 : Math.min(s.length(), at + q.length());
                String[] parts = at < 0 ? new String[] { s, "", "" } : new String[] { s.substring(0, at), s.substring(at, end), s.substring(end) };
                FontMetrics[] fms = { plain, bold, plain };
                int whole = 0;
                for (int i = 0; i < 3; i++) whole += fms[i].stringWidth(parts[i]);
                boolean cut = whole > room || item.shown().length() < item.folded().length();
                if (cut) room -= plain.stringWidth("...");
                g.setColor(Theme.TEXT);
                for (int i = 0; i < 3 && room > 0; i++) {
                    String part = parts[i];
                    int fits = fit(fms[i], part, room);
                    String drawn = part.substring(0, fits);
                    g.setFont(fms[i].getFont());
                    g.drawString(drawn, x, base);
                    int dw = fms[i].stringWidth(drawn);
                    x += dw;
                    room -= dw;
                    if (fits < part.length()) break;
                }
                g.setFont(Ui.PLAIN);
                if (cut) { g.drawString("...", x, base); x += plain.stringWidth("..."); }
                if (note != null) {
                    g.setColor(Theme.MUTED);
                    g.drawString(note, x + noteGap, base);
                }
            } finally {
                g.dispose();
            }
        }

        /** How many characters from the start of {@code s} fit in {@code room}, never half of a pair. */
        private static int fit(FontMetrics fm, String s, int room) {
            if (fm.stringWidth(s) <= room) return s.length();
            int lo = 0, hi = s.length();
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                if (fm.stringWidth(s.substring(0, mid)) <= room) lo = mid; else hi = mid - 1;
            }
            if (lo > 0 && Character.isHighSurrogate(s.charAt(lo - 1))) lo--;
            return lo;
        }
    }
}
