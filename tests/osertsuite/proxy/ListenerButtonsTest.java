package osertsuite.proxy;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** Settings > Proxy: the listener and certificate buttons show their words whole in the font in use. */
public final class ListenerButtonsTest {

    private static List<JButton> buttons(Component c) {
        List<JButton> out = new ArrayList<>();
        if (c instanceof JButton b && b.getText() != null && !b.getText().isEmpty()) out.add(b);
        if (c instanceof Container k) for (Component x : k.getComponents()) out.addAll(buttons(x));
        return out;
    }

    public void run() {
        Harness.suite("proxy listener page buttons");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        Harness.test("Add, Edit, Remove and the certificate buttons are never narrower than their words", () -> {
            try {
                java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("ot-listener-buttons");
                SwingUtilities.invokeAndWait(() -> { try {
                    SuiteContext ctx = new SuiteContext();
                    ListenersPanel p = new ListenersPanel(ctx, new ProxyServer(ctx, dir));
                    int seen = 0;
                    for (JButton b : buttons(p)) {
                        String t = b.getText();
                        if (!List.of("Add", "Edit", "Remove", "Import / export CA certificate", "Regenerate CA certificate").contains(t)) continue;
                        seen++;
                        JButton fresh = osertsuite.ui.Ui.button(t);
                        fresh.setFont(b.getFont());
                        Expect.isTrue(b.getPreferredSize().width >= fresh.getPreferredSize().width,
                                t + ": " + b.getPreferredSize().width + " for words needing " + fresh.getPreferredSize().width);
                    }
                    Expect.equal(seen, 5, "the five buttons");
                } catch (Exception e) { throw new RuntimeException(e); } });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
