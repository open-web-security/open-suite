package osertsuite.ui;

import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;

/**
 * The tab layout kept up with the saved setting: it follows the setting, survives a restart, a hidden tool stays
 * hidden unless it is asked for, and moving tabs never makes a page leave its window for good.
 */
public final class TabLayoutControllerTest {

    private static final List<String> TOOLS = List.of("dashboard", "proxy", "repeater", "decoder");

    /** A page that counts how often it is taken out of its window. */
    private static class Page extends JPanel {
        int removed;
        @Override public void removeNotify() { removed++; super.removeNotify(); }
    }

    private static final class Rig {
        final Settings settings = new Settings();
        final JTabbedPane tabs = new JTabbedPane();
        final Page[] pages = new Page[4];
        final List<String> notices = new ArrayList<>();
        final List<String> tools = new ArrayList<>(TOOLS);
        final TabLayoutController c;
        Rig() { this(true); }
        Rig(boolean show) {
            settings.remove(TabLayout.KEY);
            for (int i = 0; i < 4; i++) { pages[i] = new Page(); tabs.addTab(TOOLS.get(i), pages[i]); }
            c = new TabLayoutController(tabs, settings, tools, n -> n, notices::add, () -> { });
            if (show) {
                javax.swing.JFrame f = new javax.swing.JFrame();
                f.setContentPane(tabs);
                f.setSize(900, 300);
                f.setVisible(true);   // pages get a native peer, so taking one out is seen
                frame = f;
            }
        }
        javax.swing.JFrame frame;
        List<String> names() {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < tabs.getTabCount(); i++) out.add(SuiteFrame.plainTitle(tabs.getTitleAt(i)));
            return out;
        }
        void save(String text) { settings.set(TabLayout.KEY, text); c.reload(); }
        void done() { settings.remove(TabLayout.KEY); if (frame != null) frame.dispose(); }
    }

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("tab layout kept with the setting");

        Harness.test("the saved layout is applied, and the default comes back when it is cleared", () -> onEdt(() -> {
            Rig r = new Rig(false);
            try {
                Expect.equal(r.names(), TOOLS, "default");
                r.save("order=decoder,dashboard,proxy,repeater;pinned=;hidden=proxy");
                Expect.equal(r.names(), List.of("decoder", "dashboard", "repeater"), "arranged, proxy hidden");
                r.save("");
                Expect.equal(r.names(), TOOLS, "default again");
            } finally { r.done(); }
        }));

        Harness.test("a layout saved by one window is the layout of the next, as after a restart", () -> onEdt(() -> {
            Rig first = new Rig(false);
            try {
                first.save("order=repeater,dashboard,proxy,decoder;pinned=repeater;hidden=decoder");
                JTabbedPane tabs = new JTabbedPane();
                for (String n : TOOLS) tabs.addTab(n, new JPanel());
                new TabLayoutController(tabs, first.settings, new ArrayList<>(TOOLS), n -> n, s -> { }, () -> { });
                List<String> got = new ArrayList<>();
                for (int i = 0; i < tabs.getTabCount(); i++) got.add(tabs.getTitleAt(i));
                Expect.equal(got, List.of("repeater", "dashboard", "proxy"), "the same arrangement");
                Expect.isTrue(tabs.getIconAt(0) != null, "and the pin");
            } finally { first.done(); }
        }));

        Harness.test("while tabs are rearranged a page is told so, so that it can keep its connection and its picture", () -> onEdt(() -> {
            Rig r = new Rig();
            try {
                boolean[] seen = new boolean[1];
                Page p = new Page() { @Override public void removeNotify() { seen[0] |= TabArranger.reparenting(); super.removeNotify(); } };
                r.tabs.addTab("extra", p);
                r.tools.add("extra");
                r.c.toolAdded("extra");
                r.save("order=extra,dashboard,proxy,repeater,decoder;pinned=;hidden=");
                Expect.isTrue(seen[0], "removeNotify ran during the rearrangement and the page could tell");
                Expect.isTrue(!TabArranger.reparenting(), "and it is over");
            } finally { r.done(); }
        }));

        Harness.test("something sent to a hidden tool leaves it hidden and says where to find it", () -> onEdt(() -> {
            Rig r = new Rig(false);
            try {
                r.save("order=dashboard,proxy,repeater,decoder;pinned=;hidden=repeater");
                Expect.isTrue(r.c.sentTo("repeater"), "reported hidden");
                Expect.isTrue(!r.names().contains("repeater"), "still hidden");
                Expect.equal(r.settings.get(TabLayout.KEY, ""), "order=dashboard,proxy,repeater,decoder;pinned=;hidden=repeater", "and the saved layout is as it was");
                Expect.equal(r.notices.size(), 1, "told once");
                r.c.sentTo("repeater");
                Expect.equal(r.notices.size(), 1, "not again for every send");
                Expect.isTrue(!r.c.sentTo("proxy"), "a shown tool is none of its business");
                Expect.isTrue(r.c.reveal("repeater"), "asked for by name, it is shown");
                Expect.isTrue(r.names().contains("repeater"), "its tab is back");
                Expect.isTrue(!r.settings.get(TabLayout.KEY, "").contains("hidden=repeater"), "and it stays shown");
            } finally { r.done(); }
        }));

        Harness.test("a count for a hidden tool is shown when its tab returns", () -> onEdt(() -> {
            Settings s = new Settings();
            s.remove(TabLayout.KEY);
            JTabbedPane tabs = new JTabbedPane();
            for (String n : TOOLS) tabs.addTab(n, new JPanel());
            int[] count = { 0 };
            TabLayoutController c = new TabLayoutController(tabs, s, new ArrayList<>(TOOLS), n -> count[0] > 0 && n.equals("decoder") ? n + " (3)" : n, x -> { }, () -> { });
            try {
                s.set(TabLayout.KEY, "order=dashboard,proxy,repeater,decoder;pinned=;hidden=decoder");
                c.reload();
                count[0] = 3;
                s.set(TabLayout.KEY, "");
                c.reload();
                Expect.equal(tabs.getTitleAt(3), "decoder (3)", "count");
            } finally { s.remove(TabLayout.KEY); }
        }));

        Harness.test("the tab's menu holds Hide tab; hiding says the tool keeps running, and reset brings the tab back", () -> onEdt(() -> {
            Rig r = new Rig(false);
            try {
                JPopupMenu m = r.c.menuFor("proxy");
                Expect.equal(m.getComponentCount(), 1, "one item");
                item(m, "Hide tab").doClick(0);
                Expect.isTrue(!r.names().contains("proxy"), "hidden");
                Expect.isTrue(r.notices.get(r.notices.size() - 1).contains("keeps running")
                        && r.notices.get(r.notices.size() - 1).contains("View menu"), "the notice says where to find it");
                r.c.reset();
                Expect.equal(r.names(), TOOLS, "reset");
            } finally { r.done(); }
        }));

        Harness.test("the last tab cannot be hidden from its menu", () -> onEdt(() -> {
            Rig r = new Rig(false);
            try {
                r.save("order=dashboard,proxy,repeater,decoder;pinned=;hidden=proxy,repeater,decoder");
                Expect.equal(r.names(), List.of("dashboard"), "one left");
                Expect.isTrue(!item(r.c.menuFor("dashboard"), "Hide tab").isEnabled(), "refused");
            } finally { r.done(); }
        }));

        Harness.test("a drop line is placed where the tab will land: a pinned tab's within the pinned ones", () -> onEdt(() -> {
            Rig r = new Rig(false);
            try {
                r.save("order=dashboard,proxy,repeater,decoder;pinned=dashboard;hidden=");
                Expect.equal(r.c.landing("repeater", 0), 1, "an unpinned tab dropped before the pinned one lands after it");
                Expect.equal(r.c.landing("dashboard", 3), 0, "a pinned tab stays among the pinned");
            } finally { r.done(); }
        }));

        Harness.test("tools that arrive and leave while the window is open", () -> onEdt(() -> {
            Rig r = new Rig(false);
            try {
                r.save("order=dashboard,proxy,repeater,decoder,extra;pinned=;hidden=extra");
                r.tabs.addTab("extra", new JPanel());
                r.tools.add("extra");
                r.c.toolAdded("extra");
                Expect.isTrue(!r.names().contains("extra"), "a tool the user hid in an earlier session arrives hidden");
                r.c.toolRemoved("extra");
                r.tabs.removeTabAt(r.tabs.getTabCount() - 1);
            } finally { r.done(); }
        }));
    }

    private static JMenuItem item(JPopupMenu m, String text) {
        for (Component c : m.getComponents()) if (c instanceof JMenuItem mi && text.equals(mi.getText())) return mi;
        throw new AssertionError("no menu item " + text);
    }

}
