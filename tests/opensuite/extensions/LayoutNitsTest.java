package opensuite.extensions;

import opensuite.core.SuiteContext;
import opensuite.ui.ToolHost;
import opensuite.core.ToolModule;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;

/** Small layout faults found in a visual pass: a caption run into its value, a header cut short, a greyed choice with no reason. */
public final class LayoutNitsTest {

    public void run() {
        Harness.suite("layout nits");

        Harness.test("the Extensions impact caption and its word keep apart, and the Auto-reload header is whole", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                ToolHost host = new ToolHost() {
                    @Override public void toolAdded(ToolModule m) { }
                    @Override public void toolRemoved(ToolModule m) { }
                };
                InstalledPanel[] panel = new InstalledPanel[1];
                SwingUtilities.invokeAndWait(() -> panel[0] = new InstalledPanel(new ExtensionLoader(ctx, host, null)));
                SwingUtilities.invokeAndWait(() -> {
                    JLabel caption = null;
                    for (JLabel l : all(panel[0], JLabel.class)) if ("Total estimated system impact:".equals(l.getText())) caption = l;
                    Expect.notNull(caption, "the caption is there");
                    // A font wider than the strip was drawn for: the text goes past where the word was put.
                    caption.setText("Total estimated system impact of everything loaded:");
                    Container strip = caption.getParent();
                    strip.setSize(new Dimension(900, 50));
                    strip.doLayout();
                    JLabel word = null;
                    for (JLabel l : all(strip, JLabel.class)) if ("None".equals(l.getText())) word = l;
                    Expect.notNull(word, "the word is there");
                    int textEnd = caption.getX() + caption.getPreferredSize().width;
                    Expect.isTrue(word.getX() >= textEnd + 4, "the word starts at " + word.getX() + ", the caption's text ends at " + textEnd);

                    JTable table = all(panel[0], JTable.class).get(0);
                    java.awt.FontMetrics fm = table.getTableHeader().getFontMetrics(table.getTableHeader().getFont());
                    int column = table.getColumnModel().getColumn(4).getPreferredWidth();
                    Expect.isTrue(column >= fm.stringWidth("Auto-reload") + 10, "Auto-reload is " + column + " wide, its title needs " + fm.stringWidth("Auto-reload"));
                });
            } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the Sequencer's token location says why its choices are greyed", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                opensuite.sequencer.SequencerTool tool = new opensuite.sequencer.SequencerTool();
                tool.init(ctx);
                SwingUtilities.invokeAndWait(() -> {
                    int seen = 0;
                    for (ToolModule.Tab t : tool.tabs())
                        for (JRadioButton r : all(t.component(), JRadioButton.class)) {
                            if (!r.getText().equals("Cookie:") && !r.getText().equals("Form field:") && !r.getText().equals("Custom location:")) continue;
                            seen++;
                            Expect.isFalse(r.isEnabled(), r.getText() + " is greyed with no request chosen");
                            Expect.equal(r.getToolTipText(), "Choose a request above first", r.getText() + " says why");
                        }
                    Expect.equal(seen, 3, "the three choices were found");
                });
            } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static <T> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container kc) out.addAll(all(kc, type));
        }
        return out;
    }
}
