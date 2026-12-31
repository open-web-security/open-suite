package osertsuite.ui;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/** The Search and WebSockets-filter windows, made as small as they allow: no tick box, label or field loses its text or runs past its box. */
public final class DialogFitTest {

    public void run() {
        Harness.suite("dialog fit");

        Harness.test("the Search window cannot be made narrower than its options and locations need", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            onEdt(() -> {
                SearchWindow w = new SearchWindow(new SuiteContext());
                smallest(w);
                cut(w, "Search window");
                w.dispose();
            });
        });

        Harness.test("the WebSockets filter cannot be made narrower than its four boxes need", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            onEdt(() -> {
                try {
                    java.lang.reflect.Constructor<?> k = Class.forName("osertsuite.websocket.WsFilterDialog")
                            .getDeclaredConstructors()[0];
                    k.setAccessible(true);
                    Object filter = Class.forName("osertsuite.websocket.WsHistoryFilter").getDeclaredConstructor().newInstance();
                    Window w = (Window) k.newInstance(null, filter, (Runnable) () -> { });
                    smallest(w);
                    cut(w, "WebSockets filter");
                    w.dispose();
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
            });
        });
    }

    /** Size the window to the least it allows, and lay it out. */
    private static void smallest(Window w) {
        w.setSize(w.getMinimumSize());
        w.validate();
        w.doLayout();
        validateAll(w);
    }

    private static void validateAll(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container kc) validateAll(kc);
    }

    private static void cut(Container c, String where) {
        for (Component k : c.getComponents()) {
            String text = k instanceof AbstractButton b ? b.getText() : k instanceof JLabel l ? l.getText() : null;
            if (text != null && !text.isBlank() && !text.startsWith("<html>") && k.getWidth() > 0)
                Expect.isTrue(k.getWidth() >= k.getPreferredSize().width - 1,
                        where + ": \"" + text + "\" has " + k.getWidth() + " of the " + k.getPreferredSize().width + " it needs");
            if (c.getWidth() > 0 && k.isVisible() && k.getWidth() > 4 && !(c instanceof javax.swing.JViewport)
                    && !(c instanceof javax.swing.JRootPane) && !(c instanceof javax.swing.JLayeredPane) && !(c instanceof javax.swing.JSplitPane))
                Expect.isTrue(k.getX() + k.getWidth() <= c.getWidth() + 2, where + ": a " + k.getClass().getSimpleName()
                        + " ends at " + (k.getX() + k.getWidth()) + " in a " + c.getClass().getSimpleName() + " " + c.getWidth() + " wide");
            if (k instanceof Container kc) cut(kc, where);
        }
    }

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
        catch (InterruptedException e) { throw new RuntimeException(e); }
    }
}
