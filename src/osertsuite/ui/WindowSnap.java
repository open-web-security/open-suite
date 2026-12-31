package osertsuite.ui;

import java.awt.Point;
import java.awt.Rectangle;

/**
 * Where a window dragged by our own title bar lands when it is let go at an
 * edge of the screen, as the desktop does for a window with its own title bar:
 * the top edge fills the screen, a side edge takes that half, and a corner
 * takes that quarter. A frame that draws its own title bar gets none of this
 * from Windows, so the title bar does it.
 */
final class WindowSnap {
    private WindowSnap() { }

    /** How near an edge of the screen the pointer must be let go, in pixels. */
    static final int REACH = 2;

    /**
     * The bounds to give the window, or null to leave it where it was dropped.
     *
     * @param pointer where the button was let go, on the screen
     * @param screen  the whole of the screen the pointer is on
     * @param usable  that screen without the taskbar: what a snapped window may cover
     * @return {@code usable} itself (the same object) when the window is to be maximised
     */
    static Rectangle target(Point pointer, Rectangle screen, Rectangle usable) {
        if (pointer == null || screen == null || usable == null) return null;
        boolean left = pointer.x <= screen.x + REACH - 1, right = pointer.x >= screen.x + screen.width - REACH;
        boolean top = pointer.y <= screen.y + REACH - 1, bottom = pointer.y >= screen.y + screen.height - REACH;
        // A corner reaches a little way along its two edges, so it can be hit without pixel aim.
        int cx = Math.max(REACH, screen.width / 25), cy = Math.max(REACH, screen.height / 12);
        boolean nearLeft = pointer.x < screen.x + cx, nearRight = pointer.x >= screen.x + screen.width - cx;
        boolean nearTop = pointer.y < screen.y + cy, nearBottom = pointer.y >= screen.y + screen.height - cy;
        int halfW = usable.width / 2, halfH = usable.height / 2;
        int restW = usable.width - halfW, restH = usable.height - halfH;
        boolean west = left || top && nearLeft || bottom && nearLeft;
        boolean east = right || top && nearRight || bottom && nearRight;
        boolean north = top || (left || right) && nearTop;
        boolean south = bottom || (left || right) && nearBottom;
        if (!(left || right || top || bottom)) return null;
        if (west && north) return new Rectangle(usable.x, usable.y, halfW, halfH);
        if (east && north) return new Rectangle(usable.x + halfW, usable.y, restW, halfH);
        if (west && south) return new Rectangle(usable.x, usable.y + halfH, halfW, restH);
        if (east && south) return new Rectangle(usable.x + halfW, usable.y + halfH, restW, restH);
        if (top) return usable;
        if (west) return new Rectangle(usable.x, usable.y, halfW, usable.height);
        if (east) return new Rectangle(usable.x + halfW, usable.y, restW, usable.height);
        return null;   // the bottom edge away from its corners
    }

    /**
     * The bounds of a maximised or snapped window as it is pulled away by its title bar: its size from
     * before, under the pointer at the same share of the way across the bar.
     *
     * @param pointer where the pointer is now, on the screen
     * @param pressed where the button went down, on the screen
     * @param now     the window's bounds while maximised or snapped
     * @param before  the window's bounds before that; only the size is used
     */
    static Rectangle pulled(Point pointer, Point pressed, Rectangle now, Rectangle before) {
        double across = now.width <= 0 ? 0.5 : Math.max(0, Math.min(1, (pressed.x - now.x) / (double) now.width));
        int x = pointer.x - (int) Math.round(before.width * across);
        int y = pointer.y - Math.max(0, pressed.y - now.y);
        return new Rectangle(x, y, before.width, before.height);
    }
}
