package osertsuite.intruder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The payload types are offered in a set order under their names, and each says what it makes when it is chosen. */
public final class PayloadTypesTest {

    private static final String SIMPLE_LIST = "A plain list of strings, each used as a payload.";

    public void run() {
        Harness.suite("payload types");

        Harness.test("the payload types are listed in order, under their names", () -> onEdt(() -> {
            JComboBox<?> combo = combo(new PayloadSet());
            List<String> names = new ArrayList<>();
            // As the drop-down shows them: the model holds each name as written, the list gives it a leading capital.
            for (int i = 0; i < combo.getItemCount(); i++) names.add(osertsuite.ui.Ui.sentence(String.valueOf(combo.getItemAt(i))));
            Expect.equal(String.join(", ", names), String.join(", ", List.of(
                    "Simple list", "Runtime file", "Custom iterator", "Character substitution", "Case modification",
                    "Recursive grep", "Character blocks", "Numbers", "Dates", "Brute forcer", "Null payloads",
                    "Character frobber", "Bit flipper", "Username generator", "ECB block shuffler", "Copy other payload")),
                    "the payload types");
        }));

        Harness.test("each payload type has a sentence of its own under Payload configuration while it is chosen", () -> onEdt(() -> {
            PayloadSet set = new PayloadSet();
            JComboBox<?> combo = combo(set);
            JTextArea shown = text(set, SIMPLE_LIST);
            Expect.notNull(shown, "the simple list's sentence is shown first");
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < combo.getItemCount(); i++) {
                combo.setSelectedIndex(i);
                String text = shown.getText();
                Expect.isTrue(text != null && !text.isBlank(), combo.getItemAt(i) + " says what it makes");
                Expect.isTrue(seen.add(text), combo.getItemAt(i) + " has a sentence of its own, not \"" + text + "\"");
            }
            combo.setSelectedIndex(0);
            Expect.equal(shown.getText(), SIMPLE_LIST, "back to the simple list, back to its sentence");
        }));
    }

    private static JComboBox<?> combo(PayloadSet set) {
        try {
            java.lang.reflect.Field f = PayloadSet.class.getDeclaredField("typeCombo");
            f.setAccessible(true);
            return (JComboBox<?>) f.get(set);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    private static JTextArea text(Container c, String text) {
        for (Component k : c.getComponents()) {
            if (k instanceof JTextArea a && text.equals(a.getText())) return a;
            if (k instanceof Container kc) { JTextArea a = text(kc, text); if (a != null) return a; }
        }
        return null;
    }

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException x) throw x;
            if (e.getCause() instanceof Error er) throw er;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }
}
