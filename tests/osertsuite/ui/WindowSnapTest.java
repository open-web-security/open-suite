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

        Harness.test("a desktop that moves windows is given one that is dragged, once for each drag, and keeps what it made of it", () -> withDesktop((d, f, bar) -> {
            Rectangle start = f.getBounds();
            Point hold = new Point(600, 210);
            mouse(bar, MouseEvent.MOUSE_PRESSED, hold);
            mouse(bar, MouseEvent.MOUSE_DRAGGED, new Point(603, 212));
            Expect.equal(d.log() + f.getBounds().equals(start), "true", "a click with a shake is not a drag");
            mouse(bar, MouseEvent.MOUSE_DRAGGED, new Point(700, 300));
            mouse(bar, MouseEvent.MOUSE_DRAGGED, new Point(720, 310));
            Expect.equal(d.log(), "move from 600,210 ", "asked once, with where it is held");
            Expect.equal(f.getBounds(), start, "and not moved here");
            // The desktop moved it, perhaps back to where it was, and ends with an event or two of its own, however long that took.
            d.moved(f);
            for (int i = 1; i <= 9; i++) later(bar, new Point(705, 305), i * TitleBar.DESKTOP_MILLIS);
            mouse(bar, MouseEvent.MOUSE_RELEASED, new Point(705, 305));
            Expect.equal(f.getBounds() + d.log(), start + "", "left as the desktop left it, and nothing called off");
            mouse(bar, MouseEvent.MOUSE_PRESSED, hold);
            mouse(bar, MouseEvent.MOUSE_DRAGGED, new Point(700, 300));
            Expect.equal(d.log(), "move from 600,210 ", "the next drag is the desktop's too");
        }));

        Harness.test("let go before the desktop has begun, the move is called off", () -> withDesktop((d, f, bar) -> {
            mouse(bar, MouseEvent.MOUSE_PRESSED, new Point(600, 210));
            mouse(bar, MouseEvent.MOUSE_DRAGGED, new Point(700, 300));
            mouse(bar, MouseEvent.MOUSE_RELEASED, new Point(700, 300));
            Expect.equal(d.log(), "move from 600,210 cancel ", "asked, and called off");
        }));

        Harness.test("a desktop that says it moves windows and does not is found out, for that window alone", () -> withDesktop((d, f, bar) -> {
            mouse(bar, MouseEvent.MOUSE_PRESSED, new Point(600, 210));
            mouse(bar, MouseEvent.MOUSE_DRAGGED, new Point(650, 250));
            for (int i = 0; i <= TitleBar.DESKTOP_EVENTS; i++) later(bar, new Point(660 + i, 260), TitleBar.DESKTOP_MILLIS + 10 + i);
            Expect.equal(f.getLocation(), new Point(360 + TitleBar.DESKTOP_EVENTS, 250), "moved here after all, from where it was held");
            mouse(bar, MouseEvent.MOUSE_RELEASED, new Point(660 + TitleBar.DESKTOP_EVENTS, 260));
            mouse(bar, MouseEvent.MOUSE_PRESSED, new Point(660, 260));
            mouse(bar, MouseEvent.MOUSE_DRAGGED, new Point(700, 300));
            Expect.equal(d.log(), "move from 600,210 cancel ", "and it is not asked for this window again");
            // The pointer left the window before that could be seen, and nothing more was heard of the drag.
            JFrame g = window();
            TitleBar other = find(g.getContentPane());
            for (int i = 0; i < 2; i++) { mouse(other, MouseEvent.MOUSE_PRESSED, new Point(600, 210)); mouse(other, MouseEvent.MOUSE_DRAGGED, new Point(700, 300)); }
            Expect.equal(d.log(), "move from 600,210 ", "another window is asked for, once");
            Expect.equal(g.getLocation(), new Point(400, 290), "and the second time moved here");
            g.dispose();
        }));

        Harness.test("what is asked of a Linux desktop is all there in this Java", () -> {
            if (osertsuite.core.Os.MAC || osertsuite.core.Os.WINDOWS) { Expect.isTrue(DesktopMove.forThisSystem() == DesktopMove.NONE, "there is none to ask here"); return; }
            try { new DesktopMove.X11(); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError e) { throw new AssertionError("windows would no longer be moved by the desktop: " + e, e); }
            if (GraphicsEnvironment.isHeadless()) return;
            Expect.isFalse(DesktopMove.forThisSystem().start(new JFrame("not shown"), new Point(1, 1), DesktopMove.MOVE), "a window that is not on the screen is not taken");
        });

        Harness.test("the title bar does it: dragged to the left edge, then pulled away again", () -> {
            if (GraphicsEnvironment.isHeadless()) return;
            boolean was = TitleBar.snapping;
            DesktopMove.Mover desktop = TitleBar.desktop;
            try {
                SwingUtilities.invokeAndWait(() -> {
                    TitleBar.desktop = DesktopMove.NONE;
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
            } finally { TitleBar.snapping = was; TitleBar.desktop = desktop; }
        });
    }

    /** A desktop that takes every window it is given, and does nothing with it until it is told to. */
    private static final class Desktop implements DesktopMove.Mover {
        private final StringBuilder log = new StringBuilder();
        @Override public boolean start(Frame frame, Point held, int how) { log.append(how == DesktopMove.MOVE ? "move" : "resize " + how).append(" from ").append(held.x).append(',').append(held.y).append(' '); return true; }
        @Override public void cancel(Frame frame) { log.append("cancel "); }
        /** What it was asked for since this was last looked at. */
        String log() { String all = log.toString(); log.setLength(0); return all; }
        void moved(JFrame f) { for (java.awt.event.ComponentListener l : f.getComponentListeners()) l.componentMoved(new java.awt.event.ComponentEvent(f, java.awt.event.ComponentEvent.COMPONENT_MOVED)); }
    }

    private interface Dragging { void with(Desktop desktop, JFrame frame, TitleBar bar); }

    private static JFrame window() {
        JFrame f = new JFrame("desktop");
        TitleBar.install(f, new JMenuBar());
        f.setBounds(300, 200, 800, 500);
        return f;
    }

    private static void withDesktop(Dragging drag) {
        if (GraphicsEnvironment.isHeadless()) return;
        DesktopMove.Mover was = TitleBar.desktop;
        Desktop d = new Desktop();
        TitleBar.desktop = d;
        try {
            osertsuite.testkit.Screen.onEdt(() -> {
                JFrame f = window();
                try { drag.with(d, f, find(f.getContentPane())); } finally { f.dispose(); }
                return null;
            });
        } finally { TitleBar.desktop = was; }
    }

    /** A drag that is told of this much later. */
    private static void later(TitleBar bar, Point screen, int millis) {
        MouseEvent e = new MouseEvent(bar, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis() + millis, MouseEvent.BUTTON1_DOWN_MASK, 5, 5, screen.x, screen.y, 1, false, MouseEvent.BUTTON1);
        for (java.awt.event.MouseMotionListener l : bar.getMouseMotionListeners()) l.mouseDragged(e);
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
