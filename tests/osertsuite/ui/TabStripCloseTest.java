package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Component;

/**
 * Closing a tab must not count as choosing the "+" tab.
 *
 * <p>The "+" tab is last, so when the tab in front is removed Swing puts the
 * tab now at that index in front, which is "+" whenever the closed tab was the
 * last request tab. The strip used to read that as a choice of "+" and opened
 * the new-tab menu: clicking a tab's close mark also raised the menu.
 */
public final class TabStripCloseTest {

    private interface OnEdt { void run() throws Exception; }

    private static void onEdt(OnEdt action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { action.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
            // Let the strip's queued work (restoring the selection, opening a menu) run.
            SwingUtilities.invokeAndWait(() -> { });
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static JTabbedPane strip() {
        JTabbedPane pane = new JTabbedPane();
        pane.addTab("1", new JPanel());
        pane.addTab("2", new JPanel());
        return pane;
    }

    public void run() {
        Harness.suite("tab strip close");

        Harness.test("closing the last tab does not open the + menu", () -> {
            int[] menus = { 0 };
            JTabbedPane[] pane = new JTabbedPane[1];
            onEdt(() -> {
                pane[0] = strip();
                TabStrip.wrap(pane[0], () -> { }, () -> { menus[0]++; return new JPopupMenu(); });
                pane[0].setSelectedIndex(1);
                pane[0].remove(1);
            });
            Expect.equal(menus[0], 0, "the new-tab menu was not asked for");
            onEdt(() -> {
                Component selected = pane[0].getSelectedComponent();
                Expect.isTrue(selected != null && pane[0].indexOfComponent(selected) == 0,
                        "a real tab is in front after the close");
            });
        });

        Harness.test("choosing + still opens the menu", () -> {
            int[] menus = { 0 };
            JTabbedPane[] pane = new JTabbedPane[1];
            onEdt(() -> {
                pane[0] = strip();
                TabStrip.wrap(pane[0], () -> { }, () -> { menus[0]++; return new JPopupMenu(); });
                pane[0].setSelectedIndex(1);
                pane[0].remove(1);                    // leave the strip on tab 1
            });
            onEdt(() -> pane[0].setSelectedIndex(pane[0].getTabCount() - 1));   // now choose "+"
            Expect.equal(menus[0], 1, "the new-tab menu was asked for once");
        });

        Harness.test("closing the last tab does not add a tab where + opens one directly", () -> {
            int[] opened = { 0 };
            JTabbedPane[] pane = new JTabbedPane[1];
            onEdt(() -> {
                pane[0] = strip();
                TabStrip.wrap(pane[0], () -> opened[0]++, null);
                pane[0].setSelectedIndex(1);
                pane[0].remove(1);
            });
            Expect.equal(opened[0], 0, "no tab was opened by the close");
            onEdt(() -> Expect.equal(pane[0].getTabCount(), 2, "tab 1 and + remain"));
        });
    }
}
