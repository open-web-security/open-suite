package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JButton;
import javax.swing.SwingUtilities;

/** Ui.wholeWords only ever widens buttons to their words, all to one width. */
public final class WholeWordsTest {
    public void run() {
        Harness.suite("whole words on buttons");
        Harness.test("too narrow: all widened to the longest words; wide enough: left as given", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    JButton a = Ui.button("Add"), r = Ui.button("Remove the selected entries");
                    int need = r.getPreferredSize().width;
                    Ui.sizedAlike(40, a, r);
                    Ui.wholeWords(a, r);
                    Expect.equal(a.getPreferredSize().width, need, "the short one as wide as the longest words");
                    Expect.equal(r.getPreferredSize().width, need, "the long one whole");
                    JButton roomy = Ui.button("Add");
                    Ui.sized(roomy, 300);
                    int given = roomy.getPreferredSize().width;
                    Ui.wholeWords(roomy);
                    Expect.equal(roomy.getPreferredSize().width, given, "never narrowed");
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
