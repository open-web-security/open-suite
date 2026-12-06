package opensuite.ui.theme;

import opensuite.ui.TabStrip;
import opensuite.ui.Theme;

import java.awt.*;
import java.awt.geom.RoundRectangle2D;

/**
 * The numbered tabs of Repeater and Intruder: each tab is a small grey pill,
 * 26px tall with 6px between pills, and the selected one carries the accent
 * across its foot. The row is 46px tall and closed by one hairline.
 */
public class PillTabbedPaneUI extends FlatTabbedPaneUI {
    /** Space between two pills; part of each tab's width, left unpainted. */
    public static final int GAP = 6;
    public static final int HEIGHT = 26;

    @Override protected void installDefaults() {
        super.installDefaults();
        tabAreaInsets = new Insets(10, 10, 10, 11);
        tabInsets = new Insets(0, 0, 0, GAP);
        selectedTabPadInsets = new Insets(0, 0, 0, 0);
    }

    @Override protected Insets getTabInsets(int placement, int index) { return tabInsets; }
    @Override protected int calculateTabHeight(int p, int i, int fontHeight) { return HEIGHT; }
    @Override protected int calculateTabWidth(int p, int i, FontMetrics fm) {
        Component c = tabPane.getTabComponentAt(i);
        if (c != null) return c.getPreferredSize().width + GAP;
        return fm.stringWidth(String.valueOf(tabPane.getTitleAt(i))) + 37 + GAP;
    }

    @Override protected void paintTabBackground(Graphics g, int p, int i, int x, int y, int w, int h, boolean sel) {
        if ("+".equals(tabPane.getTitleAt(i))) return;
        // A tab group's block paints itself in its own colour.
        if (TabStrip.isGroupHeader(tabPane, i)) return;
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Color group = groupColorAt(i);
        if (group != null) {
            paintGroupMember(g2, i, x, y, w, h, sel, group);
            g2.dispose();
            return;
        }
        RoundRectangle2D pill = new RoundRectangle2D.Float(x, y, w - GAP, h, 8, 8);
        g2.setColor(Theme.SURFACE);
        g2.fill(pill);
        if (sel) {
            g2.clip(pill);
            // A brighter orange than the main tabs' line.
            g2.setColor(Theme.dark ? Theme.ACCENT : new Color(0xFF, 0x66, 0x33));
            g2.fillRect(x, y + h - 3, w - GAP, 3);
        }
        g2.dispose();
    }

    /** The group colour of the tab at {@code i}, or null when it stands on its own. */
    private Color groupColorAt(int i) {
        if (i < 0 || i >= tabPane.getTabCount()) return null;
        return TabStrip.groupColorOf(tabPane.getTabComponentAt(i));
    }

    /**
     * One tab of an expanded group, painted in the group's colour and joined
     * to its neighbours: the block and its tabs read as one bar, with a
     * hairline between them, rounded only at the bar's outer ends.
     */
    private void paintGroupMember(Graphics2D g2, int i, int x, int y, int w, int h, boolean sel, Color group) {
        boolean afterHeader = i > 0 && TabStrip.isGroupHeader(tabPane, i - 1);
        boolean afterMember = groupColorAt(i - 1) != null;
        boolean beforeMember = groupColorAt(i + 1) != null;
        boolean joinedLeft = afterHeader || afterMember;
        // The group's block leaves its right gap unpainted, so the first member
        // reaches back over it; later members already meet their neighbour.
        int x0 = afterHeader ? Math.max(0, x - GAP) : x;
        int x1 = beforeMember ? x + w : x + w - GAP;
        int width = Math.max(1, x1 - x0);
        g2.setColor(group);
        g2.fillRoundRect(x0, y, width, h, 8, 8);
        if (joinedLeft) g2.fillRect(x0, y, Math.min(8, width), h);
        if (beforeMember) g2.fillRect(Math.max(x0, x1 - 8), y, Math.min(8, width), h);
        if (joinedLeft) {
            g2.setColor(separator(group));
            g2.drawLine(x0, y + 2, x0, y + h - 3);
        }
        if (sel) {
            Color on = TabStrip.contrastOn(group);
            g2.setColor(new Color(on.getRed(), on.getGreen(), on.getBlue(), 150));
            g2.fillRect(x0, y + h - 3, width, 3);
        }
    }

    private static Color separator(Color c) {
        return new Color(c.getRed() * 2 / 3, c.getGreen() * 2 / 3, c.getBlue() * 2 / 3);
    }

    @Override protected void paintTabBorder(Graphics g, int p, int i, int x, int y, int w, int h, boolean sel) {}
}
