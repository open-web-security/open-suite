package osertsuite.comparer;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.*;
import java.util.List;

/** Two panes side by side with the differences between them coloured in. */
final class CompareWindow extends JFrame {

    // Comparer colour key: modified = blue, deleted = red, added = green.
    private static final Color DELETED  = osertsuite.ui.Theme.DIFF_DELETED;
    private static final Color ADDED    = osertsuite.ui.Theme.DIFF_ADDED;
    private static final Color MODIFIED = osertsuite.ui.Theme.DIFF_MODIFIED;

    /** Settings > Tools > Comparer: whether new result windows start with their panes synced. */
    private static boolean syncDefault() {
        try { return java.util.prefs.Preferences.userRoot().node("osertsuite.v1").getBoolean("comparer.syncViews", false); }
        catch (Exception e) { return false; }
    }

    CompareWindow(ComparerTool.Item one, ComparerTool.Item two, boolean words, Frame owner) { this(one, two, words, owner, CompareMask.NONE); }

    /** With {@code mask}, the parts it finds are left out of the comparison and shown as {@link CompareMask#PLACEHOLDER}; the Hex tabs show the items as they are. */
    CompareWindow(ComparerTool.Item one, ComparerTool.Item two, boolean words, Frame owner, CompareMask mask) {
        this(one, two, words, owner, mask, false, syncDefault());
    }

