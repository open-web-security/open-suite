package osertsuite.testkit;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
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

    /** Run on the event thread, as a screen's own code does, and give back the result. */
    public static <T> T onEdt(Supplier<T> what) {
        if (SwingUtilities.isEventDispatchThread()) return what.get();
        AtomicReference<T> out = new AtomicReference<>();
        try { SwingUtilities.invokeAndWait(() -> out.set(what.get())); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof AssertionError a) throw a;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
        return out.get();
    }

    /** Wait, at most ten seconds, for the screen to come to something. */
    public static void await(String what, BooleanSupplier done) {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!onEdt(done::getAsBoolean)) {
            if (System.nanoTime() > end) throw new AssertionError("waited 10 s for: " + what);
            try { Thread.sleep(10); } catch (InterruptedException e) { throw new RuntimeException(e); }
        }
    }
}
