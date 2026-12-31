package osertsuite.ui;

import javax.swing.*;
import java.awt.*;

/**
 * The numbered-tab strip Repeater and Intruder use: each tab carries a close
 * mark, a "+" tab opens a new one, and a search mark and a collapse chevron
 * sit at the right end of the row.
 */
public final class TabStrip {

    /** Marks a tab whose component is a tab group's block rather than a request. */
    public static final String GROUP_HEADER = "osertsuite.groupHeader";

    /** Set on a tab's header while it belongs to a group: the colour its pill is painted. */
    public static final String GROUP_COLOR = "osertsuite.groupColor";

    /**
     * Paint a tab's pill as a member of a group, in the group's colour, or put
     * it back to the ordinary grey when {@code color} is null. The title and
     * the close mark switch to a colour that reads on the fill.
     */
    public static void setGroupColor(Component head, Color color) {
        if (!(head instanceof JComponent jc)) return;
        jc.putClientProperty(GROUP_COLOR, color);
        Color fg = color == null ? Theme.TAB_TEXT_ON : contrastOn(color);
        Icon mark = Glyphs.trimmed(Glyphs.cross(13, color == null ? Theme.TEXT : fg));
        for (Component c : jc.getComponents()) {
            if (c instanceof JLabel l) l.setForeground(fg);
            if (c instanceof JButton b) b.setIcon(mark);
        }
        jc.repaint();
    }

    /** The group colour a tab's header is painted in, or null when it is not in a group. */
    public static Color groupColorOf(Component head) {
        if (!(head instanceof JComponent jc)) return null;
        Object v = jc.getClientProperty(GROUP_COLOR);
        return v instanceof Color c ? c : null;
    }

    /**
     * The deeper shade of a group's colour for its outline, the lines between its
     * tabs, its folder and its count's badge.
     */
    public static Color groupLine(Color c) { return Theme.shade(c, 0.89f); }

    /** Black or white, whichever reads better on {@code c}. */
    public static Color contrastOn(Color c) {
        double l = 0.299 * c.getRed() + 0.587 * c.getGreen() + 0.114 * c.getBlue();
        return l > 150 ? new Color(0x1A, 0x1A, 0x1A) : Color.WHITE;
    }

    /** Whether the tab at {@code index} is a tab group's block. */
    public static boolean isGroupHeader(JTabbedPane tabs, int index) {
        if (index < 0 || index >= tabs.getTabCount()) return false;
        Component c = tabs.getTabComponentAt(index);
        return c instanceof JComponent jc && Boolean.TRUE.equals(jc.getClientProperty(GROUP_HEADER));
    }

    /** The shallow upward chevron that folds the strip away: 11 by 7. */
    private static final Icon FOLD = new Icon() {
        @Override public int getIconWidth() { return 11; }
        @Override public int getIconHeight() { return 7; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.setColor(Theme.TEXT);
            g2.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            java.awt.geom.Path2D p = new java.awt.geom.Path2D.Double();
            p.moveTo(x + 0.9, y + 6.1); p.lineTo(x + 5.5, y + 1.0); p.lineTo(x + 10.1, y + 6.1);
            g2.draw(p);
            g2.dispose();
        }
    };
    private TabStrip() {}