    /** As above, with the panes' wrapping and syncing as given; a window opens with its lines not wrapped. */
    CompareWindow(ComparerTool.Item one, ComparerTool.Item two, boolean words, Frame owner, CompareMask mask, boolean wrap, boolean sync) {
        CompareMask.Masked left0 = mask.apply(one.data()), right0 = mask.apply(two.data());
        byte[] a = left0.data(), b = right0.data();
        List<Diff.Block> blocks = Diff.compare(a, b, words);
        int differences = Diff.differences(blocks);
        setTitle((words ? "Word" : "Byte") + " compare of #" + one.id() + " and #" + two.id()
                + "  (" + differences + (differences == 1 ? " difference" : " differences") + (mask.isEmpty() ? "" : ", masked") + ")");
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        ComparePane left = new ComparePane();
        ComparePane right = new ComparePane();
        fill(left, blocks, true);
        fill(right, blocks, false);
        JScrollPane leftScroll = Ui.scroll(left);
        JScrollPane rightScroll = Ui.scroll(right);

        JPanel centre = new JPanel(new GridLayout(1, 2, 25, 0));
        centre.setOpaque(false);
        centre.add(side(one.data(), leftScroll, left, wrap));
        centre.add(side(two.data(), rightScroll, right, wrap));
        int skipped = left0.skipped() + right0.skipped();

        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setBorder(Ui.pad(10, 10, 10, 10));
        root.add(centre, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(0, 4));
        south.setOpaque(false);
        if (!mask.isEmpty()) {
            JLabel said = Ui.label("Masked: " + mask.describe() + ". Masked parts show as " + CompareMask.PLACEHOLDER + "."
                    + (skipped > 0 ? " " + skipped + (skipped == 1 ? " mask was" : " masks were") + " too slow and left out." : ""));
            said.setForeground(osertsuite.ui.Theme.MUTED);
            south.add(said, BorderLayout.NORTH);
        }
        south.add(footer(leftScroll, rightScroll, sync), BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(Ui.PLAIN);
        // Painted whole, so the row beside the two tabs shows the window's colour and not what lies behind it.
        tabs.setOpaque(true);
        tabs.setBackground(root.getBackground());
        tabs.addTab(I18n.t("Differences"), root);
        tabs.addTab(I18n.t("Semantic"), semantic(one, two, a, b));
        setContentPane(tabs);
        setSize(1100, 720);
        setLocationRelativeTo(owner);
    }

    /** What differs between the two read as HTTP: method, path, status, headers, cookies and parameters. */
    private static JComponent semantic(ComparerTool.Item one, ComparerTool.Item two, byte[] left, byte[] right) {
        List<SemanticDiff.Row> rows = SemanticDiff.compare(left, right);
        if (rows == null || rows.isEmpty()) {
            JLabel say = Ui.label(rows == null ? "A semantic comparison needs two requests or two responses."
                    : "No difference in the method, path, status, headers, cookies or parameters.");
            say.setHorizontalAlignment(SwingConstants.CENTER);
            say.setForeground(osertsuite.ui.Theme.MUTED);
            return say;
        }
        javax.swing.table.DefaultTableModel model = new javax.swing.table.DefaultTableModel(
                new Object[]{"Part", "Name", "#" + one.id(), "#" + two.id()}, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        for (SemanticDiff.Row r : rows) model.addRow(new Object[]{r.part(), r.name(), shown(r.left()), shown(r.right())});
        JTable table = new JTable(model);
        Ui.styleTable(table);
        Ui.distributeWidths(table, 110, 170, 380, 380);
        return Ui.scroll(table);
    }

    private static String shown(String value) { return value.isEmpty() ? "(not present)" : value; }

    /** The tooltip of the wrap mark at the right end of each side's tab row. */
    static final String WRAP_TIP = "Enable line wrapping";

    /** One side: Text / Hex tabs with a wrap mark at the right end of their row, the coloured text, and the length with step arrows beneath. */
    private static JComponent side(byte[] data, JScrollPane scroll, ComparePane pane, boolean wrapOn) {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setOpaque(false);
        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(Ui.PLAIN);
        tabs.addTab(I18n.t("Text"), scroll);
        osertsuite.ui.HexView hex = new osertsuite.ui.HexView(false);
        hex.setData(data);
        tabs.addTab(I18n.t("Hex"), hex);
        // The wrap mark sits on the tab row's right end, over the tabbed pane, as the message editor's marks do.
        JToggleButton wrap = osertsuite.ui.Glyphs.markToggle(c -> osertsuite.ui.Glyphs.wrap(14, c), WRAP_TIP, wrapOn);
        pane.setWrap(wrapOn);
        wrap.addActionListener(e -> pane.setWrap(wrap.isSelected()));
        JLayeredPane head = new JLayeredPane();
        head.setLayout(new LayoutManager() {
            @Override public void addLayoutComponent(String name, Component c) {}
            @Override public void removeLayoutComponent(Component c) {}
            @Override public Dimension preferredLayoutSize(Container c) { return tabs.getPreferredSize(); }
            @Override public Dimension minimumLayoutSize(Container c) { return tabs.getMinimumSize(); }
            @Override public void layoutContainer(Container c) {
                int w = head.getWidth(), h = head.getHeight();
                tabs.setBounds(0, 0, w, h);
                tabs.doLayout();
                Dimension d = wrap.getPreferredSize();
                int rowH = tabs.getTabCount() > 0 ? tabs.getUI().getTabBounds(tabs, 0).height : d.height;
                wrap.setBounds(w - d.width - 2, Math.max(0, (rowH - d.height) / 2), d.width, d.height);
            }
        });
        head.add(tabs, JLayeredPane.DEFAULT_LAYER);
        head.add(wrap, JLayeredPane.PALETTE_LAYER);
        p.add(head, BorderLayout.CENTER);
        JPanel foot = new JPanel(new BorderLayout());
        foot.setOpaque(false);
        foot.add(Ui.label("Length: " + String.format("%,d", data.length)), BorderLayout.WEST);
        JPanel arrows = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        arrows.setOpaque(false);
        JScrollBar bar = scroll.getVerticalScrollBar();
        arrows.add(osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.arrow(16, osertsuite.ui.Theme.ICON, 3), I18n.t("Previous difference"), () -> bar.setValue(Math.max(0, bar.getValue() - bar.getVisibleAmount()))));
        arrows.add(osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.arrow(16, osertsuite.ui.Theme.ICON, 0), I18n.t("Next difference"), () -> bar.setValue(bar.getValue() + bar.getVisibleAmount())));
        foot.add(arrows, BorderLayout.EAST);
        p.add(foot, BorderLayout.SOUTH);
        return p;
    }

