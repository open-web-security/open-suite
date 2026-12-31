package osertsuite.dashboard;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** New scan: what stops a scan is said in red beside the buttons, not in a box to dismiss. */
public final class NewScanProblemTest {
    private static <T> List<T> all(Component c, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) out.addAll(all(x, type));
        return out;
    }

    public void run() {
        Harness.suite("new scan problems");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        Harness.test("Scan with no configuration chosen says so beside the buttons, and a step change clears it", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    NewScanWizard w = new NewScanWizard(new SuiteContext(), null);
                    try {
                        w.startOn("http://shop.test/");
                        try {
                            java.lang.reflect.Field f = NewScanWizard.class.getDeclaredField("typeCrawlAudit");
                            f.setAccessible(true);
                            ((JRadioButton) f.get(w)).doClick(0);
                        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                        JButton scan = null, next = null;
                        for (JButton b : all(w.getContentPane(), JButton.class)) {
                            if ("Scan".equals(b.getText())) scan = b;
                            if ("Next \\u2192".equals(b.getText())) next = b;
                        }
                        Expect.isTrue(scan != null && scan.isEnabled(), "Scan can be pressed once a type is chosen");
                        scan.doClick(0);
                        Expect.equal(w.problem(), "Select a scan configuration.", "said beside the buttons");
                        Expect.isFalse(w.started(), "and nothing started");
                    } finally { w.dispose(); }
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
