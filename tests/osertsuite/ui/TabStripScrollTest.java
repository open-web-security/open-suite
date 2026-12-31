package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.theme.FlatTabbedPaneUI;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Component;

/** Tests that the scroll arrows of a tab row that keeps its right end for other things sit at the end of the row. */
public final class TabStripScrollTest {

    private static final int RESERVE = 124, ICONS = 100;   // the reserved end, and what the tool icons of the window take of it

    private static JTabbedPane strip(int width) {
        JTabbedPane tabs = new JTabbedPane() {
            @Override public void doLayout() { super.doLayout(); FlatTabbedPaneUI.placeScrollArrows(this); }
        };
        tabs.setUI(new FlatTabbedPaneUI());
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, RESERVE));
        for (int i = 0; i < 20; i++) tabs.addTab("A tab of some length " + i, new JPanel());
        tabs.setSize(width, 300);
        tabs.doLayout();
        return tabs;
    }

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("tab strip scroll arrows");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("scroll arrows of a crowded row sit after the tabs, clear of the reserved end, and are visible", () -> {
            {
                onEdt(() -> {
                    JTabbedPane tabs = strip(800);
                    int shown = 0;
                    javax.swing.JViewport viewport = null;
                    for (Component c : tabs.getComponents()) if (c instanceof javax.swing.JViewport v) viewport = v;
                    Expect.notNull(viewport, "the row scrolls");
                    for (Component c : tabs.getComponents()) {
                        if (!(c instanceof FlatTabbedPaneUI.ScrollArrow)) continue;
                        if (!c.isVisible()) continue;
                        shown++;
                        Expect.isTrue(c.getX() >= viewport.getX() + viewport.getWidth(), "after the tabs: " + c.getBounds());
                        Expect.isTrue(c.getX() + c.getWidth() <= tabs.getWidth() - ICONS, "clear of the tool icons that take the last " + ICONS + "px: " + c.getBounds());
                        Expect.isTrue(c.getY() >= 0 && c.getY() + c.getHeight() <= viewport.getHeight(), "inside the row: " + c.getBounds());
                    }
                    Expect.equal(shown, 2, "both arrows");
                });
            }
        });

        Harness.test("a row that fits has no arrows", () -> {
            {
                onEdt(() -> {
                    JTabbedPane tabs = strip(800);
                    while (tabs.getTabCount() > 3) tabs.removeTabAt(0);
                    tabs.doLayout();
                    for (Component c : tabs.getComponents()) if (c instanceof FlatTabbedPaneUI.ScrollArrow) Expect.isFalse(c.isVisible(), "hidden");
                });
            }
        });
    }
}
