package osertsuite.intruder;

import osertsuite.core.ResourcePool;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;
import osertsuite.ui.FormState;
import osertsuite.ui.ResourcePoolPanel;

import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Container;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** What an attack's panes hold beyond their controls is part of its configuration: processing rules, extract rules, the pool chosen, a custom iterator's lists. */
public final class AttackConfigurationTest {

    /** A second panel set up from the first, by way of the text a configuration is saved as. */
    private static <T extends JComponent> T copy(T from, Supplier<T> make) {
        return Screen.onEdt(() -> {
            T to = make.get();
            Map<String, String> state = IntruderTool.configFrom(IntruderTool.configText(FormState.capture(from)));
            FormState.apply(to, state);
            Expect.equal(FormState.capture(to), FormState.capture(from), "everything the first holds");
            return to;
        });
    }

    private static void type(Container form, int field, String words) {
        Screen.onEdt(() -> { Screen.all(form, JTextField.class).stream().filter(JTextField::isShowing).toList().get(field).setText(words); return null; });
    }

    private static void dialog(PayloadProcessor rules, String button, Consumer<Container> work) { Screen.inDialog(rules, button, work); }

    /** Add a rule of a kind, its boxes filled in order. */
    private static void add(PayloadProcessor rules, PayloadProcessor.Kind kind, String... boxes) {
        dialog(rules, "Add", d -> {
            Expect.isFalse(Screen.button(d, "OK").isEnabled(), "a kind is to be chosen first");
            Screen.onEdt(() -> { Screen.first(d, JComboBox.class).setSelectedItem(kind); return null; });
            for (int i = 0; i < boxes.length; i++) type(d, i, boxes[i]);
            Screen.press(d, "OK");
        });
    }

    private static List<String> described(PayloadProcessor rules) {
        return Screen.onEdt(() -> {
            JTable t = Screen.first(rules, JTable.class);
            List<String> out = new java.util.ArrayList<>();
            for (int r = 0; r < t.getRowCount(); r++) out.add((Boolean.TRUE.equals(t.getValueAt(r, 0)) ? "" : "(off) ") + t.getValueAt(r, 1));
            return out;
        });
    }

    private static void select(PayloadProcessor rules, int row) { Screen.onEdt(() -> { Screen.first(rules, JTable.class).setRowSelectionInterval(row, row); return null; }); }

