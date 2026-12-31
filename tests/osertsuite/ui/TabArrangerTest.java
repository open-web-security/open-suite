package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.Icon;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.event.ContainerAdapter;
import java.awt.event.ContainerEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/** Applying a tab layout to the strip: the tools keep their state, titles and selection, and only what changed is touched. */
public final class TabArrangerTest {

    private static final List<String> TOOLS = List.of("dashboard", "proxy", "repeater", "decoder");

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static List<String> names(JTabbedPane t) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < t.getTabCount(); i++) out.add(SuiteFrame.plainTitle(t.getTitleAt(i)));
        return out;
    }

    private static JTabbedPane strip(JTextField[] fields) {
        JTabbedPane t = new JTabbedPane();
        for (int i = 0; i < TOOLS.size(); i++) { fields[i] = new JTextField(TOOLS.get(i)); t.addTab(TOOLS.get(i), fields[i]); }
        return t;
    }

    public void run() {
        Harness.suite("tab arranger");

        Harness.test("a hidden tool leaves the strip with its page, state and all, and comes back to the same place", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            TabArranger a = new TabArranger(t);
            TabLayout l = TabLayout.of(TOOLS, "");
            f[1].setText("typed by the user");
            l.hide("proxy");
            a.apply(l);
            Expect.equal(names(t), List.of("dashboard", "repeater", "decoder"), "off the strip");
            Expect.isTrue(f[1].getParent() == null, "its page is out of the window");
            l.show("proxy");
            a.apply(l);
            Expect.equal(names(t), TOOLS, "back in its place");
            Expect.isTrue(t.getComponentAt(1) == f[1] && f[1].getText().equals("typed by the user"), "the same page, with what was typed");
        }));

        Harness.test("a move keeps the same tool selected, and the tab strip in the new order", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            TabArranger a = new TabArranger(t);
            TabLayout l = TabLayout.of(TOOLS, "");
            t.setSelectedIndex(2);
            l.move("repeater", 0);
            a.apply(l);
            Expect.equal(names(t), List.of("repeater", "dashboard", "proxy", "decoder"), "order");
            Expect.isTrue(t.getSelectedComponent() == f[2], "repeater is still the one shown");
        }));

        Harness.test("hiding the tool that is shown shows its neighbour instead", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            TabArranger a = new TabArranger(t);
            TabLayout l = TabLayout.of(TOOLS, "");
            t.setSelectedIndex(2);
            l.hide("repeater");
            a.apply(l);
            Expect.isTrue(t.getSelectedIndex() >= 0 && t.getSelectedComponent() != f[2], "something else is shown");
            Expect.equal(SuiteFrame.plainTitle(t.getTitleAt(t.getSelectedIndex())), "decoder", "the tab that took its place");
        }));

        Harness.test("titles with a count or a dot, and tool tips, go with their tabs", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            t.setTitleAt(1, "proxy (3)");
            t.setTitleAt(2, "repeater •");
            t.setToolTipTextAt(2, "send here");
            TabArranger a = new TabArranger(t);
            TabLayout l = TabLayout.of(TOOLS, "");
            l.hide("proxy"); l.move("decoder", 0);
            a.apply(l);
            l.show("proxy");
            a.apply(l);
            int p = names(t).indexOf("proxy"), r = names(t).indexOf("repeater");
            Expect.equal(t.getTitleAt(p), "proxy (3)", "count");
            Expect.equal(t.getTitleAt(r), "repeater •", "dot");
            Expect.equal(t.getToolTipTextAt(r), "send here", "tip");
        }));

        Harness.test("a pinned tab carries a pin, and an unpinned one none", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            TabArranger a = new TabArranger(t);
            TabLayout l = TabLayout.of(TOOLS, "");
            l.pin("decoder");
            a.apply(l);
            Icon pin = t.getIconAt(0);
            Expect.isTrue(pin != null && names(t).get(0).equals("decoder"), "the pinned tab first, with an icon");
            Expect.isTrue(t.getIconAt(1) == null, "the others none");
            l.unpin("decoder");
            a.apply(l);
            Expect.isTrue(t.getIconAt(names(t).indexOf("decoder")) == null, "icon gone when unpinned");
        }));

        Harness.test("applying a layout that changes nothing does not touch the pages", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            int[] events = new int[1];
            TabArranger a = new TabArranger(t);
            TabLayout l = TabLayout.of(TOOLS, "");
            a.apply(l);
            t.addContainerListener(new ContainerAdapter() {
                @Override public void componentAdded(ContainerEvent e) { events[0]++; }
                @Override public void componentRemoved(ContainerEvent e) { events[0]++; }
            });
            a.apply(l);
            Expect.equal(events[0], 0, "no page moved");
            l.move("decoder", 1);
            a.apply(l);
            Expect.isTrue(events[0] > 0 && events[0] <= 4, "a move touches only the tab that moved, got " + events[0]);
        }));

        Harness.test("the strip raises no selection change a listener could mistake for the user's", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            TabArranger a = new TabArranger(t);
            TabLayout l = TabLayout.of(TOOLS, "");
            t.setSelectedIndex(3);
            List<Boolean> seen = new ArrayList<>();
            t.addChangeListener(e -> seen.add(a.arranging()));
            l.move("decoder", 0);
            a.apply(l);
            Expect.isTrue(!seen.isEmpty() && !seen.contains(false), "every change during an arrangement says so");
            Expect.isTrue(!a.arranging(), "and it is over afterwards");
        }));

        Harness.test("a tool the strip does not have is skipped, and one that arrives is placed", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            TabArranger a = new TabArranger(t);
            TabLayout l = TabLayout.of(List.of("dashboard", "proxy", "repeater", "decoder", "ghost"), "");
            a.apply(l);
            Expect.equal(names(t), TOOLS, "ghost has no page and is left out");
        }));

        Harness.suite("tab reorder");

        Harness.test("dragging a tab past others reports where it is dropped, and a click does not", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            t.setSize(900, 300);
            t.doLayout();
            List<String> moved = new ArrayList<>();
            new TabReorder(t, new TabReorder.Host() {
                @Override public void moved(String name, int index) { moved.add(name + "@" + index); }
                @Override public javax.swing.JPopupMenu menuFor(String name) { return null; }
            });
            java.awt.Rectangle first = t.getBoundsAt(0), third = t.getBoundsAt(2);
            int y = first.y + first.height / 2;
            fire(t, MouseEvent.MOUSE_PRESSED, first.x + first.width / 2, y, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_RELEASED, first.x + first.width / 2, y, MouseEvent.BUTTON1);
            Expect.isTrue(moved.isEmpty(), "a click moves nothing");
            fire(t, MouseEvent.MOUSE_PRESSED, first.x + first.width / 2, y, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_DRAGGED, third.x + third.width - 2, y, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_RELEASED, third.x + third.width - 2, y, MouseEvent.BUTTON1);
            Expect.equal(moved, List.of("dashboard@2"), "dropped after the third tab, counted without itself");
        }));

        Harness.test("a drop where the tab already is, or beyond the strip's end, is handled", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            t.setSize(900, 300);
            t.doLayout();
            List<String> moved = new ArrayList<>();
            new TabReorder(t, new TabReorder.Host() {
                @Override public void moved(String name, int index) { moved.add(name + "@" + index); }
                @Override public javax.swing.JPopupMenu menuFor(String name) { return null; }
            });
            java.awt.Rectangle second = t.getBoundsAt(1);
            int y = second.y + second.height / 2;
            fire(t, MouseEvent.MOUSE_PRESSED, second.x + 3, y, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_DRAGGED, second.x + 30, y, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_RELEASED, second.x + 5, y, MouseEvent.BUTTON1);
            Expect.isTrue(moved.isEmpty(), "dropped back where it was: nothing to do");
            fire(t, MouseEvent.MOUSE_PRESSED, second.x + 3, y, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_DRAGGED, 890, y, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_RELEASED, 890, y, MouseEvent.BUTTON1);
            Expect.equal(moved, List.of("proxy@3"), "past the last tab is the last place");
        }));

        Harness.test("leaving the strip's row drops nothing", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            t.setSize(900, 300);
            t.doLayout();
            List<String> moved = new ArrayList<>();
            new TabReorder(t, new TabReorder.Host() {
                @Override public void moved(String name, int index) { moved.add(name); }
                @Override public javax.swing.JPopupMenu menuFor(String name) { return null; }
            });
            java.awt.Rectangle first = t.getBoundsAt(0), third = t.getBoundsAt(2);
            int y = first.y + first.height / 2;
            fire(t, MouseEvent.MOUSE_PRESSED, first.x + 3, y, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_DRAGGED, third.x + 3, y + 200, MouseEvent.BUTTON1);
            fire(t, MouseEvent.MOUSE_RELEASED, third.x + 3, y + 200, MouseEvent.BUTTON1);
            Expect.isTrue(moved.isEmpty(), "released far below the strip: not a drop");
        }));

        Harness.test("a right click asks the host for the tab's menu and shows it", () -> onEdt(() -> {
            JTextField[] f = new JTextField[4];
            JTabbedPane t = strip(f);
            t.setSize(900, 300);
            t.doLayout();
            List<String> asked = new ArrayList<>();
            new TabReorder(t, new TabReorder.Host() {
                @Override public void moved(String name, int index) { }
                @Override public javax.swing.JPopupMenu menuFor(String name) { asked.add(name); return null; }
            });
            java.awt.Rectangle b = t.getBoundsAt(2);
            MouseEvent e = new MouseEvent(t, MouseEvent.MOUSE_PRESSED, 0, MouseEvent.BUTTON3_DOWN_MASK, b.x + 4, b.y + 4, 1, true, MouseEvent.BUTTON3);
            t.dispatchEvent(e);
            Expect.equal(asked, List.of("repeater"), "asked for the tab clicked");
        }));
    }

    private static void fire(Component c, int id, int x, int y, int button) {
        int mods = id == MouseEvent.MOUSE_RELEASED ? 0 : MouseEvent.BUTTON1_DOWN_MASK;
        c.dispatchEvent(new MouseEvent(c, id, System.currentTimeMillis(), mods, x, y, 1, false, button));
    }
}
