package osertsuite.extensions;

import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

/** Panes that sit beside others scroll their tabs, and an empty state centres its sentence. */
public final class PaneFitTest {

    public void run() {
        Harness.suite("pane fit");

        Harness.test("the detail panes of Target and Collaborator scroll their tabs rather than stack them", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                for (ToolModule tool : new ToolModule[] { new osertsuite.target.TargetTool(), new osertsuite.collaborator.CollaboratorTool() }) {
                    tool.init(ctx);
                    SwingUtilities.invokeAndWait(() -> {
                        int seen = 0;
                        for (ToolModule.Tab t : tool.tabs())
                            for (JTabbedPane p : all(t.component(), JTabbedPane.class))
                                if (hasTab(p, "Advisory") || tool instanceof osertsuite.collaborator.CollaboratorTool) {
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
                ToolModule tool = new osertsuite.collaborator.CollaboratorTool();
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
