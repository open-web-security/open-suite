package osertsuite.proxy;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.Unbuilt;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** The match and replace rule window: its fields, the tester inside it, and what it gives back, built, painted and pressed. */
public final class RuleWindowTest {

    private static <T> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container cc) out.addAll(all(cc, type));
        }
        return out;
    }

    private static void layout(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container cc) layout(cc);
    }

    private static boolean paints(JComponent c, int w, int h) {
        c.setSize(w, h);
        layout(c);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        c.paint(g);
        g.dispose();
        for (int y = 0; y < h; y += 3) for (int x = 0; x < w; x += 3) if (img.getRGB(x, y) != Color.WHITE.getRGB()) return true;
        return false;
    }

    private static int index(String type) {
        for (int i = 0; i < MatchReplaceRule.TYPES.length; i++) if (MatchReplaceRule.TYPES[i].equals(type)) return i;
        throw new AssertionError("no type " + type);
    }

    private static void edt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("match and replace rule window");

        Harness.test("an HTTP rule's window has its fields above a tester, and Script mode is greyed as not built", () -> edt(() -> {
            RuleWindow w = new RuleWindow(null, false);
            Expect.isTrue(paints(w.panel, 880, 520), "it paints");
            Expect.equal(w.originalTitle.getText(), "Original request", "the sample's heading");
            Expect.equal(w.modifiedTitle.getText(), "Auto-modified request", "the result's heading");
            Expect.isTrue(w.original.getText().startsWith("GET "), "a request to try the rule on");
            Expect.equal(w.modified.getText(), "", "nothing tried yet");
            JToggleButton script = null;
            for (JToggleButton b : all(w.panel, JToggleButton.class)) if ("Script mode".equals(b.getText())) script = b;
            Expect.isTrue(script != null && !script.isEnabled() && script.getToolTipText().contains(Unbuilt.PROXY_MR_SCRIPT.code()),
                    "Script mode is there, greyed, with its roadmap code");
            Expect.isTrue(w.match.getClientProperty("JTextField.placeholderText") != null, "Match says what to type while empty");
        }));

        Harness.test("Test shows what the proxy's own code makes of the sample, and the reset mark puts the sample back", () -> edt(() -> {
            RuleWindow w = new RuleWindow(null, false);
            w.type.setSelectedIndex(index(MatchReplaceRule.REQ_HEADER));
            w.match.setText("^User-Agent.*$");
            w.replace.setText("User-Agent: tried");
            w.regex.setSelected(true);
            w.testNow();
            Expect.isTrue(w.modified.getText().contains("User-Agent: tried\n"), "the header replaced: " + w.modified.getText());
            Expect.isFalse(w.original.getText().contains("tried"), "the sample itself is left as it was");
            w.original.setText("GET / HTTP/1.1\nHost: x\nUser-Agent: mine\n\n");
            w.testNow();
            Expect.equal(w.modified.getText(), "GET / HTTP/1.1\nHost: x\nUser-Agent: tried\n\n", "a sample typed over is used");
            w.reset.doClick();
            Expect.isTrue(w.original.getText().startsWith("GET /search"), "the reset mark brings the sample back");
            Expect.equal(w.modified.getText(), "", "and clears the result");
        }));

        Harness.test("a header added by a rule with an empty Match stands on its own line in the tester", () -> edt(() -> {
            RuleWindow w = new RuleWindow(null, false);
            w.type.setSelectedIndex(index(MatchReplaceRule.REQ_HEADER));
            w.match.setText("");
            w.replace.setText("Origin: o.test");
            w.original.setText("GET / HTTP/1.1\nHost: x\n\n");
            w.testNow();
            Expect.equal(w.modified.getText(), "GET / HTTP/1.1\nHost: x\nOrigin: o.test\n\n", "after the last header");
        }));

        Harness.test("a response rule's window names responses and starts with a response to try", () -> edt(() -> {
            RuleWindow w = new RuleWindow(null, false);
            w.type.setSelectedIndex(index(MatchReplaceRule.RESP_BODY));
            Expect.equal(w.originalTitle.getText(), "Original response", "heading");
            Expect.equal(w.modifiedTitle.getText(), "Auto-modified response", "heading");
            Expect.isTrue(w.original.getText().startsWith("HTTP/"), "a response sample");
            w.match.setText("Hello");
            w.replace.setText("Bye");
            w.regex.setSelected(false);
            w.testNow();
            Expect.isTrue(w.modified.getText().contains("Bye world"), "the body changed: " + w.modified.getText());
            w.type.setSelectedIndex(index(MatchReplaceRule.REQ_BODY));
            Expect.isTrue(w.original.getText().startsWith("GET "), "back to a request sample for a request rule");
        }));

        Harness.test("an edited rule keeps its name and switch, and gives back what the fields hold", () -> edt(() -> {
            MatchReplaceRule from = new MatchReplaceRule(false, MatchReplaceRule.RESP_HEADER, "^Server.*$", "", "hide the server");
            from.name = "kept";
            from.literal = false;
            RuleWindow w = new RuleWindow(from, false);
            Expect.equal(w.type.getSelectedIndex(), index(MatchReplaceRule.RESP_HEADER), "its type");
            w.comment.setText("changed");
            MatchReplaceRule r = w.typed();
            Expect.equal(r.name, "kept", "name kept");
            Expect.isFalse(r.enabled, "still switched off");
            Expect.equal(r.comment, "changed", "the comment as typed");
            Expect.isFalse(r.literal, "regex as ticked");
        }));

        Harness.test("a WebSocket rule's window has its fields only", () -> edt(() -> {
            RuleWindow w = new RuleWindow(null, true);
            Expect.isTrue(w.original == null && w.test == null, "no tester");
            Expect.isTrue(paints(w.panel, 420, 200), "it paints");
        }));
    }
}
