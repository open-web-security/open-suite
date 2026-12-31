package osertsuite.ui;

import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * Drag and drop on the main tool strip: press a tab, drag along the strip, and
 * let go where it should go. While the drag lasts the strip shows a line where
 * the tab will land and dims the tab being moved, and the cursor says it is
 * being moved; letting go away from the strip puts nothing anywhere.
 * A right click asks the host for the tab's menu. A press that does not move is
 * an ordinary click.
 */
final class TabReorder {
    /** What happens with the result; the strip itself is rearranged by the host. */
    interface Host {
        /** The tool was dropped at this place on the strip, counted among the other tabs. */
        void moved(String name, int index);
        /** The right-click menu of a tab, or null for none. */
        JPopupMenu menuFor(String name);
        /** Where a tab dropped at this place would land: pinned tabs stay among the pinned, the others among the others. */
        default int landing(String name, int index) { return index; }
    }

    private static final int SLOP = 5;
    private static final String DROP = "osertsuite.tabs.drop";

    private final JTabbedPane tabs;
    private final Host host;
    private String name;
    private int from = -1, startX, startY, drop = -1;
    private boolean dragging;
    private Cursor before;

    TabReorder(JTabbedPane tabs, Host host) {
        this.tabs = tabs;
        this.host = host;
        MouseAdapter m = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { press(e); }
            @Override public void mouseDragged(MouseEvent e) { drag(e); }
            @Override public void mouseReleased(MouseEvent e) { release(e); }
        };
        tabs.addMouseListener(m);
        tabs.addMouseMotionListener(m);
    }

    private void press(MouseEvent e) {
        finish();
        int i = tabs.indexAtLocation(e.getX(), e.getY());
        if (i < 0) return;
        String tab = SuiteFrame.plainTitle(tabs.getTitleAt(i));
        if (e.isPopupTrigger() || SwingUtilities.isRightMouseButton(e)) {
            JPopupMenu menu = host.menuFor(tab);
            if (menu != null) menu.show(tabs, e.getX(), e.getY());
            return;
        }
        if (!SwingUtilities.isLeftMouseButton(e)) return;
        name = tab; from = i; startX = e.getX(); startY = e.getY();
    }

    private void drag(MouseEvent e) {
        if (from < 0 || name == null) return;
        if (!dragging) {
            if (Math.abs(e.getX() - startX) < SLOP && Math.abs(e.getY() - startY) < SLOP) return;
            dragging = true;
            before = tabs.getCursor();
            tabs.setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        }
        drop = onStrip(e.getY()) ? host.landing(name, slot(e.getX())) : -1;
        tabs.putClientProperty(DROP, new int[] { drop, from });
        tabs.repaint();
    }

    private void release(MouseEvent e) {
        boolean was = dragging;
        int at = drop;
        String moving = name;
        int index = from;
        finish();
        if (was && at >= 0 && moving != null && at != index) host.moved(moving, at);
    }

    private void finish() {
        if (dragging && before != null) tabs.setCursor(before);
        boolean paint = tabs.getClientProperty(DROP) != null;
        tabs.putClientProperty(DROP, null);
        dragging = false; name = null; from = -1; drop = -1; before = null;
        if (paint) tabs.repaint();
    }

    /** Whether a height is on the row of tabs, give or take one tab's height. */
    private boolean onStrip(int y) {
        if (tabs.getTabCount() == 0) return false;
        Rectangle b = tabs.getBoundsAt(0);
        return b != null && y >= b.y - b.height && y <= b.y + 2 * b.height;
    }

    /** Where the dragged tab lands among the others: the number of other tabs whose middle is left of the pointer. */
    private int slot(int x) {
        int n = 0;
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (i == from) continue;
            Rectangle b = tabs.getBoundsAt(i);
            if (b != null && b.x + b.width / 2 < x) n++;
        }
        return n;
    }

    /** Paint the drop line and the dimmed tab; a strip calls this from its paint after its own. */
    static void paintFeedback(JTabbedPane t, Graphics g) {
        if (!(t.getClientProperty(DROP) instanceof int[] state)) return;
        int drop = state[0], from = state[1];
        if (from < 0 || from >= t.getTabCount()) return;
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            Rectangle moving = t.getBoundsAt(from);
            if (moving != null) {
                g2.setComposite(AlphaComposite.SrcOver.derive(0.45f));
                g2.setColor(Theme.TEXT);
                g2.fillRect(moving.x, moving.y, moving.width, moving.height);
            }
            if (drop < 0) return;
            // The line goes between the tabs it would sit between, counting the others only.
            int x, y, h;
            java.util.List<Rectangle> others = new java.util.ArrayList<>();
            for (int i = 0; i < t.getTabCount(); i++) if (i != from && t.getBoundsAt(i) != null) others.add(t.getBoundsAt(i));
            if (others.isEmpty()) return;
            if (drop < others.size()) { Rectangle r = others.get(drop); x = r.x; y = r.y; h = r.height; }
            else { Rectangle r = others.get(others.size() - 1); x = r.x + r.width; y = r.y; h = r.height; }
            g2.setComposite(AlphaComposite.SrcOver);
            g2.setColor(Theme.CONTROL);
            g2.setStroke(new BasicStroke(3f));
            g2.drawLine(x, y + 2, x, y + h - 2);
        } finally {
            g2.dispose();
        }
    }
}
