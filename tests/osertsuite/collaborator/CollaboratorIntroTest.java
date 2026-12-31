package osertsuite.collaborator;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** Collaborator's first visit: an introduction, Get started goes on, "Don't show this again" keeps it away. */
public final class CollaboratorIntroTest {

    private static <T> List<T> all(Component c, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) out.addAll(all(x, type));
        return out;
    }

    /** The card on show in the tab's holder. */
    private static Component shown(JComponent holder) {
        for (Component c : holder.getComponents()) if (c.isVisible()) return c;
        return null;
    }

    private static boolean says(Component c, String text) {
        for (JButton b : all(c, JButton.class)) if (text.equals(b.getText())) return true;
        return false;
    }

    public void run() {
        Harness.suite("collaborator introduction");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        Harness.test("a first visit shows the introduction; Get started goes on; Don't show this again keeps it away", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    ctx.settings().remove(CollaboratorTool.INTRO_HIDDEN);
                    CollaboratorTool t = new CollaboratorTool();
                    t.init(ctx);
                    JComponent holder = t.tabs()[0].component();
                    Expect.isTrue(says(shown(holder), "Get started"), "the introduction first");
                    JButton start = null;
                    for (JButton b : all(holder, JButton.class)) if ("Get started".equals(b.getText())) start = b;
                    start.doClick(0);
                    Expect.isFalse(says(shown(holder), "Get started"), "Get started: the tab itself");
                    Expect.isTrue(says(shown(holder), "Poll now"), "with its controls");
                    ctx.settings().setBool(CollaboratorTool.INTRO_HIDDEN, true);
                    JComponent again = new CollaboratorTool() {{ init(ctx); }}.tabs()[0].component();
                    Expect.isTrue(says(shown(again), "Poll now"), "once told not to, the tab opens at once");
                    ctx.settings().remove(CollaboratorTool.INTRO_HIDDEN);
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