    public void run() {
        Harness.suite("intruder configuration");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a rule of every kind is added, opens again as it was, and goes with the configuration", () -> {
            PayloadProcessor rules = Screen.onEdt(PayloadProcessor::new);
            for (PayloadProcessor.Kind k : PayloadProcessor.Kind.values()) {
                switch (k) {
                    case MATCH_REPLACE -> add(rules, k, "a(.)", "b=\u00e4 #$1");
                    case SUFFIX -> add(rules, k, "\u001b2\u001d\u001e\u001b");   // the marks the records are parted by
                    case SUBSTRING, REVERSE_SUBSTRING -> add(rules, k, "1", "40");
                    case PREFIX, SKIP, BASE, COLLABORATOR -> add(rules, k, "<" + k.name().toLowerCase() + ">");
                    default -> add(rules, k);
                }
            }
            List<String> all = described(rules);
            Expect.equal(all.size(), PayloadProcessor.Kind.values().length, "a rule for each: " + all);
            Expect.isTrue(all.containsAll(List.of("Add prefix: <prefix>", "Match [a(.)] replace with [b=\u00e4 #$1]", "Substring: from 1, length 40")), "as they were filled in: " + all);
            for (int i = 0; i < all.size(); i++) {
                select(rules, i);
                dialog(rules, "Edit", d -> Screen.press(d, "OK"));
            }
            Expect.equal(described(rules), all, "opened and left as they were");
            Screen.onEdt(() -> { Screen.first(rules, JTable.class).setValueAt(false, 1, 0); return null; });
            PayloadProcessor other = copy(rules, PayloadProcessor::new);
            Expect.equal(described(other), described(rules), "in another panel, the one that is off too");
            Expect.isTrue(described(other).get(1).startsWith("(off)"), "it is off");
        });

        Harness.test("rules run in their order, which Up and Down change, and a dialog that is cancelled changes nothing", () -> {
            PayloadProcessor rules = Screen.onEdt(PayloadProcessor::new);
            add(rules, PayloadProcessor.Kind.PREFIX, "1");
            add(rules, PayloadProcessor.Kind.PREFIX, "2");
            Expect.equal(rules.process("x"), "21x", "as added");
            select(rules, 1);
            Screen.press(rules, "Up");
            Expect.equal(rules.process("x"), "12x", "the second first");
            Screen.press(rules, "Up");
            Screen.press(rules, "Down");
            Expect.equal(rules.process("x"), "21x", "and back");
            dialog(rules, "Edit", d -> { type(d, 0, "9"); Screen.press(d, "Cancel"); });
            dialog(rules, "Add", d -> Screen.press(d, "Cancel"));
            Expect.equal(rules.process("x"), "21x", "cancelled");
            Screen.press(rules, "Remove");
            Expect.equal(rules.process("x"), "1x", "removed");
        });

        Harness.test("rules that extract from responses go with the configuration, and are run there", () -> {
            OptionsPanel options = Screen.onEdt(OptionsPanel::new);
            // The list of extract rules is the last with an Add button that opens a dialog.
            List<javax.swing.AbstractButton> adds = Screen.onEdt(() -> Screen.all(options, javax.swing.AbstractButton.class).stream().filter(b -> "Add".equals(b.getText())).toList());
            javax.swing.AbstractButton add = Screen.onEdt(() -> {
                for (javax.swing.AbstractButton b : adds) for (Container c = b.getParent(); c != null; c = c.getParent())
                    if (Screen.all(c, JCheckBox.class).stream().anyMatch(x -> x.getText().startsWith("Extract the following"))) {
                        if (Screen.all(c, javax.swing.AbstractButton.class).stream().filter(x -> "Add".equals(x.getText())).count() == 1) return b;
                        break;
                    }
                throw new AssertionError("no Add beside the extract rules");
            });
            Screen.inDialog("Add an extract rule", (Runnable) () -> add.doClick(0), d -> {
                type(d, 0, "id");
                type(d, 1, "user=");
                type(d, 2, ";");
                Screen.press(d, UIManager.getString("OptionPane.okButtonText"));
            });
            List<String> columns = Screen.onEdt(() -> options.responseGrep().columnNames());
            Expect.isTrue(columns.contains("id"), "a column for it: " + columns);
            OptionsPanel other = copy(options, OptionsPanel::new);
            Expect.equal(Screen.onEdt(() -> other.responseGrep().columnNames()), columns, "in another panel");
        });

        Harness.test("the switches that override the project's HTTP settings go with the configuration", () -> {
            osertsuite.core.Settings s = new osertsuite.core.SuiteContext().settings();
            OptionsPanel options = Screen.onEdt(OptionsPanel::new);
            String usual = http(options, s);
            for (int i = 0; i < 2; i++) {
                final int at = i;
                Screen.onEdt(() -> { Screen.all(options, osertsuite.ui.SmallSwitch.class).get(at).getActionMap().get("flip").actionPerformed(null); return null; });
            }
            Screen.press(options, "Default to HTTP/2 if the server supports it");
            Expect.isFalse(http(options, s).equals(usual), "changed: " + http(options, s));
            Expect.equal(http(copy(options, OptionsPanel::new), s), http(options, s), "in another panel");
        });

        Harness.test("the resource pool that is chosen goes with the configuration, and one that is not there changes nothing", () -> {
            ResourcePool slow = new ResourcePool("slow for the test");
            slow.setLimitConcurrent(true);
            slow.setConcurrent(1);
            slow.setDelayOn(true);
            slow.setDelayMs(700);
            ResourcePool.add(slow);
            try {
            Screen.onEdt(() -> null);   // open panels hear of a new pool a little later
            ResourcePoolPanel pools = Screen.onEdt(() -> { ResourcePoolPanel p = new ResourcePoolPanel("attack"); p.select("slow for the test"); return p; });
            ResourcePoolPanel other = copy(pools, () -> new ResourcePoolPanel("attack"));
            Expect.equal(Screen.onEdt(() -> other.selected().name()), "slow for the test", "the pool");
            Map<String, String> state = Screen.onEdt(() -> FormState.capture(pools));
            state.replaceAll((k, v) -> v.replace("slow for the test", "one from elsewhere"));
            Screen.onEdt(() -> { FormState.apply(other, state); return null; });
            Expect.equal(Screen.onEdt(() -> other.selected().name()), "slow for the test", "as it was");
            } finally { ResourcePool.remove(slow); }
        });

        Harness.test("every list of a custom iterator goes with the configuration, not only the one on the screen", () -> {
            CustomIteratorGenerator words = Screen.onEdt(CustomIteratorGenerator::new);
            fill(words, 0, "a\nb", "-");
            fill(words, 2, "1\n2", "!");
            List<String> all = List.of("a-1!", "a-2!", "b-1!", "b-2!");
            Expect.equal(Screen.onEdt(words::generate), all, "as set up");
            CustomIteratorGenerator[] other = new CustomIteratorGenerator[1];
            copy(words.config(), () -> (other[0] = new CustomIteratorGenerator()).config());
            Expect.equal(Screen.onEdt(other[0]::generate), all, "in another");
        });

        Harness.test("a configuration with records this version does not know keeps those it does", () -> {
            PayloadProcessor rules = Screen.onEdt(PayloadProcessor::new);
            add(rules, PayloadProcessor.Kind.PREFIX, "1");
            Map<String, String> state = Screen.onEdt(() -> FormState.capture(rules));
            state.replaceAll((k, v) -> v.startsWith("K") ? v + "\u001eTELEPORT\u001dtrue\u001ePREFIX\u001dtrue\u001ePREFIX\u001dtrue\u001d2\u001d\u001dx\u001d0\u001dtrue" + v.substring(1) : v);
            PayloadProcessor other = Screen.onEdt(PayloadProcessor::new);
            Screen.onEdt(() -> { FormState.apply(other, state); return null; });
            Expect.equal(described(other), List.of("Add prefix: 1", "Add prefix: 1"), "the two that are whole");
        });
    }

    private static String http(OptionsPanel p, osertsuite.core.Settings s) {
        return Screen.onEdt(() -> "keep alive " + p.engineOptions().keepAlive + ", HTTP/2 " + p.prefersHttp2(s));
    }

    private static void fill(CustomIteratorGenerator g, int position, String items, String separator) {
        Screen.onEdt(() -> {
            JPanel p = (JPanel) g.config();
            Screen.first(p, JComboBox.class).setSelectedIndex(position);
            Screen.all(p, JTextArea.class).stream().filter(JTextArea::isEditable).findFirst().orElseThrow().setText(items);
            Screen.all(p, JTextField.class).get(0).setText(separator);
            return null;
        });
    }
}
