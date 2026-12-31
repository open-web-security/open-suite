package osertsuite.extensions;

import osertsuite.core.SuiteContext;
import osertsuite.ui.ToolHost;
import osertsuite.core.ToolModule;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;

/** Small layout faults found in a visual pass: a caption cut short or run into its value, a greyed choice with no reason. */
public final class LayoutNitsTest {

    public void run() {
        Harness.suite("layout nits");

        Harness.test("the Extensions impact caption keeps all its text, and the word and meter keep clear of it", () -> {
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
                    Container strip = caption.getParent();
                    JLabel word = null;
                    for (JLabel l : all(strip, JLabel.class)) if ("None".equals(l.getText())) word = l;
                    Expect.notNull(word, "the word is there");
                    Component meter = strip.getComponent(strip.getComponentCount() - 1);
                    strip.setSize(new Dimension(900, 50));

                    // A short caption leaves the word and the meter where the strip puts them.
                    caption.setText("Total:");
                    strip.doLayout();
                    int wordAt = word.getX(), apart = meter.getX() - word.getX();

                    // The real caption, and one as long as a much wider font would make it.
                    for (String text : new String[] { "Total estimated system impact:", "Total estimated system impact of everything loaded:" }) {
                        caption.setText(text);
                        strip.doLayout();
                        int needs = caption.getPreferredSize().width, textEnd = caption.getX() + needs;
                        Expect.isTrue(caption.getWidth() >= needs, "the caption has room for all its text: " + caption.getWidth() + " for " + needs);
                        Expect.equal(word.getX(), Math.max(wordAt, textEnd + 4), "the word moves on only as far as the caption's text needs");
                        Expect.equal(meter.getX() - word.getX(), apart, "the meter moves with the word");
                    }

                    // A longer word pushes the meter on rather than running under it.
                    word.setText("Medium and more");
                    strip.doLayout();
                    Expect.isTrue(meter.getX() >= word.getX() + word.getPreferredSize().width + 7, "the meter starts after the word");
                });
            } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the Sequencer's token location says why its choices are greyed", () -> {
            try {
                SuiteContext ctx = new SuiteContext();
                osertsuite.sequencer.SequencerTool tool = new osertsuite.sequencer.SequencerTool();
                tool.init(ctx);
                java.util.Map<String, JRadioButton> choice = new java.util.HashMap<>();
                SwingUtilities.invokeAndWait(() -> {
                    for (ToolModule.Tab t : tool.tabs())
                        for (JRadioButton r : all(t.component(), JRadioButton.class)) choice.put(r.getText(), r);
                    for (String n : new String[] { "Cookie:", "Form field:", "Custom location:" }) {
                        JRadioButton r = choice.get(n);
                        Expect.notNull(r, n + " was found");
                        Expect.isFalse(r.isEnabled(), n + " is greyed with no request chosen");
                        Expect.equal(r.getToolTipText(), "Choose a request above first", n + " says why");
                    }
                });

                // A request sent before it had a response: there is nothing to find a cookie or a form field in.
                osertsuite.core.HttpService svc = new osertsuite.core.HttpService("app.test", 80, false);
                osertsuite.core.HttpMessage req = new osertsuite.core.HttpMessage(
                        "GET / HTTP/1.1\r\nHost: app.test\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                ctx.sendTo("sequencer", svc, req, null, "test");
                SwingUtilities.invokeAndWait(() -> { });
                SwingUtilities.invokeAndWait(() -> {
                    Expect.equal(choice.get("Cookie:").getToolTipText(), "The request has no response", "no response: Cookie says so");
                    Expect.equal(choice.get("Form field:").getToolTipText(), "The request has no response", "no response: Form field says so");
                    Expect.isTrue(choice.get("Custom location:").isEnabled(), "a chosen request offers the custom location");
                    Expect.equal(choice.get("Custom location:").getToolTipText(), null, "which then needs no reason");
                });

                // A response that sets a cookie and has no form field.
                osertsuite.core.HttpMessage resp = new osertsuite.core.HttpMessage(
                        "HTTP/1.1 200 OK\r\nSet-Cookie: session=abc; Path=/\r\nContent-Length: 2\r\n\r\nhi".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                ctx.sendTo("sequencer", svc, req, resp, "test");
                SwingUtilities.invokeAndWait(() -> { });
                SwingUtilities.invokeAndWait(() -> {
                    Expect.isTrue(choice.get("Cookie:").isEnabled(), "a response that sets a cookie offers Cookie");
                    Expect.equal(choice.get("Cookie:").getToolTipText(), null, "with no reason given");
                    Expect.isFalse(choice.get("Form field:").isEnabled(), "a response with no form field leaves Form field greyed");
                    Expect.equal(choice.get("Form field:").getToolTipText(), "The response has no form field", "and says why");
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
