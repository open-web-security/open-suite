package osertsuite.discover;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;
import osertsuite.ui.Unbuilt;

import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;

/** The Discover tool: a welcome page that fits its window, and a roadmap that is the registry of what is not built. */
public final class DiscoverToolTest {

    private static JComponent tab(int i) { return Screen.onEdt(() -> new DiscoverTool().tabs()[i].component()); }

    private static void layOut(Component c) {
        c.doLayout();
        if (c instanceof Container k) for (Component x : k.getComponents()) layOut(x);
    }

    /** Lay a screen out at a size, as a window of that size would, and paint it. */
    private static void show(JComponent c, int width, int height) {
        Screen.onEdt(() -> {
            c.setSize(width, height);
            for (int i = 0; i < 3; i++) layOut(c);   // text that wraps settles its height only once it has its width
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = image.createGraphics();
            c.paint(g);
            g.dispose();
            return null;
        });
    }

    public void run() {
        Harness.suite("discover tool");

        Harness.test("the welcome page is as wide as its window, and scrolls sideways in one too narrow for it", () -> {
            JScrollPane page = Screen.first(tab(0), JScrollPane.class);
            show(page, 1200, 800);
            Component inside = page.getViewport().getView();
            Expect.equal(inside.getWidth(), page.getViewport().getWidth(), "in a wide window");
            show(page, 400, 800);
            Expect.isTrue(inside.getWidth() > page.getViewport().getWidth(), "in a narrow one it keeps its width: " + inside.getWidth());
        });

        Harness.test("Get started goes to the end of the page, where the four steps are", () -> {
            JScrollPane page = Screen.first(tab(0), JScrollPane.class);
            show(page, 1200, 500);
            Screen.press(page, "Get started");
            int shownTo = Screen.onEdt(() -> page.getViewport().getViewPosition().y + page.getViewport().getHeight());
            Expect.equal(shownTo, page.getViewport().getView().getHeight(), "the last line shown");
            for (String step : new String[]{"1. Set the target scope", "2. Map the website", "3. Analyse the attack surface", "4. Test for vulnerabilities"})
                Expect.isTrue(Screen.text(page).contains(step), step);
        });

        Harness.test("the roadmap lists each feature that is not built, with its code", () -> {
            JTable table = Screen.first(tab(1), JTable.class);
            Expect.equal(table.getRowCount(), Math.max(1, Unbuilt.all().size()), "a row for each, or one that says there are none");
            for (int i = 0; i < Unbuilt.all().size(); i++) {
                Expect.equal(table.getValueAt(i, 1), Unbuilt.all().get(i).feature(), "the feature");
                Expect.equal(table.getValueAt(i, 2), Unbuilt.all().get(i).code(), "its code");
                Expect.isFalse(table.isCellEditable(i, 1), "it is read, not written");
            }
        });
    }
}
