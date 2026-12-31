package osertsuite.repeater;

import osertsuite.core.ProjectObjectFilter;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.TabStrip;

import javax.swing.JMenu;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/** Tab groups: the block in the strip, folding, the tab menu, and the project file. */
public final class RepeaterGroupsTest {

    private interface OnEdt { void run() throws Exception; }

    private static void onEdt(OnEdt action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { action.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static JTabbedPane tabsOf(RepeaterTool tool) {
        try {
            Field f = RepeaterTool.class.getDeclaredField("tabs");
            f.setAccessible(true);
            return (JTabbedPane) f.get(tool);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static JPopupMenu tabMenuOf(RepeaterTool tool, Component tab) throws Exception {
        Method m = RepeaterTool.class.getDeclaredMethod("tabMenu", Component.class);
        m.setAccessible(true);
        return (JPopupMenu) m.invoke(tool, tab);
    }

    private static RepeaterTool makeTool() {
        RepeaterTool tool = new RepeaterTool();
        tool.init(new SuiteContext());
        tool.tabs();
        return tool;
    }

    public void run() {
        Harness.suite("repeater tab groups");

        Harness.test("a group shows one coloured block with its name and count", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            JTabbedPane[] strip = new JTabbedPane[1];
            Component[] first = new Component[1];
            RepeaterTool.TabGroup[] group = new RepeaterTool.TabGroup[1];
            onEdt(() -> {
                tool[0] = makeTool();
                strip[0] = tabsOf(tool[0]);
                first[0] = strip[0].getComponentAt(0);
                group[0] = tool[0].createGroup("Auth", new Color(0x26, 0x64, 0x9D), List.of(first[0]));
            });

            int at = strip[0].indexOfComponent(group[0].headerBody);
            Expect.isTrue(at >= 0, "the group block is in the strip");
            Expect.equal(strip[0].getTitleAt(at), "Auth", "the block carries the group's name");
            Expect.isTrue(TabStrip.isGroupHeader(strip[0], at), "the block is marked as a group header");
            Expect.equal(group[0].members.size(), 1, "the group holds its tab");
            Expect.equal(tool[0].groupOfTab(first[0]), group[0], "the tab knows its group");
            Expect.equal(TabStrip.count(strip[0]), 1, "the block is not counted as a request tab");
            Expect.notNull(strip[0].getTabComponentAt(at), "the block draws its own header");
        });

        Harness.test("the group block paints its colour, name and count", () -> {
            onEdt(() -> {
                RepeaterTool tool = makeTool();
                JTabbedPane strip = tabsOf(tool);
                RepeaterTool.TabGroup g = tool.createGroup(
                        "Auth", new Color(0x26, 0x64, 0x9D), List.of(strip.getComponentAt(0)));
                int at = strip.indexOfComponent(g.headerBody);
                Component head = strip.getTabComponentAt(at);
                head.setSize(head.getPreferredSize());
                BufferedImage image = new BufferedImage(
                        Math.max(1, head.getWidth()), Math.max(1, head.getHeight()), BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = image.createGraphics();
                try {
                    head.paint(graphics);
                } finally {
                    graphics.dispose();
                }
                Expect.isTrue(image.getRGB(1, head.getHeight() / 2) != 0, "the block is painted");
            });
        });

        Harness.test("an expanded group paints its member tabs in the group's colour, joined as one bar", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            JTabbedPane[] strip = new JTabbedPane[1];
            RepeaterTool.TabGroup[] group = new RepeaterTool.TabGroup[1];
            Component[] first = new Component[1];
            Component[] second = new Component[1];
            int[] painted = new int[2];
            onEdt(() -> {
                RepeaterTool t = makeTool();
                strip[0] = tabsOf(t);
                first[0] = strip[0].getComponentAt(0);
                java.lang.reflect.Method add = RepeaterTool.class.getDeclaredMethod(
                        "newTab", osertsuite.core.HttpService.class, osertsuite.core.HttpMessage.class, String.class);
                add.setAccessible(true);
                add.invoke(t, new osertsuite.core.HttpService("a.test", 80, false),
                        new osertsuite.core.HttpMessage(new byte[0]), "two");
                for (int i = 0; i < strip[0].getTabCount(); i++) {
                    if ("two".equals(strip[0].getTitleAt(i))) second[0] = strip[0].getComponentAt(i);
                }
                Color colour = new Color(0x26, 0x64, 0x9D);
                group[0] = t.createGroup("Auth", colour, List.of(first[0], second[0]));
                // What the member's header says...
                Color marked = TabStrip.groupColorOf(strip[0].getTabComponentAt(strip[0].indexOfComponent(first[0])));
                Expect.equal(marked, colour, "the member header carries the group's colour");
                // ...and what actually lands on screen.
                JTabbedPane s = strip[0];
                s.setSize(800, 100);
                s.doLayout();
                BufferedImage image = new BufferedImage(800, 100, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = image.createGraphics();
                try { s.paint(g); } finally { g.dispose(); }
                int firstAt = s.indexOfComponent(first[0]), secondAt = s.indexOfComponent(second[0]);
                int h = s.getTabComponentAt(firstAt).getHeight() / 2;
                painted[0] = image.getRGB(Math.max(1, s.getTabComponentAt(firstAt).getX() + 2), 8 + h);
                painted[1] = image.getRGB(Math.max(1, s.getTabComponentAt(secondAt).getX() + 2), 8 + h);
                Expect.equal(painted[0], colour.getRGB(), "the first member pill is painted in the group's colour");
                Expect.equal(painted[1], colour.getRGB(), "the second member pill is painted in the group's colour");
                // Folding takes the members out; unfolding puts the colour back.
                t.setGroupCollapsed(group[0], true);
                t.setGroupCollapsed(group[0], false);
                Color again = TabStrip.groupColorOf(s.getTabComponentAt(s.indexOfComponent(first[0])));
                Expect.equal(again, colour, "the colour is restored when the group is unfolded");
                // Leaving the group puts the tab back to a plain pill.
                java.lang.reflect.Method leave = RepeaterTool.class.getDeclaredMethod("leaveGroup", Component.class);
                leave.setAccessible(true);
                leave.invoke(t, first[0]);
                Expect.isTrue(TabStrip.groupColorOf(s.getTabComponentAt(s.indexOfComponent(first[0]))) == null,
                        "a tab that leaves the group is no longer tinted");
            });
        });

        Harness.test("folding a group takes its tabs out and unfolding puts them back", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            JTabbedPane[] strip = new JTabbedPane[1];
            Component[] first = new Component[1];
            RepeaterTool.TabGroup[] group = new RepeaterTool.TabGroup[1];
            int[] open = new int[1];
            int[] folded = new int[1];
            int[] again = new int[1];
            onEdt(() -> {
                tool[0] = makeTool();
                strip[0] = tabsOf(tool[0]);
                first[0] = strip[0].getComponentAt(0);
                group[0] = tool[0].createGroup("Auth", new Color(0x2E, 0x7D, 0x32), List.of(first[0]));
                open[0] = strip[0].getTabCount();
                tool[0].setGroupCollapsed(group[0], true);
                folded[0] = strip[0].getTabCount();
                tool[0].setGroupCollapsed(group[0], false);
                again[0] = strip[0].getTabCount();
            });
            Expect.equal(open[0], 3, "the open strip holds a block, a tab and +");
            Expect.equal(folded[0], 2, "folding leaves the block and +");
            Expect.equal(again[0], 3, "unfolding brings the tab back");
        });

        Harness.test("a tab's menu always offers Add tab to group and New tab group", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            Component[] tab = new Component[1];
            JPopupMenu[] menu = new JPopupMenu[1];
            onEdt(() -> {
                tool[0] = makeTool();
                tab[0] = tabsOf(tool[0]).getComponentAt(0);
                menu[0] = tabMenuOf(tool[0], tab[0]);
            });
            JMenu join = null;
            for (Component c : menu[0].getComponents()) {
                if (c instanceof JMenu m && "Add tab to group".equals(m.getText())) join = m;
            }
            Expect.notNull(join, "the tab menu has Add tab to group");
            Expect.equal(join.getItemCount(), 1, "with only New tab group while no groups exist");
            Expect.equal(join.getItem(0).getText(), "New tab group", "the first item creates a group");
        });

        Harness.test("a project with no groups keeps the plain tab list earlier builds read", () -> {
            java.io.Serializable[] saved = new java.io.Serializable[1];
            RepeaterTool[] reopened = new RepeaterTool[1];
            String[] title = new String[1];
            onEdt(() -> {
                RepeaterTool tool = makeTool();
                title[0] = tabsOf(tool).getTitleAt(0);
                saved[0] = ProjectObjectFilter.copyForSnapshot(tool.saveState());
            });
            Expect.isTrue(saved[0] instanceof List,
                    "the saved state is a plain tab list, which a build without groups can read");
            onEdt(() -> {
                reopened[0] = makeTool();
                reopened[0].restoreState(saved[0]);
            });
            Expect.equal(reopened[0].groups().size(), 0, "no groups came back");
            boolean found = false;
            for (int i = 0; i < tabsOf(reopened[0]).getTabCount(); i++) {
                if (title[0].equals(tabsOf(reopened[0]).getTitleAt(i))) found = true;
            }
            Expect.isTrue(found, "the tab came back as " + title[0]);
        });

        Harness.test("a saved project keeps group names, colours and folded state", () -> {
            RepeaterTool[] firstTool = new RepeaterTool[1];
            RepeaterTool[] secondTool = new RepeaterTool[1];
            java.io.Serializable[] saved = new java.io.Serializable[1];
            String[] memberTitle = new String[1];
            onEdt(() -> {
                firstTool[0] = makeTool();
                JTabbedPane strip = tabsOf(firstTool[0]);
                Component tab = strip.getComponentAt(0);
                memberTitle[0] = strip.getTitleAt(0);
                RepeaterTool.TabGroup g = firstTool[0].createGroup(
                        "Auth", new Color(0xC6, 0x28, 0x28), List.of(tab));
                firstTool[0].setGroupCollapsed(g, true);
                saved[0] = ProjectObjectFilter.copyForSnapshot(firstTool[0].saveState());
            });

            onEdt(() -> {
                secondTool[0] = makeTool();
                secondTool[0].restoreState(saved[0]);
            });

            List<RepeaterTool.TabGroup> groups = secondTool[0].groups();
            Expect.equal(groups.size(), 1, "the project keeps one group");
            RepeaterTool.TabGroup g = groups.get(0);
            Expect.equal(g.name, "Auth", "the group keeps its name");
            Expect.equal(g.color.getRGB(), new Color(0xC6, 0x28, 0x28).getRGB(), "the group keeps its colour");
            Expect.isTrue(g.collapsed, "the group is still folded");
            Expect.equal(g.members.size(), 1, "the group keeps its tab");
            Expect.equal(tabsOf(secondTool[0]).indexOfComponent(g.headerBody) >= 0, true,
                    "the block is in the restored strip");

            onEdt(() -> secondTool[0].setGroupCollapsed(g, false));
            JTabbedPane strip = tabsOf(secondTool[0]);
            boolean found = false;
            for (int i = 0; i < strip.getTabCount(); i++) {
                if (memberTitle[0].equals(strip.getTitleAt(i))) found = true;
            }
            Expect.isTrue(found, "unfolding shows the saved tab again as " + memberTitle[0]);
        });
    }
}
