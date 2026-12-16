package opensuite.comparer;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** The two panes of a result window: lines wrap or scroll sideways as chosen, and "Sync views" moves both bars of both panes together. */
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

    private static void edt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("comparer window");

        Harness.test("lines wrap to the pane by default, and Wrap lines is ticked", () -> edt(() -> {
            CompareWindow w = open(true, false);
            Expect.isTrue(box(w, "Wrap lines").isSelected(), "ticked");
            List<ComparePane> panes = all(w.getContentPane(), ComparePane.class);
            Expect.equal(panes.size(), 2, "two panes");
            for (ComparePane p : panes) Expect.isTrue(p.getScrollableTracksViewportWidth(), "wrapping");
        }));

        Harness.test("unticked, a long line scrolls sideways in both panes; ticked again, it wraps", () -> edt(() -> {
            CompareWindow w = open(true, false);
            JCheckBox wrap = box(w, "Wrap lines");
            wrap.doClick();
            w.validate();
            for (ComparePane p : all(w.getContentPane(), ComparePane.class)) {
                Expect.isFalse(p.getScrollableTracksViewportWidth(), "not tracking the width");
                Expect.isTrue(p.getPreferredSize().width > ((JViewport) p.getParent()).getWidth(), "wider than the view: " + p.getPreferredSize().width);
            }
            wrap.doClick();
            for (ComparePane p : all(w.getContentPane(), ComparePane.class)) Expect.isTrue(p.getScrollableTracksViewportWidth(), "wrapping again");
        }));

        Harness.test("a window opened with wrapping off starts unticked and scrolling sideways", () -> edt(() -> {
            CompareWindow w = open(false, false);
            Expect.isFalse(box(w, "Wrap lines").isSelected(), "unticked");
            for (ComparePane p : all(w.getContentPane(), ComparePane.class)) Expect.isFalse(p.getScrollableTracksViewportWidth(), "not wrapping");
        }));

        Harness.test("synced, the sideways bars move together too; unsynced, each keeps its own place", () -> edt(() -> {
            CompareWindow w = open(false, true);
            List<JScrollPane> scrolls = new ArrayList<>();
            for (JScrollPane s : all(w.getContentPane(), JScrollPane.class)) if (s.getViewport().getView() instanceof ComparePane) scrolls.add(s);
            Expect.equal(scrolls.size(), 2, "two text panes");
            JScrollBar l = scrolls.get(0).getHorizontalScrollBar(), r = scrolls.get(1).getHorizontalScrollBar();
            l.setMaximum(5000); l.setValue(300);
            Expect.equal(r.getValue(), 300, "the right bar follows the left");
            JScrollBar lv = scrolls.get(0).getVerticalScrollBar(), rv = scrolls.get(1).getVerticalScrollBar();
            lv.setMaximum(5000); lv.setValue(120);
            Expect.equal(rv.getValue(), 120, "and so does the vertical one");
            box(w, "Sync views").doClick();
            Expect.equal(r.getValue(), 300, "unsynced, the right pane stays where it was");
            Expect.equal(rv.getValue(), 120, "in both directions");
            l.setValue(10);
            Expect.equal(r.getValue(), 300, "and no longer follows");
        }));

        Harness.test("Wrap lines is offered beside Sync views and does not disturb it", () -> edt(() -> {
            CompareWindow w = open(true, true);
            Expect.isTrue(box(w, "Sync views").isSelected(), "synced as asked");
            box(w, "Wrap lines").doClick();
            Expect.isTrue(box(w, "Sync views").isSelected(), "still synced after unwrapping");
        }));
    }
}
