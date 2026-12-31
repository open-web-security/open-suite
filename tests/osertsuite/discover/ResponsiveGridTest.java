package osertsuite.discover;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import java.awt.Dimension;

/** Tests the grid that takes as many columns as the width allows and wraps the rest. */
public final class ResponsiveGridTest {

    private static ResponsiveGrid grid(int cells, int width) {
        ResponsiveGrid g = new ResponsiveGrid(200, 5, 10);
        for (int i = 0; i < cells; i++) {
            JLabel l = new JLabel("cell " + i);
            l.setPreferredSize(new Dimension(50, 30));
            g.add(l);
        }
        g.setSize(width, 10);
        g.doLayout();
        return g;
    }

    public void run() {
        Harness.suite("responsive grid");

        Harness.test("as many columns as the width holds, at most the maximum, at least one", () -> {
            ResponsiveGrid g = new ResponsiveGrid(200, 5, 10);
            Expect.equal(g.columnsFor(1100), 5, "wide: all five");
            Expect.equal(g.columnsFor(1040), 5, "exactly five cells and four gaps");
            Expect.equal(g.columnsFor(1039), 4, "a pixel less");
            Expect.equal(g.columnsFor(430), 2, "two");
            Expect.equal(g.columnsFor(150), 1, "narrower than one cell");
            Expect.equal(g.columnsFor(0), 5, "not laid out yet: the most");
        });

        Harness.test("the cells fill the width in equal parts and the rows wrap under the first", () -> {
            ResponsiveGrid g = grid(5, 640);   // three columns
            Expect.equal(g.getComponent(0).getWidth(), (640 - 20) / 3, "equal cell width");
            Expect.equal(g.getComponent(2).getX() + g.getComponent(2).getWidth() <= 640, true, "the third column ends inside the width");
            Expect.equal(g.getComponent(3).getX(), 0, "the fourth starts the second row");
            Expect.equal(g.getComponent(3).getY(), 30 + 10, "below the first row and its gap");
        });

        Harness.test("the height asked for follows the rows the width gives", () -> {
            Expect.equal(grid(5, 1100).getPreferredSize().height, 30, "one row");
            Expect.equal(grid(5, 640).getPreferredSize().height, 30 + 10 + 30, "two rows");
            Expect.equal(grid(5, 150).getPreferredSize().height, 5 * 30 + 4 * 10, "one column: five rows");
            Expect.equal(grid(5, 640).getMaximumSize().height, 70, "never stretched taller than it asks");
        });
    }
}