    /** Give the tab at {@code index} a title with a close mark. */
    public static void closable(JTabbedPane tabs, int index) {
        if (index < 0) return;
        String title = tabs.getTitleAt(index);
        Component comp = tabs.getComponentAt(index);
        JLabel l = Untrusted.plain(new JLabel());
        l.setText(title);
        l.setFont(Ui.PLAIN);
        l.setForeground(Theme.TAB_TEXT_ON);
        JButton x = Glyphs.button(Glyphs.trimmed(Glyphs.cross(13, Theme.TEXT)), "Close tab", () -> {
            int i = tabs.indexOfComponent(comp);
            if (i >= 0 && realTabCount(tabs) > 1) tabs.remove(i);
        });
        x.setBorder(BorderFactory.createEmptyBorder());
        // A pill is its title plus room for the close mark, whether or not the
        // mark is showing: only the selected tab shows it, and the others centre
        // their title in the same width.
        JPanel head = new JPanel(null) {
            @Override public Dimension getPreferredSize() {
                return new Dimension(Math.max(44, l.getPreferredSize().width + 37), osertsuite.ui.theme.PillTabbedPaneUI.HEIGHT);
            }
            @Override public void doLayout() {
                boolean sel = tabs.indexOfTabComponent(this) == tabs.getSelectedIndex();
                Dimension d = l.getPreferredSize();
                int h = getHeight(), w = getWidth();
                x.setVisible(sel);
                l.setBounds(sel ? 7 : (w - d.width) / 2 - 1, (h - 3 - d.height) / 2 + 2, d.width, d.height);
                Dimension xd = x.getPreferredSize();
                x.setBounds(w - 17, 9, xd.width, xd.height);
            }
        };
        head.setOpaque(false);
        head.add(l);
        head.add(x);
        if (tabs.getClientProperty(SELECTION_KEY) == null) {
            tabs.putClientProperty(SELECTION_KEY, Boolean.TRUE);
            tabs.addChangeListener(e -> {
                for (int k = 0; k < tabs.getTabCount(); k++) {
                    Component c = tabs.getTabComponentAt(k);
                    if (c != null) { c.invalidate(); c.validate(); c.repaint(); }
                }
            });
        }
        tabs.setTabComponentAt(index, head);
        // Selecting the tab via its header.
        head.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) {
                int i = tabs.indexOfComponent(comp);
                if (i >= 0) tabs.setSelectedIndex(i);
                popup(e);
            }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { popup(e); }
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    Object r = tabs.getClientProperty(RENAME_KEY);
                    if (r instanceof java.util.function.Consumer<?> c) accept(c, comp);
                }
            }
            private void popup(java.awt.event.MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                Object f = tabs.getClientProperty(MENU_KEY);
                if (f instanceof java.util.function.Function<?, ?> fn) {
                    Object m = apply(fn, comp);
                    if (m instanceof JPopupMenu menu) menu.show(e.getComponent(), e.getX(), e.getY());
                }
            }
        });
    }

    private static final String MENU_KEY = "osertsuite.tabMenu";
    private static final String SELECTION_KEY = "osertsuite.tabSelection";
    private static final String RENAME_KEY = "osertsuite.tabRename";

    @SuppressWarnings("unchecked")
    private static Object apply(java.util.function.Function<?, ?> fn, Component comp) {
        return ((java.util.function.Function<Component, Object>) fn).apply(comp);
    }

    @SuppressWarnings("unchecked")
    private static void accept(java.util.function.Consumer<?> c, Component comp) {
        ((java.util.function.Consumer<Component>) c).accept(comp);
    }

    /**
     * Give every closable tab of a pane a right-click menu, built for the tab
     * that was clicked, and an action for a double click on its title.
     */
    public static void tabMenu(JTabbedPane tabs, java.util.function.Function<Component, JPopupMenu> menu,
                               java.util.function.Consumer<Component> onDoubleClick) {
        tabs.putClientProperty(MENU_KEY, menu);
        tabs.putClientProperty(RENAME_KEY, onDoubleClick);
    }

    /**
     * Rename a closable tab where it stands: its title
     * becomes a text box in the tab itself. Enter, or a click elsewhere, keeps
     * the new name; Escape, or an empty name, keeps the old one.
     */
    public static void editTitle(JTabbedPane tabs, int index) {
        if (index < 0 || index >= tabs.getTabCount()) return;
        if (!(tabs.getTabComponentAt(index) instanceof JPanel head)) return;
        JLabel label = null;
        for (Component c : head.getComponents()) {
            if (c instanceof JTextField) return;            // already being renamed
            if (c instanceof JLabel l && label == null) label = l;
        }
        if (label == null) return;
        JLabel l = label;
        Component tab = tabs.getComponentAt(index);
        String before = tabs.getTitleAt(index);
        // The tab keeps its look: the name alone becomes
        // editable, with no box round it, and the close mark stays where it is.
        JTextField f = new JTextField(before);
        f.setFont(l.getFont());
        f.setForeground(l.getForeground());
        f.setOpaque(false);
        f.setBorder(BorderFactory.createEmptyBorder());
        Runnable place = () -> {
            Dimension d = l.getPreferredSize();
            f.setBounds(l.getX(), l.getY(), d.width + 3, d.height);
        };
        java.awt.event.ComponentAdapter follow = new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) { head.doLayout(); place.run(); }
        };
        boolean[] done = { false };
        java.util.function.Consumer<Boolean> finish = keep -> {
            if (done[0]) return;
            done[0] = true;
            head.removeComponentListener(follow);
            head.remove(f);
            l.setVisible(true);
            String name = f.getText().trim();
            int i = tabs.indexOfComponent(tab);
            if (i >= 0) rename(tabs, i, keep && !name.isEmpty() ? name : before);
            head.repaint();
        };
        // The tab grows and shrinks with what is typed: its width follows the label under the box.
        f.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void typed() {
                if (done[0]) return;
                l.setText(f.getText().isEmpty() ? " " : f.getText());
                head.revalidate();
                tabs.revalidate();
                SwingUtilities.invokeLater(() -> { if (!done[0]) { head.doLayout(); place.run(); } });
            }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { typed(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { typed(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { }
        });
        f.addActionListener(e -> finish.accept(true));
        f.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override public void focusLost(java.awt.event.FocusEvent e) { finish.accept(true); }
        });
        f.getInputMap().put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), "cancel-rename");
        f.getActionMap().put("cancel-rename", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) { finish.accept(false); }
        });
        head.add(f, 0);
        head.addComponentListener(follow);
        head.doLayout();
        place.run();
        l.setVisible(false);
        head.revalidate();
        head.repaint();
        f.selectAll();
        SwingUtilities.invokeLater(f::requestFocusInWindow);
    }

    /** Rename a closable tab: the title and the label drawn in its header. */
    public static void rename(JTabbedPane tabs, int index, String title) {
        if (index < 0 || index >= tabs.getTabCount()) return;
        if (!Boolean.TRUE.equals(tabs.getClientProperty("html.disable"))) title = Untrusted.text(title);
        tabs.setTitleAt(index, title);
        if (tabs.getTabComponentAt(index) instanceof JPanel head) {
            for (Component c : head.getComponents()) {
                if (c instanceof JLabel l) { l.setText(title); break; }
            }
            head.revalidate();
        }
        tabs.revalidate();
        tabs.repaint();
    }

    /** The number of request tabs, not counting the "+" tab or a group's block. */
    public static int count(JTabbedPane tabs) { return realTabCount(tabs); }

    private static int realTabCount(JTabbedPane tabs) {
        int n = 0;
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (!"+".equals(tabs.getTitleAt(i)) && !isGroupHeader(tabs, i)) n++;
        }
        return n;
    }

    /**
     * Wrap a tab pane with the "+" tab and the right-hand marks. {@code onNew}
     * runs when the "+" tab is chosen; the new tab is expected to select itself.
     */
    public static JComponent wrap(JTabbedPane tabs, Runnable onNew) {
        return wrap(tabs, onNew, null);
    }

    /**
     * As {@link #wrap(JTabbedPane, Runnable)}, but when {@code plusMenu} is
     * given, choosing "+" shows its menu instead of opening a tab, and the item
     * chosen does the work. The tab that was in front is selected again.
     */
    public static JComponent wrap(JTabbedPane tabs, Runnable onNew, java.util.function.Supplier<JPopupMenu> plusMenu) {
        // The "+" tab stays last; choosing it opens a new tab instead.
        JPanel plusBody = new JPanel();
        tabs.addTab("+", plusBody);
        tabs.setUI(new osertsuite.ui.theme.PillTabbedPaneUI());
        // A theme switch reinstalls the default delegate; put the pills back.
        tabs.addPropertyChangeListener("UI", e -> {
            if (!(tabs.getUI() instanceof osertsuite.ui.theme.PillTabbedPaneUI)) tabs.setUI(new osertsuite.ui.theme.PillTabbedPaneUI());
        });
        JLabel plus = new JLabel(Glyphs.trimmed(Glyphs.plus(15, Theme.TEXT)));
        plus.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        tabs.setTabComponentAt(tabs.getTabCount() - 1, plus);
        // What was in front before "+" was chosen, so a menu can put it back.
        Component[] wasInFront = new Component[1];
        tabs.addChangeListener(e -> {
            int i = tabs.getSelectedIndex();
            if (i < 0) return;
            if (tabs.getComponentAt(i) != plusBody) { wasInFront[0] = tabs.getComponentAt(i); return; }
            Component back = wasInFront[0];
            // Closing a tab puts the next one in front, and for the last request
            // tab that next one is "+". That is a close, not a choice to open a
            // tab, so the menu stays shut and the selection is put back.
            boolean closedAway = back == null || tabs.indexOfComponent(back) < 0;
            SwingUtilities.invokeLater(() -> {
                if (plusMenu != null) {
                    if (!closedAway) {
                        int p = tabs.indexOfComponent(plusBody);
                        java.awt.Rectangle r = p < 0 ? null : tabs.getBoundsAt(p);
                        JPopupMenu m = plusMenu.get();
                        // The menu opens over the "+" itself.
                        if (m != null && r != null && tabs.isShowing()) m.show(tabs, r.x, r.y);
                    }
                    // Opening the menu adds nothing: go back to the tab that was shown.
                    if (back != null && tabs.indexOfComponent(back) >= 0) tabs.setSelectedComponent(back);
                } else if (!closedAway) {
                    onNew.run();
                }
                // Keep "+" last.
                int p = tabs.indexOfComponent(plusBody);
                if (p >= 0 && p != tabs.getTabCount() - 1) {
                    tabs.remove(p);
                    tabs.addTab("+", plusBody);
                    tabs.setTabComponentAt(tabs.getTabCount() - 1, plus);
                }
                if (tabs.getSelectedComponent() == plusBody && tabs.getTabCount() > 1) tabs.setSelectedIndex(tabs.getTabCount() - 2);
            });
        });
        // Any tab added later also keeps "+" at the end.
        tabs.addContainerListener(new java.awt.event.ContainerAdapter() {
            @Override public void componentAdded(java.awt.event.ContainerEvent e) {
                int p = tabs.indexOfComponent(plusBody);
                if (p >= 0 && p != tabs.getTabCount() - 1) SwingUtilities.invokeLater(() -> {
                    int q = tabs.indexOfComponent(plusBody);
                    if (q >= 0 && q != tabs.getTabCount() - 1) {
                        Component sel = tabs.getSelectedComponent();
                        tabs.remove(q);
                        tabs.addTab("+", plusBody);
                        tabs.setTabComponentAt(tabs.getTabCount() - 1, plus);
                        if (sel != null && sel != plusBody) tabs.setSelectedComponent(sel);
                    }
                });
            }
        });

        final JPanel marks = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        marks.setOpaque(false);
        JButton find = Glyphs.button(Glyphs.trimmed(Glyphs.searchLeft(16, Theme.TEXT)), "Search tabs", () -> {
            String q = JOptionPane.showInputDialog(tabs, osertsuite.i18n.I18n.t("Tab name or number:"));
            if (q == null || q.isBlank()) return;
            for (int i = 0; i < tabs.getTabCount(); i++) if (tabs.getTitleAt(i).toLowerCase(java.util.Locale.ROOT).contains(q.toLowerCase(java.util.Locale.ROOT))) { tabs.setSelectedIndex(i); return; }
        });
        JButton fold = Glyphs.button(FOLD, "Collapse the tab strip", () -> tabs.setTabPlacement(tabs.getTabPlacement() == JTabbedPane.TOP ? JTabbedPane.BOTTOM : JTabbedPane.TOP));
        find.setBorder(BorderFactory.createEmptyBorder());
        fold.setBorder(BorderFactory.createEmptyBorder());
        marks.add(find);
        marks.add(Box.createHorizontalStrut(9));
        marks.add(fold);

        final JLayeredPane layer = new JLayeredPane();
        layer.setLayout(null);
        layer.add(tabs, JLayeredPane.DEFAULT_LAYER);
        layer.add(marks, JLayeredPane.PALETTE_LAYER);
        layer.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) {
                int w = layer.getWidth(), h = layer.getHeight();
                tabs.setBounds(0, 0, w, h);
                tabs.doLayout();
                Dimension d = marks.getPreferredSize();
                marks.setBounds(w - d.width - 13, Math.max(0, (46 - d.height) / 2), d.width, d.height);
            }
        });
        return layer;
    }
}
