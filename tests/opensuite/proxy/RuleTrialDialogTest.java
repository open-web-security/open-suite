package opensuite.proxy;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** The box that tries a rule: it opens with a sample of the rule's kind, shows the result at once, and follows the sample as it is typed. */
public final class RuleTrialDialogTest {

    private static <T extends Component> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container cc) out.addAll(all(cc, type));
        }
        return out;
    }

    private static JDialog awaitDialog() throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            for (Window w : Window.getWindows()) if (w instanceof JDialog d && d.isVisible() && "Try this rule".equals(d.getTitle())) return d;
            Thread.sleep(20);
        }
        throw new AssertionError("the box did not open");
    }

    private static void until(java.util.function.BooleanSupplier ok, String what) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) { if (ok.getAsBoolean()) return; Thread.sleep(20); }
        throw new AssertionError(what);
    }

    public void run() {
        Harness.suite("rule trial box");

        Harness.test("it opens on a sample of the rule's kind, shows the result, and follows what is typed", () -> {
            MatchReplaceRule[] rule = {new MatchReplaceRule(true, MatchReplaceRule.REQ_HEADER, "^User-Agent.*$", "User-Agent: test", "")};
            SwingUtilities.invokeLater(() -> RuleTrialDialog.show(null, () -> rule[0]));
            try {
                JDialog d = awaitDialog();
                List<JTextArea> areas = all(d, JTextArea.class);
                JTextArea sample = areas.get(0), output = areas.get(1);
                Expect.isTrue(sample.isEditable() && !output.isEditable(), "the sample is typed over, the result is not");
                Expect.isTrue(sample.getText().startsWith("GET "), "a request sample for a request rule");
                until(() -> output.getText().contains("User-Agent: test"), "the result shows the rule's work");
                SwingUtilities.invokeAndWait(() -> sample.setText("GET / HTTP/1.1\nUser-Agent: other\n\n"));
                until(() -> output.getText().equals("GET / HTTP/1.1\nUser-Agent: test\n\n"), "the result follows the sample: " + output.getText());
                rule[0] = new MatchReplaceRule(true, MatchReplaceRule.REQ_HEADER, "^User-Agent.*$", "User-Agent: second", "");
                SwingUtilities.invokeAndWait(() -> sample.setText("GET / HTTP/1.1\nUser-Agent: x\n\n"));
                until(() -> output.getText().contains("second"), "a rule changed in the editor is read again");
                SwingUtilities.invokeAndWait(d::dispose);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
