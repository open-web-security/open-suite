package osertsuite.testkit;

import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Working a tool's screen from a test as a person would: find what it shows, press its buttons, wait for what comes of it. */
public final class Screen {

    private Screen() {}

    /** Everything of one type inside a component, itself included, in the order it was added. */
    public static <T> List<T> all(Component root, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(root)) out.add(type.cast(root));
        if (root instanceof Container c) for (Component x : c.getComponents()) out.addAll(all(x, type));
        return out;
    }

    /** The only, or the first, component of a type. */
    public static <T> T first(Component root, Class<T> type) {
        List<T> found = all(root, type);
        if (found.isEmpty()) throw new AssertionError("no " + type.getSimpleName() + " on this screen");
        return found.get(0);
    }

    /** The button with this text, in either case: buttons are shown capitalised. */
    public static AbstractButton button(Component root, String text) {
        for (AbstractButton b : all(root, AbstractButton.class)) if (text.equalsIgnoreCase(b.getText())) return b;
        throw new AssertionError("no button \"" + text + "\" on this screen");
    }

    /** Press the button with this text. */
    public static void press(Component root, String text) { onEdt(() -> { button(root, text).doClick(0); return null; }); }

    /** All the text the labels and text areas of a screen show, a line for each. */
    public static String text(Component root) {
        return onEdt(() -> {
            StringBuilder sb = new StringBuilder();
            for (Component c : all(root, Component.class)) {
                if (c instanceof JLabel l && l.getText() != null) sb.append(l.getText()).append('\n');
                if (c instanceof JTextComponent t) sb.append(t.getText()).append('\n');
            }
            return sb.toString();
        });
    }

    /** The component whose tip says this: the drawn buttons have no text. */
    public static JComponent tipped(Component root, String words) {
        for (JComponent c : all(root, JComponent.class)) if (c.getToolTipText() != null && c.getToolTipText().contains(words)) return c;
        throw new AssertionError("nothing on this screen has a tip saying \"" + words + "\"");
    }

    /** Press and let go of the left button in the middle of a component. */
    public static void click(Component c) { mouse(c, c.getWidth() / 2, c.getHeight() / 2, false); }

    /** The same at a point, or the right button, which opens a menu. */
    public static void mouse(Component c, int x, int y, boolean right) {
        int button = right ? MouseEvent.BUTTON3 : MouseEvent.BUTTON1, held = right ? MouseEvent.BUTTON3_DOWN_MASK : MouseEvent.BUTTON1_DOWN_MASK;
        onEdt(() -> {
            long now = System.currentTimeMillis();
            c.dispatchEvent(new MouseEvent(c, MouseEvent.MOUSE_PRESSED, now, held, x, y, 1, right, button));
            c.dispatchEvent(new MouseEvent(c, MouseEvent.MOUSE_RELEASED, now, 0, x, y, 1, false, button));
            c.dispatchEvent(new MouseEvent(c, MouseEvent.MOUSE_CLICKED, now, 0, x, y, 1, false, button));
            return null;
        });
    }

    /** The menu that is open. */
    public static JPopupMenu menu() {
        return onEdt(() -> {
            for (MenuElement e : MenuSelectionManager.defaultManager().getSelectedPath()) if (e instanceof JPopupMenu m) return m;
            throw new AssertionError("no menu is open");
        });
    }

    /** Choose from the menu that is open, which closes it. */
    public static void choose(String item) {
        JPopupMenu m = menu();
        onEdt(() -> {
            AbstractButton b = button(m, item);
            MenuSelectionManager.defaultManager().clearSelectedPath();
            b.doClick(0);
            return null;
        });
    }

    /** Close the menu that is open without choosing. */
    public static void closeMenu() { onEdt(() -> { MenuSelectionManager.defaultManager().clearSelectedPath(); return null; }); }

    /**
     * Run on the event thread, as a screen's own code does, and give back the result. What opens a dialog does not end until
     * the dialog closes: that is for {@link #inDialog}, and here it fails after a while rather than wait for ever.
     */
    public static <T> T onEdt(Supplier<T> what) {
        if (SwingUtilities.isEventDispatchThread()) return what.get();
        FutureTask<T> task = new FutureTask<>(what::get);
        SwingUtilities.invokeLater(task);
        try { return task.get(30, TimeUnit.SECONDS); }
        catch (TimeoutException e) { task.cancel(false); throw new AssertionError("the screen did not answer for 30 s: did this open a dialog?"); }
        catch (ExecutionException e) {
            if (e.getCause() instanceof AssertionError a) throw a;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    /** Press a button that opens a dialog, do {@code work} in the dialog, which must end with closing it, and wait for what the button did to end. */
    public static void inDialog(Component root, String buttonText, Consumer<Container> work) {
        inDialog("\"" + buttonText + "\"", (Runnable) () -> button(root, buttonText).doClick(0), work);
    }

    /** The same for a dialog that something other than a button opens; {@code what} names it if it does not. */
    public static void inDialog(String what, Runnable open, Consumer<Container> work) {
        inDialog(what, (BooleanSupplier) () -> { open.run(); return true; }, work);
    }

    /**
     * The same where what opens the dialog may not be ready yet: {@code open} says false then, and is tried again. It must not
     * wait itself, as it holds up the thread that would make it ready.
     */
    public static void inDialog(String what, BooleanSupplier open, Consumer<Container> work) {
        Set<Window> before = onEdt(() -> Set.of(shownDialogs()));
        AtomicReference<Throwable> failed = new AtomicReference<>();
        CountDownLatch ended = new CountDownLatch(1);
        javax.swing.Timer[] tries = new javax.swing.Timer[1];
        tries[0] = new javax.swing.Timer(20, e -> {
            tries[0].stop();
            boolean opened = true;
            try { opened = open.getAsBoolean(); }   // a modal dialog holds this until it closes, and events go on meanwhile
            catch (Throwable t) { failed.set(t); }
            if (opened) ended.countDown(); else tries[0].start();
        });
        tries[0].setInitialDelay(0);
        tries[0].start();
        AtomicReference<JDialog> dialog = new AtomicReference<>();
        await("the dialog of " + what + " to open", () -> {
            for (JDialog d : shownDialogs()) if (!before.contains(d)) dialog.set(d);
            return dialog.get() != null || failed.get() != null;
        }, () -> onEdt(() -> { tries[0].stop(); return null; }));
        try {
            if (failed.get() == null) work.accept(dialog.get().getContentPane());
            await("the dialog of " + what + " to close", () -> ended.getCount() == 0);
        } finally {
            // Work that failed leaves its dialog open, and closing one can open the next: none may be left over another test.
            for (int i = 0; i < 100 && ended.getCount() > 0; i++) {
                onEdt(() -> { for (JDialog d : shownDialogs()) if (!before.contains(d)) d.dispose(); return null; });
                try { Thread.sleep(20); } catch (InterruptedException e) { throw new RuntimeException(e); }
            }
        }
        if (failed.get() != null) throw new AssertionError("opening the dialog of " + what + " failed: " + failed.get(), failed.get());
    }

    /** The dialog now on the screen that says this, once there is one. */
    public static Container dialogSaying(String words) {
        AtomicReference<Container> found = new AtomicReference<>();
        await("a dialog saying \"" + words + "\"", () -> {
            for (JDialog d : shownDialogs()) if (text(d.getContentPane()).contains(words)) found.set(d.getContentPane());
            return found.get() != null;
        });
        return found.get();
    }

    private static JDialog[] shownDialogs() {
        List<JDialog> out = new ArrayList<>();
        for (Window w : Window.getWindows()) if (w instanceof JDialog d && d.isShowing()) out.add(d);
        return out.toArray(new JDialog[0]);
    }

    /** Wait, at most ten seconds, for the screen to come to something. */
    public static void await(String what, BooleanSupplier done) { await(what, done, () -> { }); }

    private static void await(String what, BooleanSupplier done, Runnable inVain) {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!onEdt(done::getAsBoolean)) {
            if (System.nanoTime() > end) { inVain.run(); throw new AssertionError("waited 10 s for: " + what); }
            try { Thread.sleep(10); } catch (InterruptedException e) { throw new RuntimeException(e); }
        }
    }
}
