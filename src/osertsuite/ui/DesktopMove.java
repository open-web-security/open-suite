package osertsuite.ui;

import osertsuite.core.Debug;

import java.awt.Component;
import java.awt.Cursor;
import java.awt.Frame;
import java.awt.Point;
import java.awt.geom.AffineTransform;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Has a Linux desktop move and resize a window that draws its own title bar, as it does every other window: with its own snapping,
 * tiling and effects. That is asked of the window manager by a _NET_WM_MOVERESIZE message (Extended Window Manager Hints), also under
 * Wayland, where the suite is an X11 program. Java has no call for it, so its own X11 code is used, which the jar's Add-Opens
 * and the AppImage's launcher let this class reach. Where that cannot be, or the window manager does not know the message, the
 * title bar does it itself.
 */
final class DesktopMove {

    private DesktopMove() {}

    /** What takes a window over while the button is down. */
    interface Mover {
        /**
         * @param held where the pointer was on the screen when the button went down
         * @param how  {@link #MOVE}, or the edge or corner that is pulled, as the cursor for it
         * @return false when the window is not taken
         */
        boolean start(Frame frame, Point held, int how);

        /** The button is up, or the window is moved here after all: a move that is only now beginning is not to. */
        default void cancel(Frame frame) { }
    }

    static final int MOVE = -1;
    static final Mover NONE = (frame, held, how) -> false;

    /** What there is for the system this runs on: nothing to ask on macOS and Windows. */
    static Mover forThisSystem() { return osertsuite.core.Os.MAC || osertsuite.core.Os.WINDOWS ? NONE : new WindowManager(); }

    private static final class WindowManager implements Mover {
        private static final int MOVING = 8, CANCEL = 11;
        private X11 x11;
        private boolean unreachable;   // found out once

        @Override public boolean start(Frame frame, Point held, int how) { return send(frame, held, how == MOVE ? MOVING : edge(how)); }
        @Override public void cancel(Frame frame) { send(frame, new Point(), CANCEL); }

        /** The edges and corners as the message numbers them: from the top left, clockwise. */
        private static int edge(int cursor) {
            return java.util.List.of(Cursor.NW_RESIZE_CURSOR, Cursor.N_RESIZE_CURSOR, Cursor.NE_RESIZE_CURSOR, Cursor.E_RESIZE_CURSOR,
                    Cursor.SE_RESIZE_CURSOR, Cursor.S_RESIZE_CURSOR, Cursor.SW_RESIZE_CURSOR, Cursor.W_RESIZE_CURSOR).indexOf(cursor);
        }

        private boolean send(Frame frame, Point at, int direction) {
            if (unreachable) return false;
            try {
                if (x11 == null) x11 = new X11();
                return x11.moveResize(frame, at, direction, direction != CANCEL);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                unreachable = true;
                Debug.log("windows are not moved by the desktop: " + e);
                return false;
            }
        }
    }

    /** The parts of Java's X11 code that this takes, all found before any is used. */
    static final class X11 {
        private static final int CLIENT_MESSAGE = 33, LONGS = 32, LEFT_BUTTON = 1, FROM_AN_APPLICATION = 1;
        private static final long TO_THE_WINDOW_MANAGER = 1L << 20 | 1L << 19;   // SubstructureRedirectMask, SubstructureNotifyMask

        private final Class<?> toolkit = type("sun.awt.X11.XToolkit");
        private final Method lock, unlock, components, peer, window, display, root, atom, atomNumber, atoms, contains, ungrab, ownGrab, send, flush,
                setType, setWindow, setMessage, setFormat, setData, pointer, dispose;
        private final Constructor<?> event;

