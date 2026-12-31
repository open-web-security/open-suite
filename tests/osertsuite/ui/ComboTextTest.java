package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;

/** Drop-down items read with a leading capital, except in a drop-down of names shown as written. */
public final class ComboTextTest {

    private static String shown(JComboBox<String> c, String item) {
        return ((JLabel) c.getRenderer().getListCellRendererComponent(new JList<>(), item, 0, false, false)).getText();
    }

    public void run() {
        Harness.suite("drop-down text");

        Harness.test("an ordinary drop-down gives its items a leading capital", () -> {
            JComboBox<String> c = Ui.combo(new String[]{"a-z"});
            Expect.equal(shown(c, "status"), "Status", "capitalised");
        });

        Harness.test("a drop-down of names shows them as written", () -> {
            JComboBox<String> c = Ui.comboAsWritten(new String[]{"a-z"});
            Expect.equal(shown(c, "a-z"), "a-z", "a-z");
            Expect.equal(shown(c, "3 letter words"), "3 letter words", "3 letter words");
            Expect.equal(shown(c, "passwords.txt"), "passwords.txt", "a file name");
        });
    }
}
