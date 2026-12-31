package osertsuite.intruder;

import osertsuite.core.HttpMessage;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The row menu of an attack's results acts on the rows that were right-clicked,
 * even when more results arrive while the menu is open. The table is newest
 * first by default, so every result that arrives moves the other rows down.
 */
public final class ResultsMenuRowTest {

    private static HttpMessage msg(String s) { return new HttpMessage(s.getBytes(StandardCharsets.ISO_8859_1)); }

    private static ResultsWindow.Result result(int n) {
        return new ResultsWindow.Result(n, "p" + n, null, msg("GET /" + n + " HTTP/1.1\r\n\r\n"),
                msg("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"), 200, 10, 5, null, new Object[0]);
    }

    private static <T> T find(Component c, Class<T> type, String text) {
        if (type.isInstance(c) && (text == null || (c instanceof JMenuItem mi && text.equals(mi.getText())))) return type.cast(c);
        if (c instanceof JMenu m) {
            for (Component k : m.getMenuComponents()) { T t = find(k, type, text); if (t != null) return t; }
        }
        if (c instanceof Container ct) {
            for (Component k : ct.getComponents()) { T t = find(k, type, text); if (t != null) return t; }
        }
        if (c instanceof Window w) {
            for (Window o : w.getOwnedWindows()) { T t = find(o, type, text); if (t != null) return t; }
        }
        return null;
    }

    private static void flush() {
        try { SwingUtilities.invokeAndWait(() -> { }); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new RuntimeException(e); }
    }

    @SuppressWarnings("unchecked")
    public void run() {
        Harness.suite("intruder results row menu");
        // The window is shown on screen, so a headless run has nothing to test against.
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a highlight picked from the row menu lands on the right-clicked result after more results arrive", () -> {
            ResultsWindow w = new ResultsWindow(new SuiteContext(), 1, ResponseGrep.none(), null);
            try {
                for (int n = 1; n <= 3; n++) w.addResult(result(n));
                flush();
                JTable[] table = new JTable[1];
                onEdt(() -> {
                    w.setBounds(0, 0, 1000, 700);
                    w.setVisible(true);
                    try {
                        java.lang.reflect.Field tf = ResultsWindow.class.getDeclaredField("table");
                        tf.setAccessible(true);
                        table[0] = (JTable) tf.get(w);
                    } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                });
                flush();
                JTable t = table[0];
                // Newest first: view row 1 is result #2. Right-click it.
                int[] clicked = new int[1];
                onEdt(() -> {
                    clicked[0] = (Integer) t.getModel().getValueAt(t.convertRowIndexToModel(1), 0);
                    Rectangle r = t.getCellRect(1, 1, true);
                    t.dispatchEvent(new MouseEvent(t, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(), 0,
                            r.x + 2, r.y + 2, 1, true, MouseEvent.BUTTON3));
                });
                Expect.equal(clicked[0], 2, "the right-clicked row is result 2");
                // While the menu is open the running attack delivers another result.
                w.addResult(result(4));
                flush();
                JMenuItem[] red = new JMenuItem[1];
                onEdt(() -> red[0] = find(w, JMenuItem.class, "Red"));
                Expect.isTrue(red[0] != null, "the row menu offers Red");
                onEdt(() -> red[0].doClick());

                java.lang.reflect.Field f = ResultsWindow.class.getDeclaredField("highlights");
                f.setAccessible(true);
                Map<Integer, Color> highlights = (Map<Integer, Color>) f.get(w);
                Expect.equal(highlights.keySet().toString(), "[2]", "highlighted results");
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e);
            } finally {
                onEdt(() -> {
                    JPopupMenu p = find(w, JPopupMenu.class, null);
                    if (p != null) p.setVisible(false);
                    w.dispose();
                });
            }
        });
    }
}
