package opensuite.ui.settings;

import opensuite.core.SuiteContext;
import opensuite.proxy.BrowserAddons;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

/** Settings > Tools > Browser lists the add-ons that ship with the browser, each with a box that is on by default and is kept. */
public final class BrowserAddonSettingTest {

    private static List<JCheckBox> boxes(Container c) {
        List<JCheckBox> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (k instanceof JCheckBox b) out.add(b);
            if (k instanceof Container kc) out.addAll(boxes(kc));
        }
        return out;
    }

    public void run() {
        Harness.suite("browser add-on setting");

        Harness.test("the page has a Browser add-ons block with a box for the DOM XSS tracer, on by default, that is kept and restored", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            SuiteContext ctx = new SuiteContext();
            String key = BrowserAddons.DOM_XSS_TRACER.settingsKey();
            ctx.settings().remove(key);
            try {
                SettingsPage[] page = new SettingsPage[1];
                SwingUtilities.invokeAndWait(() -> page[0] = ToolPages.browser(ctx, null));
                Expect.isTrue(page[0].blockTitles().contains("Browser add-ons"), "the block is on the page: " + page[0].blockTitles());
                JCheckBox box = null;
                for (JCheckBox b : boxes(page[0])) if (b.getText().contains(BrowserAddons.DOM_XSS_TRACER.name())) box = b;
                Expect.notNull(box, "a box for the add-on");
                JCheckBox shown = box;
                Expect.isTrue(shown.isSelected(), "on by default");
                SwingUtilities.invokeAndWait(shown::doClick);
                Expect.isFalse(ctx.settings().getBool(key, true), "switched off, and the setting says so");
                SwingUtilities.invokeAndWait(page[0]::restoreAll);
                Expect.isTrue(ctx.settings().getBool(key, false), "restoring the defaults turns it on");
                SwingUtilities.invokeAndWait(() -> { });
                Expect.isTrue(shown.isSelected(), "and the box shows it");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                ctx.settings().remove(key);
            }
        });
    }
}
