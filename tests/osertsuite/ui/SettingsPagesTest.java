package osertsuite.ui;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * Builds every page in the settings tree.
 *
 * <p>A page that throws while being built takes the whole dialog down, and
 * nothing notices until someone clicks that one entry in the tree. Five pages
 * did exactly that: the tables they carry were handed to a JTable from a field
 * initialiser, which runs before the constructor has set the column names, so
 * the table asked a model with null columns how many it had.
 *
 * <p>Clicking through the tools does not exercise any of this, which is why it
 * went out. This case clicks every entry for us.
 */
public final class SettingsPagesTest {

    public void run() {
        Harness.suite("settings pages");

        Harness.test("every page in the tree builds", () -> {
            SuiteContext ctx = new SuiteContext();
            List<String> failures = SettingsDialog.buildEveryPage(ctx);
            Expect.equal(String.join("\n    ", failures), "",
                    "pages that threw on the way open");
        });

        Harness.test("a page is built fresh each time it is shown", () -> {
            // The dialog releases its panes when it closes, so a second open
            // must be able to build them again rather than reuse dead ones.
            SuiteContext ctx = new SuiteContext();
            Expect.equal(String.join("\n    ", SettingsDialog.buildEveryPage(ctx)), "",
                    "first build");
            Expect.equal(String.join("\n    ", SettingsDialog.buildEveryPage(ctx)), "",
                    "second build");
        });

        Harness.test("a field in a settings row gives way in a narrow row; its button keeps its size", () -> {
            javax.swing.JTextField f = new javax.swing.JTextField();
            Ui.sized(f, 300);
            javax.swing.JButton b = Ui.button("Choose folder ...");
            javax.swing.JPanel row = osertsuite.ui.settings.SettingsPage.line(22, f, 5, b);
            int button = b.getPreferredSize().width;

            row.setSize(new java.awt.Dimension(900, 22));
            row.doLayout();
            Expect.equal(f.getWidth(), 300, "wide: the field is as asked");

            row.setSize(new java.awt.Dimension(300, 22));
            row.doLayout();
            Expect.isTrue(b.getX() + b.getWidth() <= row.getWidth(), "narrow: the button ends inside the row, at " + (b.getX() + b.getWidth()));
            Expect.equal(b.getWidth(), button, "narrow: the button keeps its width");
            Expect.isTrue(f.getWidth() < 300, "narrow: the field is what gave way");
        });

        Harness.test("going to a page in a folded group unfolds it and selects its row", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                SuiteContext ctx = new SuiteContext();
                java.lang.reflect.Field win = SettingsDialog.class.getDeclaredField("openWindow");
                win.setAccessible(true);
                javax.swing.SwingUtilities.invokeAndWait(() -> SettingsDialog.open(null, ctx, "Tools > Proxy"));
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    try {
                        javax.swing.JFrame f = (javax.swing.JFrame) win.get(null);
                        javax.swing.JTree tree = find(f.getContentPane());
                        Expect.notNull(tree, "the tree is there");
                        Expect.isTrue(tree.getSelectionPath().getLastPathComponent().toString().contains("name=Proxy"), "opened at Proxy");
                        SettingsDialog.open(null, ctx, "Suite > Performance");
                        Expect.isTrue(tree.getSelectionPath().getLastPathComponent().toString().contains("name=Performance"),
                                "the folded Suite group is unfolded and Performance is the selected row: " + tree.getSelectionPath());
                        f.dispose();
                    } catch (IllegalAccessException e) { throw new RuntimeException(e); }
                });
            } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static javax.swing.JTree find(java.awt.Container c) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof javax.swing.JTree t) return t;
            if (k instanceof java.awt.Container kc) { javax.swing.JTree t = find(kc); if (t != null) return t; }
        }
        return null;
    }
}
