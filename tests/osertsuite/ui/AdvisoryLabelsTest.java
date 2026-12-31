package osertsuite.ui;

import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;

/** An advisory's field labels stay whole in a narrow pane: the value wraps, the label does not. */
public final class AdvisoryLabelsTest {
    public void run() {
        Harness.suite("advisory labels");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        Harness.test("in a narrow pane \"Confidence:\" and \"Parameter:\" stay on one line", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> { try {
                    Issue i = new Issue("Cross-site scripting (reflected)", Issue.Severity.HIGH, Issue.Confidence.FIRM,
                            new HttpService("shop.test", 80, false), "/products/item?id=%3Cscript%3Ealert(1)%3C%2Fscript%3E-a-long-address-that-wraps", "id",
                            "detail", "background", "remediation", null, null);
                    JEditorPane p = Advisory.pane();
                    p.setText(Advisory.renderBody(i));
                    p.setSize(330, 2000);
                    p.setSize(330, p.getPreferredSize().height);
                    String text = p.getDocument().getText(0, p.getDocument().getLength());
                    for (String label : new String[]{"Confidence:", "Parameter:"}) {
                        int at = text.indexOf(label);
                        Expect.isTrue(at >= 0, label + " is there: " + text);
                        java.awt.geom.Rectangle2D first = p.modelToView2D(at), last = p.modelToView2D(at + label.length() - 1);
                        Expect.isTrue(Math.abs(first.getY() - last.getY()) < 1, label + " on one line");
                    }
                } catch (Exception e) { throw new RuntimeException(e); } });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
