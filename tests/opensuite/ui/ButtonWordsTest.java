package opensuite.ui;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JButton;
import javax.swing.SwingUtilities;

/** A width given to a button for one font never cuts its words in another. */
public final class ButtonWordsTest {

    public void run() {
        Harness.suite("button widths keep their words");
        Harness.test("a button given too little width for its words is as wide as they need, and one with room keeps its width", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    JButton cut = Ui.button("Import / export CA certificate");
                    int natural = cut.getPreferredSize().width;
                    Ui.sized(cut, 40);
                    Expect.isTrue(cut.getPreferredSize().width >= natural, "widened to its words: " + cut.getPreferredSize().width + " of " + natural);
                    JButton roomy = Ui.button("Add");
                    Ui.sized(roomy, 300);
                    Expect.isTrue(Math.abs(roomy.getPreferredSize().width - 300) <= 40, "kept near the width given: " + roomy.getPreferredSize().width);
                    JButton a = Ui.button("Add"), r = Ui.button("Remove a long listener entry");
                    int rNatural = r.getPreferredSize().width;
                    Ui.sizedAlike(30, a, r);
                    Expect.equal(a.getPreferredSize().width, r.getPreferredSize().width, "alike: one width");
                    Expect.isTrue(r.getPreferredSize().width >= rNatural, "wide enough for the longest words");
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
