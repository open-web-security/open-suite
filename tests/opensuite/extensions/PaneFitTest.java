package opensuite.extensions;

import opensuite.core.SuiteContext;
import opensuite.core.ToolModule;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;
import opensuite.ui.ToolHost;

import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;

/** Panes that sit beside others scroll their tabs, a table fills its pane, and an empty state centres its sentence. */
public final class PaneFitTest {

    public void run() {
        Harness.suite("pane fit");

        Harness.test("the Extensions details table gives Detail the rest of the pane, and scrolls below its least width", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                ToolHost host = new ToolHost() {
                    @Override public void toolAdded(ToolModule m) { }
                    @Override public void toolRemoved(ToolModule m) { }
                };
                InstalledPanel[] panel = new InstalledPanel[1];
                SwingUtilities.invokeAndWait(() -> panel[0] = new InstalledPanel(new ExtensionLoader(ctx, host, null)));
                SwingUtilities.invokeAndWait(() -> {
                    JTable[] found = new JTable[1];
                    for (JTable t : all(panel[0], JTable.class)) if (t.getColumnCount() == 2 && "Detail".equals(t.getColumnName(1))) found[0] = t;
                    JTable dt = found[0];
                    Expect.notNull(dt, "the details table is there");
                    JScrollPane sp = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, dt);
                    int least = dt.getColumnModel().getColumn(0).getMinWidth() + dt.getColumnModel().getColumn(1).getMinWidth();

                    sp.setSize(new Dimension(least * 2, 300));
                    sp.doLayout(); sp.getViewport().doLayout(); dt.doLayout();
                    int sum = dt.getColumnModel().getColumn(0).getWidth() + dt.getColumnModel().getColumn(1).getWidth();
                    Expect.equal(sum, sp.getViewport().getWidth(), "wide: the columns fill the pane, no blank strip");

                    sp.setSize(new Dimension(least / 2, 300));
                    sp.doLayout(); sp.getViewport().doLayout(); dt.doLayout();
                    Expect.isTrue(dt.getWidth() >= least, "narrow: the table keeps its least width and the pane scrolls");
                });
            } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the detail panes of Target and Collaborator scroll their tabs rather than stack them", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                for (ToolModule tool : new ToolModule[] { new opensuite.target.TargetTool(), new opensuite.collaborator.CollaboratorTool() }) {
                    tool.init(ctx);
                    SwingUtilities.invokeAndWait(() -> {
                        int seen = 0;
                        for (ToolModule.Tab t : tool.tabs())
                            for (JTabbedPane p : all(t.component(), JTabbedPane.class))
                                if (hasTab(p, "Advisory") || tool instanceof opensuite.collaborator.CollaboratorTool) {
                                    seen++;
                                    Expect.equal(p.getTabLayoutPolicy(), JTabbedPane.SCROLL_TAB_LAYOUT, tool.name() + " detail tabs scroll");
                                }
                        Expect.isTrue(seen > 0, tool.name() + ": the detail tabs were found");
                    });
                }
            } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the Collaborator's empty state centres its sentence", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                ToolModule tool = new opensuite.collaborator.CollaboratorTool();
                tool.init(ctx);
                SwingUtilities.invokeAndWait(() -> {
                    boolean found = false;
                    for (ToolModule.Tab t : tool.tabs())
                        for (JLabel l : all(t.component(), JLabel.class))
                            if (l.getText() != null && l.getText().contains("Copy to clipboard") && l.getText().contains("text-align:center")) found = true;
                    Expect.isTrue(found, "the sentence is a centred paragraph");
                });
            } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static boolean hasTab(JTabbedPane p, String title) {
        for (int i = 0; i < p.getTabCount(); i++) if (title.equals(p.getTitleAt(i))) return true;
        return false;
    }

    private static <T extends Component> List<T> all(Container root, Class<T> type) {
        List<T> out = new ArrayList<>();
        collect(root, type, out);
        return out;
    }

    private static <T extends Component> void collect(Component c, Class<T> type, List<T> out) {
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component child : k.getComponents()) collect(child, type, out);
    }
}
