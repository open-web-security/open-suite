package osertsuite.ui;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;

/** Project > Import project file is for a project on disk: a temporary project shows it greyed, saying so. */
public final class ProjectMenuTest {
    public void run() {
        Harness.suite("project menu");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        Harness.test("Import project file is greyed for a temporary project and offered for one on disk", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    SuiteFrame f = new SuiteFrame(ctx, "OSERT Suite");
                    f.buildUi();
                    try {
                        JMenu project = null;
                        for (int i = 0; i < f.menuBar().getMenuCount(); i++)
                            if (f.menuBar().getMenu(i) != null && "Project".equals(f.menuBar().getMenu(i).getText())) project = f.menuBar().getMenu(i);
                        Expect.isTrue(project != null, "a Project menu");
                        JMenu p = project;
                        Runnable open = () -> { for (javax.swing.event.MenuListener l : p.getMenuListeners()) l.menuSelected(new javax.swing.event.MenuEvent(p)); };
                        JMenuItem imp = null;
                        open.run();
                        for (java.awt.Component c : p.getMenuComponents()) if (c instanceof JMenuItem m && m.getText().startsWith("Import project file")) imp = m;
                        Expect.isTrue(imp != null && !imp.isEnabled() && imp.getText().equals("Import project file [disk projects only]"), "temporary: greyed and saying why");
                        ctx.setProjectFile(new java.io.File("work.osertsuite"));
                        open.run();
                        Expect.isTrue(imp.isEnabled() && imp.getText().equals("Import project file"), "on disk: offered");
                    } finally { f.dispose(); }
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
