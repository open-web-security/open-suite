package opensuite.repeater;

import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.lang.reflect.Field;
import java.util.List;

/** Building a group to send together: duplicating a tab N times. */
public final class GroupSendTest {

    private interface OnEdt { void run() throws Exception; }

    private static void onEdt(OnEdt action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { action.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static JTabbedPane tabsOf(RepeaterTool tool) {
        try {
            Field f = RepeaterTool.class.getDeclaredField("tabs");
            f.setAccessible(true);
            return (JTabbedPane) f.get(tool);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static RepeaterTool makeTool() {
        RepeaterTool tool = new RepeaterTool();
        tool.init(new SuiteContext());
        tool.tabs();
        return tool;
    }

    public void run() {
        Harness.suite("repeater group send");

        Harness.test("duplicating a tab that has no group makes a group of it and its copies", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            RepeaterTool.RepeaterTab[] first = new RepeaterTool.RepeaterTab[1];
            List<RepeaterTool.RepeaterTab>[] copies = new List[1];
            onEdt(() -> {
                tool[0] = makeTool();
                first[0] = (RepeaterTool.RepeaterTab) tabsOf(tool[0]).getComponentAt(0);
                copies[0] = tool[0].duplicateTab(first[0], 4);
            });
            Expect.equal(copies[0].size(), 4, "four copies");
            RepeaterTool.TabGroup g = tool[0].groupOfTab(first[0]);
            Expect.notNull(g, "the tab is now in a group");
            Expect.equal(g.members.size(), 5, "the group holds the tab and its four copies");
            for (RepeaterTool.RepeaterTab c : copies[0]) Expect.equal(tool[0].groupOfTab(c), g, "a copy is in the same group");
        });

        Harness.test("a copy of a grouped tab joins its group, and the count is kept to the limit", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            RepeaterTool.RepeaterTab[] first = new RepeaterTool.RepeaterTab[1];
            RepeaterTool.TabGroup[] g = new RepeaterTool.TabGroup[1];
            onEdt(() -> {
                tool[0] = makeTool();
                first[0] = (RepeaterTool.RepeaterTab) tabsOf(tool[0]).getComponentAt(0);
                g[0] = tool[0].createGroup("Coupon", new Color(0x26, 0x64, 0x9D), List.of(first[0]));
                tool[0].duplicateTab(first[0], 2);
                tool[0].duplicateTab(first[0], 1000);
            });
            Expect.equal(g[0].members.size(), 1 + 2 + RepeaterTool.MAX_COPIES, "the group has the tab, two copies and at most the limit more");
            Expect.equal(g[0].name, "Coupon", "no second group was made");
        });
    }
}
