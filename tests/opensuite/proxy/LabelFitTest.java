package opensuite.proxy;

import opensuite.core.SuiteContext;
import opensuite.core.ToolModule;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;
import opensuite.ui.Ui;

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
                java.lang.reflect.Field f = Class.forName("opensuite.dashboard.DashboardTool").getDeclaredField("PROGRESS_COLUMN");
                f.setAccessible(true);
                int column = f.getInt(null);
                int needs = Ui.widest(Ui.BOLD, "Site map items added:", "Audit items in progress:", "Audit items completed:",
                        "Responses processed:", "Responses queued:", "Total audit items:");
                Expect.isTrue(column >= needs, "the column is " + column + " and the longest caption is " + needs);
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });

        Harness.test("the Site map's Contents heading and its search share a narrow pane without one over the other", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                opensuite.target.TargetTool target = new opensuite.target.TargetTool();
                target.init(ctx);
                JComponent[] map = new JComponent[1];
                SwingUtilities.invokeAndWait(() -> { for (ToolModule.Tab t : target.tabs()) if (t.title().equals("Site map")) map[0] = t.component(); });
                SwingUtilities.invokeAndWait(() -> {
                    JLabel heading = null;
                    for (JLabel l : all(map[0], JLabel.class)) if ("Contents".equals(l.getText())) heading = l;
                    Expect.notNull(heading, "the heading is there");
                    Container head = heading.getParent();
                    for (int width : new int[] { 440, 330 }) {
                        head.setSize(new Dimension(width, 34));
                        layout(head);
                        JTextField search = all(head, JTextField.class).get(0);
                        int headingEnd = heading.getX() + heading.getWidth();
                        int searchStart = SwingUtilities.convertPoint(search.getParent(), new Point(search.getX(), 0), head).x;
                        Expect.isTrue(searchStart >= headingEnd, "at " + width + " px the search starts at " + searchStart + ", the heading ends at " + headingEnd);
                        Expect.isTrue(search.getWidth() >= 80, "and it is wide enough to use: " + search.getWidth());
                    }
                });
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
