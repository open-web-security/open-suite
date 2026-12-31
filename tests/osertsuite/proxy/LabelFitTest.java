package osertsuite.proxy;

import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.Ui;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** What a label or button says is given the room it takes, and a heading and its search do not lie over each other. */
public final class LabelFitTest {

    public void run() {
        Harness.suite("labels fit");

        Harness.test("the widest text is measured in the font at its size", () -> {
            Expect.equal(Ui.widest(Ui.BOLD, "a", "a much longer line", "mid") > Ui.widest(Ui.BOLD, "a"), true, "the longest decides");
            Expect.equal(Ui.widest(Ui.BOLD), 0, "no text, no width");
        });

        Harness.test("Open browser is as wide as its icon, text and padding need", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                ProxyServer server = new ProxyServer(ctx, Files.createTempDirectory("ot-label-fit"));
                ProxyTool.InterceptPanel[] panel = new ProxyTool.InterceptPanel[1];
                SwingUtilities.invokeAndWait(() -> panel[0] = new ProxyTool.InterceptPanel(ctx, server));
                SwingUtilities.invokeAndWait(() -> {
                    int seen = 0;
                    for (JButton b : all(panel[0], JButton.class)) {
                        if (!"Open browser".equals(b.getText()) || b.getIcon() == null) continue;
                        seen++;
                        int needs = b.getUI().getPreferredSize(b).width;
                        Expect.isTrue(b.getPreferredSize().width >= needs, "the button is " + b.getPreferredSize().width + " wide and its label needs " + needs);
                    }
                    Expect.equal(seen, 1, "the toolbar's Open browser button was found");
                });
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the Dashboard's progress captions all fit their column", () -> {
            try {
                java.lang.reflect.Field f = Class.forName("osertsuite.dashboard.DashboardTool").getDeclaredField("PROGRESS_COLUMN");
                f.setAccessible(true);
                int column = f.getInt(null);
                int needs = Ui.widest(Ui.BOLD, "Site map items added:", "Audit items in progress:", "Audit items completed:",
                        "Responses processed:", "Responses queued:", "Total audit items:");
                Expect.isTrue(column >= needs, "the column is " + column + " and the longest caption is " + needs);
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });

        Harness.test("the Site map's Contents search stays usable in a narrow pane", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                osertsuite.target.TargetTool target = new osertsuite.target.TargetTool();
                target.init(ctx);
                SwingUtilities.invokeAndWait(() -> { target.tabs(); });
                SwingUtilities.invokeAndWait(() -> { try {
                    java.lang.reflect.Field f = osertsuite.target.TargetTool.class.getDeclaredField("rightTabs");
                    f.setAccessible(true);
                    Container contents = (Container) ((javax.swing.JTabbedPane) f.get(target)).getComponentAt(0);
                    JTextField search = all(contents, JTextField.class).get(0);
                    Container head = search.getParent().getParent();
                    for (int width : new int[] { 440, 330 }) {
                        head.setSize(new Dimension(width, 34));
                        layout(head);
                        Expect.isTrue(search.getWidth() >= 80, "at " + width + " px it is wide enough to use: " + search.getWidth());
                        int end = SwingUtilities.convertPoint(search.getParent(), new Point(search.getX() + search.getWidth(), 0), head).x;
                        Expect.isTrue(end <= width, "and inside the pane: ends at " + end);
                    }
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); } });
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void layout(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container kc) layout(kc);
    }

    private static <T> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container kc) out.addAll(all(kc, type));
        }
        return out;
    }
}
