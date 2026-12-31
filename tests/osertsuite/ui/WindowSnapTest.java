package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JFrame;
import javax.swing.JMenuBar;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.MouseEvent;

/** A window dragged by our own title bar snaps at the edges of the screen, as Windows does for its own title bars. */
public final class WindowSnapTest {
    private static final Rectangle SCREEN = new Rectangle(0, 0, 1920, 1080), USABLE = new Rectangle(0, 0, 1920, 1040);

    public void run() {
        Harness.suite("window snapping");

        Harness.test("let go away from every edge, the window stays where it was dropped", () -> {
            Expect.isTrue(WindowSnap.target(new Point(900, 500), SCREEN, USABLE) == null, "the middle");
            Expect.isTrue(WindowSnap.target(new Point(900, 1079), SCREEN, USABLE) == null, "the bottom edge away from its corners");
        });

        Harness.test("the top edge fills the screen and a side edge takes that half", () -> {
            Expect.isTrue(WindowSnap.target(new Point(900, 0), SCREEN, USABLE) == USABLE, "top: maximised");
            Expect.equal(WindowSnap.target(new Point(0, 500), SCREEN, USABLE), new Rectangle(0, 0, 960, 1040), "left half, clear of the taskbar");
            Expect.equal(WindowSnap.target(new Point(1919, 500), SCREEN, USABLE), new Rectangle(960, 0, 960, 1040), "right half");
        });

        Harness.test("a corner takes that quarter", () -> {
            Expect.equal(WindowSnap.target(new Point(0, 0), SCREEN, USABLE), new Rectangle(0, 0, 960, 520), "top left");
            Expect.equal(WindowSnap.target(new Point(1919, 3), SCREEN, USABLE), new Rectangle(960, 0, 960, 520), "top right, a little down the side");
            Expect.equal(WindowSnap.target(new Point(10, 1079), SCREEN, USABLE), new Rectangle(0, 520, 960, 520), "bottom left, a little along the bottom");
            Expect.equal(WindowSnap.target(new Point(1919, 1079), SCREEN, USABLE), new Rectangle(960, 520, 960, 520), "bottom right");
        });

        Harness.test("a second screen snaps within itself, and an odd width leaves no gap", () -> {
            Rectangle second = new Rectangle(1920, 0, 1367, 768), usable = new Rectangle(1920, 0, 1367, 728);
            Rectangle l = WindowSnap.target(new Point(1920, 300), second, usable), r = WindowSnap.target(new Point(3286, 300), second, usable);
            Expect.equal(l, new Rectangle(1920, 0, 683, 728), "left half of the second screen");
            Expect.equal(r, new Rectangle(2603, 0, 684, 728), "right half takes the odd pixel");
        });

        Harness.test("pulled away, the window has its old size and stays under the pointer", () -> {
            Rectangle now = new Rectangle(0, 0, 1920, 1040), before = new Rectangle(300, 200, 1000, 700);
            Rectangle b = WindowSnap.pulled(new Point(1440, 30), new Point(1440, 12), now, before);
            Expect.equal(b, new Rectangle(690, 18, 1000, 700), "three quarters of the way across, as it was held");
        });

        Harness.test("windows and Linux snap, which no desktop does for a window that draws its own title bar; macOS does not", () ->
                Expect.equal(TitleBar.snapping, !osertsuite.core.Os.MAC, "snapping by platform"));

        Harness.test("the title bar does it: dragged to the left edge, then pulled away again", () -> {
            if (GraphicsEnvironment.isHeadless()) return;
            boolean was = TitleBar.snapping;
            try {
                SwingUtilities.invokeAndWait(() -> {
                    TitleBar.snapping = true;
                    JFrame f = new JFrame("snap");
                    TitleBar.install(f, new JMenuBar());
                    GraphicsConfiguration gc = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration();
                    Rectangle screen = gc.getBounds();
                    Insets in = Toolkit.getDefaultToolkit().getScreenInsets(gc);
                    Rectangle usable = new Rectangle(screen.x + in.left, screen.y + in.top, screen.width - in.left - in.right, screen.height - in.top - in.bottom);
                    Rectangle start = new Rectangle(screen.x + 200, screen.y + 100, 800, 500);
                    f.setBounds(start);
                    TitleBar bar = find(f.getContentPane());
                    // Held 300 across and 10 down the bar, taken to the left edge and let go.
                    Point hold = new Point(start.x + 300, start.y + 10), edge = new Point(screen.x, screen.y + screen.height / 2);
                    mouse(bar, MouseEvent.MOUSE_PRESSED, hold);
                    mouse(bar, MouseEvent.MOUSE_DRAGGED, edge);
                    Expect.equal(f.getLocation(), new Point(edge.x - 300, edge.y - 10), "it follows the pointer");
                    mouse(bar, MouseEvent.MOUSE_RELEASED, edge);
                    Expect.equal(f.getBounds(), new Rectangle(usable.x, usable.y, usable.width / 2, usable.height), "let go at the left edge: the left half");

                    // Pulled away by the bar: the old size again.
                    Point hold2 = new Point(usable.x + usable.width / 4, usable.y + 10), to = new Point(screen.x + screen.width / 2, screen.y + screen.height / 2);
                    mouse(bar, MouseEvent.MOUSE_PRESSED, hold2);
                    mouse(bar, MouseEvent.MOUSE_DRAGGED, to);
                    Expect.equal(f.getSize(), start.getSize(), "its size from before the snap");
                    Expect.isTrue(Math.abs(f.getX() - (to.x - 400)) <= 1 && f.getY() == to.y - 10, "half way across, as it was held: " + f.getLocation());
                    mouse(bar, MouseEvent.MOUSE_RELEASED, to);
                    Expect.equal(f.getSize(), start.getSize(), "let go in the middle: left as it is");

                    // The top edge maximises.
                    Point hold3 = new Point(f.getX() + 100, f.getY() + 10), top = new Point(screen.x + screen.width / 2, screen.y);
                    mouse(bar, MouseEvent.MOUSE_PRESSED, hold3);
                    mouse(bar, MouseEvent.MOUSE_DRAGGED, top);
                    mouse(bar, MouseEvent.MOUSE_RELEASED, top);
                    // A display with no window manager (the CI machine's) cannot maximise at all, and the frame says so by staying as it is.
                    if (Toolkit.getDefaultToolkit().isFrameStateSupported(Frame.MAXIMIZED_BOTH))
                        Expect.isTrue((f.getExtendedState() & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH, "let go at the top edge: maximised");

                    // Switched off (macOS), a drag to the edge only moves the window.
                    TitleBar.snapping = false;
                    JFrame g = new JFrame("no snap");
                    TitleBar.install(g, new JMenuBar());
                    g.setBounds(start);
                    TitleBar bar2 = find(g.getContentPane());
                    mouse(bar2, MouseEvent.MOUSE_PRESSED, hold);
                    mouse(bar2, MouseEvent.MOUSE_DRAGGED, edge);
                    mouse(bar2, MouseEvent.MOUSE_RELEASED, edge);
                    Expect.equal(g.getSize(), start.getSize(), "off: the size is kept");
                    f.dispose(); g.dispose();
                });
            } catch (Exception e) {
                throw new RuntimeException(e.getCause() != null ? e.getCause() : e);
            } finally { TitleBar.snapping = was; }
        });
    }

    private static void mouse(TitleBar bar, int id, Point screen) {
        int mods = id == MouseEvent.MOUSE_RELEASED ? 0 : MouseEvent.BUTTON1_DOWN_MASK;
        MouseEvent e = new MouseEvent(bar, id, System.currentTimeMillis(), mods, 5, 5, screen.x, screen.y, 1, false, MouseEvent.BUTTON1);
        for (java.awt.event.MouseListener l : bar.getMouseListeners()) {
            if (id == MouseEvent.MOUSE_PRESSED) l.mousePressed(e);
            else if (id == MouseEvent.MOUSE_RELEASED) l.mouseReleased(e);
        }
        if (id == MouseEvent.MOUSE_DRAGGED) for (java.awt.event.MouseMotionListener l : bar.getMouseMotionListeners()) l.mouseDragged(e);
    }

    private static TitleBar find(Container c) {
        for (Component k : c.getComponents()) {
            if (k instanceof TitleBar t) return t;
            if (k instanceof Container n) { TitleBar t = find(n); if (t != null) return t; }
        }
        throw new IllegalStateException("no title bar");
    }
}