        X11() throws ReflectiveOperationException {
            Class<?> awt = type("sun.awt.SunToolkit"), base = type("sun.awt.X11.XBaseWindow"), xAtom = type("sun.awt.X11.XAtom"),
                    xlib = type("sun.awt.X11.XlibWrapper"), message = type("sun.awt.X11.XClientMessageEvent");
            lock = method(awt, "awtLock");
            unlock = method(awt, "awtUnlock");
            components = method(type("sun.awt.AWTAccessor"), "getComponentAccessor");
            peer = method(type("sun.awt.AWTAccessor$ComponentAccessor"), "getPeer", Component.class);
            window = method(base, "getWindow");
            display = method(toolkit, "getDisplay");
            root = method(toolkit, "getDefaultRootWindow");
            atom = method(xAtom, "get", String.class);
            atomNumber = method(xAtom, "getAtom");
            atoms = method(xAtom, "getAtomListPropertyList", long.class);
            contains = method(type("sun.awt.X11.XAtomList"), "contains", xAtom);
            ungrab = method(xlib, "XUngrabPointer", long.class, long.class);
            ownGrab = method(type("sun.awt.X11.XAwtState"), "setAutoGrabWindow", base);
            send = method(xlib, "XSendEvent", long.class, long.class, boolean.class, long.class, long.class);
            flush = method(xlib, "XFlush", long.class);
            setType = method(message, "set_type", int.class);
            setWindow = method(message, "set_window", long.class);
            setMessage = method(message, "set_message_type", long.class);
            setFormat = method(message, "set_format", int.class);
            setData = method(message, "set_data", int.class, long.class);
            pointer = method(message, "getPData");
            dispose = method(message, "dispose");
            event = message.getDeclaredConstructor();
            event.setAccessible(true);
        }

        private static Class<?> type(String name) {
            try { return Class.forName(name, false, null); }   // not started: that is for the toolkit to do
            catch (ClassNotFoundException e) { throw new NoClassDefFoundError(name); }
        }

        private static Method method(Class<?> type, String name, Class<?>... takes) throws ReflectiveOperationException {
            Method m = type.getDeclaredMethod(name, takes);
            m.setAccessible(true);
            return m;
        }

        /** Send the message for this window; false when the window manager does not know it, or the window is not on the screen. */
        boolean moveResize(Frame frame, Point at, int direction, boolean letGo) throws ReflectiveOperationException {
            if (!toolkit.isInstance(java.awt.Toolkit.getDefaultToolkit())) return false;
            Object shell = peer.invoke(components.invoke(null), frame);
            if (shell == null) return false;
            AffineTransform scale = frame.getGraphicsConfiguration().getDefaultTransform();
            lock.invoke(null);
            try {
                long screen = (Long) display.invoke(null), top = (Long) root.invoke(null);
                Object message = atom.invoke(null, "_NET_WM_MOVERESIZE");
                if (!(Boolean) contains.invoke(atoms.invoke(atom.invoke(null, "_NET_SUPPORTED"), top), message)) return false;
                if (letGo) {
                    // The button that is down has the pointer held for this program, and the window manager could not take it. Java
                    // holds it for the window as well, until it is told of the release, which under X11 only the window manager is.
                    ungrab.invoke(null, screen, 0L);
                    ownGrab.invoke(null, (Object) null);
                }
                Object e = event.newInstance();
                try {
                    setType.invoke(e, CLIENT_MESSAGE);
                    setWindow.invoke(e, window.invoke(shell));
                    setMessage.invoke(e, atomNumber.invoke(message));
                    setFormat.invoke(e, LONGS);
                    long[] data = { Math.round(at.x * scale.getScaleX()), Math.round(at.y * scale.getScaleY()), direction, LEFT_BUTTON, FROM_AN_APPLICATION };
                    for (int i = 0; i < data.length; i++) setData.invoke(e, i, data[i]);
                    send.invoke(null, screen, top, false, TO_THE_WINDOW_MANAGER, pointer.invoke(e));
                    flush.invoke(null, screen);
                } finally { dispose.invoke(e); }
                return true;
            } finally { unlock.invoke(null); }
        }
    }
}
