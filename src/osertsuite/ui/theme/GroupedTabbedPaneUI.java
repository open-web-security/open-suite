package osertsuite.ui.theme;

import osertsuite.ui.Theme;

import java.awt.*;

/**
 * Flat tabs whose last few sit in one rounded box, as in the
 * Issues tab's "In-band | Request | Response": the first of the group is a
 * label that cannot be chosen, the others are tabs filled when chosen and never
 * underlined.
 */
public class GroupedTabbedPaneUI extends FlatTabbedPaneUI {

    /**
     * The box's fill and edge come from the theme at each paint, so the dark theme has its own: the fill is
     * the selection tint, the edge lies partway from the background to the control colour the chosen tab is
     * filled with (#9BB7D0 in the light theme).
     */
    private static Color box() { return Theme.CONTROL_TINT; }
    private static Color edge() { return mix(Theme.BG, Theme.CONTROL, 0.45); }

    /** {@code from}, moved the fraction {@code t} of the way towards {@code to}. */
    static Color mix(Color from, Color to, double t) {
        return new Color(
                (int) Math.round(from.getRed() + (to.getRed() - from.getRed()) * t),
                (int) Math.round(from.getGreen() + (to.getGreen() - from.getGreen()) * t),
                (int) Math.round(from.getBlue() + (to.getBlue() - from.getBlue()) * t));
    }
    private final int from;

    /** @param from the index of the group's first tab, its label */
    public GroupedTabbedPaneUI(int from) { this.from = from; }

    private boolean grouped(int i) { return i >= from; }

    /** The box sits inside the tab's height, clear of the row's hairline. */
    private Rectangle box(int x, int y, int w, int h) { return new Rectangle(x, y + 3, w, h - 7); }

    @Override protected void paintTabBackground(Graphics g, int p, int i, int x, int y, int w, int h, boolean sel) {
        if (!grouped(i)) { super.paintTabBackground(g, p, i, x, y, w, h, sel); return; }
        if (i == from) x += 8;
        if (i == from) w -= 8;
        Rectangle b = box(x, y, w, h);
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        boolean first = i == from, last = i == tabPane.getTabCount() - 1;
        int arc = 6;
        Shape shape;
        if (first || last) {
            java.awt.geom.Area a = new java.awt.geom.Area(new java.awt.geom.RoundRectangle2D.Double(b.x, b.y, b.width, b.height, arc, arc));
            // Square the edge that meets a neighbour.
            a.add(new java.awt.geom.Area(new Rectangle(first ? b.x + b.width - arc : b.x, b.y, arc, b.height)));
            shape = a;
        } else {
            shape = b;
        }
        g2.setColor(sel ? Theme.CONTROL : box());
        g2.fill(shape);
        g2.setColor(edge());
        g2.draw(new java.awt.geom.Area(shape));
        g2.dispose();
    }

    @Override protected void paintTabBorder(Graphics g, int p, int i, int x, int y, int w, int h, boolean sel) {
        if (!grouped(i)) super.paintTabBorder(g, p, i, x, y, w, h, sel);
    }

    @Override protected void paintText(Graphics g, int p, Font font, FontMetrics fm, int i, String title, Rectangle r, boolean sel) {
        if (!grouped(i)) { super.paintText(g, p, font, fm, i, title, r, sel); return; }
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.textSmoothing(g2);
        g2.setFont(font);
        g2.setColor(sel ? Color.WHITE : Theme.TEXT);
        g2.drawString(title, r.x, r.y + fm.getAscent());
        g2.dispose();
    }

    @Override protected void paintIcon(Graphics g, int p, int i, javax.swing.Icon icon, Rectangle r, boolean sel) {
        if (icon != null) icon.paintIcon(tabPane, g, r.x, r.y);
    }

    @Override protected int calculateTabWidth(int p, int i, FontMetrics fm) {
        int w = super.calculateTabWidth(p, i, fm);
        return i == from ? w + 8 : w;
    }
}
