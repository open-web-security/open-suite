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
            // A brighter shade than the main tabs' line.
            g2.setColor(Theme.dark ? Theme.ACCENT : Theme.ACCENT_BRIGHT);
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
     * One tab of an expanded group: the group's block and its tabs are one
     * bar in the group's colour inside a hairline of a deeper shade, rounded only at the bar's ends, with
     * a line of that shade between the parts. The chosen tab has the accent along its foot.
     */
    private void paintGroupMember(Graphics2D g2, int i, int x, int y, int w, int h, boolean sel, Color group) {
        boolean afterHeader = i > 0 && TabStrip.isGroupHeader(tabPane, i - 1);
        boolean last = groupColorAt(i + 1) == null;
        // The group's block leaves its right gap unpainted, so the first member
        // reaches back over it; later members already meet their neighbour.
        int x0 = afterHeader ? Math.max(0, x - GAP) : x;
        int x1 = last ? x + w - GAP : x + w;
        g2.clipRect(x0, y, x1 - x0, h);
        // The bar this part shows a piece of: it runs on past the left edge, and past the right unless this is the end.
        RoundRectangle2D.Float bar = new RoundRectangle2D.Float(x0 - 20, y, (x1 - x0) + 20 + (last ? 0 : 20), h, 8, 8);
        g2.setColor(group);
        g2.fill(bar);
        g2.setColor(TabStrip.groupLine(group));
        g2.setStroke(new BasicStroke(1f));
        g2.draw(new RoundRectangle2D.Float(bar.x + 0.5f, bar.y + 0.5f, bar.width - 1, bar.height - 1, 8, 8));
        g2.fillRect(x0, y, 1, h);   // the line between this part and the one before
        if (sel) {
            // Over the hairline at the foot, marking the chosen tab.
            g2.setColor(Theme.dark ? Theme.ACCENT : Theme.ACCENT_BRIGHT);
            java.awt.geom.Area foot = new java.awt.geom.Area(bar);
            foot.intersect(new java.awt.geom.Area(new Rectangle(x0 + 1, y + h - 2, x1 - x0, 2)));
            g2.fill(foot);
        }
    }

    @Override protected void paintTabBorder(Graphics g, int p, int i, int x, int y, int w, int h, boolean sel) {}
}