    private static void fill(ComparePane pane, List<Diff.Block> blocks, boolean leftSide) {
        StyledDocument doc = pane.getStyledDocument();
        try {
            for (Diff.Block b : blocks) {
                String text = leftSide ? b.left() : b.right();
                if (!text.isEmpty()) doc.insertString(doc.getLength(), text, attributes(b.kind()));
            }
        } catch (BadLocationException e) {
            // appending at the end of a document cannot be out of range
        }
        pane.setCaretPosition(0);
    }

    private static AttributeSet attributes(Diff.Kind kind) {
        if (kind == Diff.Kind.SAME) return null;
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, osertsuite.ui.Theme.TEXT);
        StyleConstants.setBackground(a, switch (kind) {
            case DELETED -> DELETED;
            case ADDED -> ADDED;
            default -> MODIFIED;
        });
        return a;
    }

    private static JComponent footer(JScrollPane left, JScrollPane right, boolean syncOn) {
        JPanel legend = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
        legend.setOpaque(false);
        legend.add(Ui.bold("Key:  "));
        legend.add(chip(" Modified ", MODIFIED));
        legend.add(Ui.bold("  "));
        legend.add(chip(" Deleted ", DELETED));
        legend.add(Ui.bold("  "));
        legend.add(chip(" Added ", ADDED));

        // Ticked, the two panes' bars follow each other, up and down and sideways: the position of the one that moved is given to the
        // other, which keeps to its own range (a short side stops where it ends). The models are not shared, because each pane's
        // viewport writes its own size into its bar and one pane's size would wipe the other's.
        JCheckBox sync = Ui.check(I18n.t("Sync views"), false);
        SyncedBars synced = new SyncedBars(left, right);
        sync.addActionListener(e -> synced.on(sync.isSelected()));
        if (syncOn) sync.doClick();

        JPanel ticks = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        ticks.setOpaque(false);
        ticks.add(sync);
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.add(legend, BorderLayout.WEST);
        p.add(ticks, BorderLayout.EAST);
        return p;
    }

    /** The bars of two scroll panes made to follow each other, in both directions, while switched on. */
    private static final class SyncedBars {
        private final JScrollBar[][] bars;
        private final javax.swing.event.ChangeListener[] listeners = new javax.swing.event.ChangeListener[4];
        private boolean busy;

        SyncedBars(JScrollPane left, JScrollPane right) {
            bars = new JScrollBar[][]{
                    {left.getVerticalScrollBar(), right.getVerticalScrollBar()},
                    {left.getHorizontalScrollBar(), right.getHorizontalScrollBar()}};
        }

        void on(boolean on) {
            for (int axis = 0; axis < 2; axis++) {
                for (int side = 0; side < 2; side++) {
                    JScrollBar from = bars[axis][side], to = bars[axis][1 - side];
                    int slot = axis * 2 + side;
                    if (!on) {
                        if (listeners[slot] != null) from.getModel().removeChangeListener(listeners[slot]);
                        listeners[slot] = null;
                        continue;
                    }
                    if (listeners[slot] != null) continue;
                    listeners[slot] = ev -> {
                        if (busy) return;
                        busy = true;
                        try { to.setValue(from.getValue()); } finally { busy = false; }
                    };
                    from.getModel().addChangeListener(listeners[slot]);
                }
                // Ticking brings the right pane to where the left one is.
                if (on) bars[axis][1].setValue(bars[axis][0].getValue());
            }
        }
    }

    private static JLabel chip(String text, Color background) {
        JLabel l = Ui.bold(osertsuite.i18n.I18n.t(text));
        l.setOpaque(true);
        l.setBackground(background);
        l.setForeground(osertsuite.ui.Theme.TEXT);
        return l;
    }
}
