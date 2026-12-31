package osertsuite.comparer;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** The two panes of a result window: each side wraps or scrolls sideways by its own button, and "Sync views" moves both bars of both panes together. */
public final class CompareWindowTest {

    private static final String LONG = "word ".repeat(400);

    private static ComparerTool.Item item(int id, String text) { return new ComparerTool.Item(id, text.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }

    private static CompareWindow open(boolean wrap, boolean sync) {
        CompareWindow w = new CompareWindow(item(1, LONG + "left\nline two\n".repeat(80)), item(2, LONG + "right\nline two\n".repeat(80)), true, null,
                CompareMask.NONE, wrap, sync);
        w.pack();
        w.setSize(700, 500);
        w.validate();
        return w;
    }

    private static <T extends Component> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container cc) out.addAll(all(cc, type));
        }
        return out;
    }

    private static JCheckBox box(CompareWindow w, String text) {
        for (JCheckBox b : all(w.getContentPane(), JCheckBox.class)) if (b.getText().equals(text)) return b;
        throw new AssertionError("no box '" + text + "'");
    }

    private static List<JToggleButton> wrapButtons(CompareWindow w) {
        List<JToggleButton> out = new ArrayList<>();
        for (JToggleButton b : all(w.getContentPane(), JToggleButton.class)) if (CompareWindow.WRAP_TIP.equals(b.getToolTipText())) out.add(b);
        return out;
    }

    private static void edt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("comparer window");

        Harness.test("a window opens with its lines not wrapped, and each side has a wrap button of its own", () -> edt(() -> {
            CompareWindow w = open(false, false);
            List<JToggleButton> wraps = wrapButtons(w);
            Expect.equal(wraps.size(), 2, "one on each side");
            for (JToggleButton b : wraps) Expect.isFalse(b.isSelected(), "off");
            for (ComparePane p : all(w.getContentPane(), ComparePane.class)) {
                Expect.isFalse(p.getScrollableTracksViewportWidth(), "not wrapping");
                Expect.isTrue(p.getPreferredSize().width > ((JViewport) p.getParent()).getWidth(), "wider than the view: " + p.getPreferredSize().width);
            }
            Expect.isTrue(all(w.getContentPane(), JCheckBox.class).stream().noneMatch(b -> "Wrap lines".equals(b.getText())), "no wrap tick in the footer");
        }));
        Harness.test("a side's wrap button wraps that side only, and pressed again runs its lines on", () -> edt(() -> {
            CompareWindow w = open(false, false);
            List<JToggleButton> wraps = wrapButtons(w);
            List<ComparePane> panes = all(w.getContentPane(), ComparePane.class);
            wraps.get(0).doClick();
            w.validate();
            Expect.isTrue(wraps.get(0).isSelected(), "the left button is on");
            Expect.isTrue(panes.get(0).getScrollableTracksViewportWidth(), "the left side wraps");
            Expect.isFalse(panes.get(1).getScrollableTracksViewportWidth(), "the right side does not");
            wraps.get(0).doClick();
            Expect.isFalse(panes.get(0).getScrollableTracksViewportWidth(), "pressed again, the left side runs on");
        }));
        Harness.test("a window opened wrapped starts with both buttons on, and its buttons paint", () -> edt(() -> {
            CompareWindow w = open(true, false);
            for (JToggleButton b : wrapButtons(w)) {
                Expect.isTrue(b.isSelected(), "on");
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(Math.max(1, b.getWidth()), Math.max(1, b.getHeight()), java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = img.createGraphics();
                b.paint(g);
                g.dispose();
                Expect.isTrue(b.getWidth() > 0 && b.getHeight() > 0, "laid out on the tab row");
            }
            for (ComparePane p : all(w.getContentPane(), ComparePane.class)) Expect.isTrue(p.getScrollableTracksViewportWidth(), "wrapping");
        }));
        Harness.test("synced, each pane's bars follow the other's within their own range; unsynced, each keeps its own place", () -> edt(() -> {
            CompareWindow w = open(false, true);
            List<JScrollPane> scrolls = new ArrayList<>();
            for (JScrollPane s : all(w.getContentPane(), JScrollPane.class)) if (s.getViewport().getView() instanceof ComparePane) scrolls.add(s);
            Expect.equal(scrolls.size(), 2, "two text panes");
            JScrollBar l = scrolls.get(0).getHorizontalScrollBar(), r = scrolls.get(1).getHorizontalScrollBar();
            l.setValue(300);
            Expect.equal(r.getValue(), 300, "the right bar follows the left");
            r.setValue(450);
            Expect.equal(l.getValue(), 450, "and the left follows the right");
            l.setValue(4000);
            Expect.equal(r.getValue(), Math.min(4000, r.getMaximum() - r.getVisibleAmount()), "a side that is shorter stops where its own range ends");
            int leftMax = l.getMaximum();
            r.setValue(Math.min(1500, r.getMaximum() - r.getVisibleAmount()));
            Expect.equal(l.getMaximum(), leftMax, "the right bar's size does not wipe the left's range");
            JScrollBar lv = scrolls.get(0).getVerticalScrollBar(), rv = scrolls.get(1).getVerticalScrollBar();
            lv.setValue(120);
            Expect.equal(rv.getValue(), 120, "up and down as well");
            box(w, "Sync views").doClick();
            int keep = r.getValue();
            l.setValue(10);
            lv.setValue(5);
            Expect.equal(r.getValue(), keep, "unsynced, the right pane stays where it was");
            Expect.equal(rv.getValue(), 120, "in both directions");
            box(w, "Sync views").doClick();
            Expect.equal(r.getValue(), l.getValue(), "synced again, the right pane comes to where the left is");
        }));

        Harness.test("the wrap buttons do not disturb Sync views", () -> edt(() -> {
            CompareWindow w = open(false, true);
            Expect.isTrue(box(w, "Sync views").isSelected(), "synced as asked");
            for (JToggleButton b : wrapButtons(w)) b.doClick();
            Expect.isTrue(box(w, "Sync views").isSelected(), "still synced after wrapping");
        }));
    }
}
