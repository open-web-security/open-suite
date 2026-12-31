package osertsuite.proxy;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** Match and replace: the HTTP rules' Item column holds its common values whole. */
public final class MatchReplaceItemTest {
    private static List<JTable> tables(Component c) {
        List<JTable> out = new ArrayList<>();
        if (c instanceof JTable t) out.add(t);
        if (c instanceof Container k) for (Component x : k.getComponents()) out.addAll(tables(x));
        return out;
    }

    public void run() {
        Harness.suite("match and replace columns");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        Harness.test("the Item column is never narrower than \"Response header\" needs", () -> {
            try {
                java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("ot-mr-item");
                SwingUtilities.invokeAndWait(() -> { try {
                    SuiteContext ctx = new SuiteContext();
                    MatchReplacePanel p = new MatchReplacePanel(new ProxyServer(ctx, dir));
                    JTable http = null;
                    for (JTable t : tables(p)) if (t.getColumnCount() > 2 && "Name".equals(t.getColumnName(2))) http = t;
                    Expect.isTrue(http != null, "the HTTP rules table");
                    int need = Ui.widest(http.getFont(), "Response header");
                    Expect.isTrue(http.getColumnModel().getColumn(1).getMinWidth() > need, "its least width holds the words");
                } catch (Exception e) { throw new RuntimeException(e); } });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
