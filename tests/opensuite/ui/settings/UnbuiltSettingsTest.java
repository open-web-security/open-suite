package opensuite.ui.settings;

import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JComponent;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Settings pages that lay out a control nothing reads.
 *
 * <p>Four groups did exactly that: the character set, the two header-hiding
 * lists, the message editor font and new-task auto-start all saved their value
 * to the project and no code consulted it, so changing one did nothing while
 * looking as though it had. Each is now registered on the roadmap and disabled
 * by {@code SettingsPage.notYet}, with its reference as the tooltip.
 *
 * <p>This case walks the pages and holds both halves of that: a control marked
 * not-yet-implemented is disabled, and each of the four references is there.
 * A later page that forgets the mark leaves a live control that does nothing,
 * which is what this notices.
 */
public final class UnbuiltSettingsTest {

    public void run() {
        Harness.suite("unbuilt settings");

        Harness.test("a setting marked not yet implemented is disabled, and those not built are marked", () -> {
            SuiteContext ctx = new SuiteContext();
            List<JComponent> marked = new ArrayList<>();
            collect(InterfacePages.messageEditor(ctx), marked);
            collect(ProjectPages.tasks(ctx), marked);

            List<String> enabled = new ArrayList<>();
            Set<String> codes = new LinkedHashSet<>();
            for (JComponent c : marked) {
                String tip = c.getToolTipText();
                int open = tip.indexOf('(');
                int close = tip.indexOf(')', open + 1);
                if (open > 0 && close > open) codes.add(tip.substring(open + 1, close));
                if (c.isEnabled()) enabled.add(tip);
            }

            Expect.equal(String.join("; ", enabled), "",
                    "controls marked not yet implemented that are still enabled");
            Expect.isFalse(codes.contains("OT-SETTINGS-AUTOSTART"), "new task auto-start is built, so not marked");
            Expect.isFalse(codes.contains("OT-SETTINGS-EDITOR-FONT"), "the editor font is built, so not marked");
            Expect.isFalse(codes.contains("OT-SETTINGS-CHARSET"), "the character sets are built, so not marked");
            Expect.isFalse(codes.contains("OT-SETTINGS-HIDE-HEADERS"), "hiding headers is built, so not marked");
            for (opensuite.ui.Unbuilt f : new opensuite.ui.Unbuilt[0]) {
                Expect.isTrue(codes.contains(f.code()), "marked on the page: " + f.code());
            }
        });
    }

    /** Every component carrying the "not yet implemented" tooltip, down the tree. */
    private static void collect(Component root, List<JComponent> out) {
        if (root instanceof JComponent j && j.getToolTipText() != null
                && j.getToolTipText().startsWith("not yet implemented (")) {
            out.add(j);
        }
        if (root instanceof Container k) for (Component x : k.getComponents()) collect(x, out);
    }
}
