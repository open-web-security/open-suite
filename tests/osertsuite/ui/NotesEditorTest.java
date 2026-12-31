package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import javax.swing.text.AttributeSet;
import javax.swing.text.Element;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** Notes that format as they are typed: Markdown in and out, the marks typed, the toolbar, plain text, links and the window of its own. */
public final class NotesEditorTest {

    private static void edt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    /** Type as a person does, one character at a time, letting the event thread catch up after each. */
    private static void type(NotesEditor n, String s) {
        for (char c : s.toCharArray()) edt(() -> {
            // Only when the caret is not already there: moving it takes the style of the letter before it, as a click does.
            int end = n.formatted.getDocument().getLength();
            if (n.formatted.getCaretPosition() != end) n.formatted.setCaretPosition(end);
            n.formatted.replaceSelection(String.valueOf(c));
        });
        edt(() -> { });
    }

    private static int blockAt(NotesEditor n, int paragraph) {
        Element root = n.formatted.getStyledDocument().getDefaultRootElement();
        return NotesEditor.blockOf(root.getElement(paragraph));
    }

    private static AttributeSet charAt(NotesEditor n, String word) {
        StyledDocument d = n.formatted.getStyledDocument();
        try {
            int at = d.getText(0, d.getLength()).indexOf(word);
            return d.getCharacterElement(at).getAttributes();
        } catch (javax.swing.text.BadLocationException e) { throw new RuntimeException(e); }
    }

    private static String shown(NotesEditor n) {
        try { return n.formatted.getDocument().getText(0, n.formatted.getDocument().getLength()); }
        catch (javax.swing.text.BadLocationException e) { throw new RuntimeException(e); }
    }

    private static <T extends Component> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container cc) out.addAll(all(cc, type));
        }
        return out;
    }

    private static boolean paints(JComponent c, int w, int h) {
        c.setSize(w, h);
        layout(c);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.paint(g);
        g.dispose();
        int first = img.getRGB(0, 0);
        for (int y = 0; y < h; y += 2) for (int x = 0; x < w; x += 2) if (img.getRGB(x, y) != first) return true;
        return false;
    }

    private static void layout(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container cc) layout(cc);
    }

    public void run() {
        Harness.suite("notes editor");

        Harness.test("Markdown is read into styled text and written back the same", () -> edt(() -> {
            String md = "# Plan\nplain **bold** and *italic* and ~~gone~~ end\n- one\n- two\n1. first\n2. second\n## Sub\n[site](https://a.test/x) after";
            NotesEditor n = new NotesEditor(null);
            n.setMarkdown(md);
            Expect.equal(n.markdown(), md, "the same Markdown back");
            Expect.equal(shown(n), "Plan\nplain bold and italic and gone end\none\ntwo\nfirst\nsecond\nSub\nsite after", "the marks are not shown");
            Expect.equal(blockAt(n, 0), 1, "a heading");
            Expect.equal(blockAt(n, 2), NotesEditor.BULLET, "a bulleted line");
            Expect.equal(blockAt(n, 4), NotesEditor.NUMBER, "a numbered line");
            Expect.equal(blockAt(n, 6), 2, "a second-level heading");
            Expect.isTrue(StyleConstants.isBold(charAt(n, "bold")), "bold");
            Expect.isTrue(StyleConstants.isItalic(charAt(n, "italic")), "italic");
            Expect.isTrue(StyleConstants.isStrikeThrough(charAt(n, "gone")), "struck through");
            Expect.equal(charAt(n, "site").getAttribute(NotesEditor.LINK), "https://a.test/x", "a link keeps its address");
            Expect.isTrue(StyleConstants.getFontSize(charAt(n, "Plan")) > StyleConstants.getFontSize(charAt(n, "plain")), "a heading is larger");
        }));

        Harness.test("what a note holds is only ever text: markup and marks that are not ours stay as they were typed", () -> edt(() -> {
            NotesEditor n = new NotesEditor(null);
            String md = "<script>alert(1)</script> <img src=http://x.test/p.png> \\*not italic\\* a \\* b user_id";
            n.setMarkdown(md);
            Expect.equal(shown(n), "<script>alert(1)</script> <img src=http://x.test/p.png> *not italic* a * b user_id", "shown as typed");
            Expect.equal(n.markdown(), md, "and kept so");
            n.setMarkdown("1\\. not a list\n\\- nor this\n\\# nor this");
            Expect.equal(blockAt(n, 0), NotesEditor.NORMAL, "a number-like line stays text");
            Expect.equal(shown(n), "1. not a list\n- nor this\n# nor this", "shown without the backslashes");
            Expect.equal(n.markdown(), "1\\. not a list\n\\- nor this\n\\# nor this", "written back with them");
        }));

        Harness.test("typing a line's mark makes a heading or a list, and a closing mark makes bold, italic or struck text", () -> {
            List<String> told = new ArrayList<>();
            NotesEditor[] n = new NotesEditor[1];
            edt(() -> n[0] = new NotesEditor(told::add));
            type(n[0], "# Plan\n");
            edt(() -> Expect.equal(blockAt(n[0], 0), 1, "\"# \" made a heading"));
            edt(() -> Expect.equal(blockAt(n[0], 1), NotesEditor.NORMAL, "the line after a heading is ordinary"));
            type(n[0], "some **bold** and *it* and ~~gone~~ ok\n");
            edt(() -> {
                Expect.isTrue(StyleConstants.isBold(charAt(n[0], "bold")), "bold once closed");
                Expect.isTrue(StyleConstants.isItalic(charAt(n[0], "it ")), "italic once closed");
                Expect.isTrue(StyleConstants.isStrikeThrough(charAt(n[0], "gone")), "struck once closed");
                Expect.isFalse(StyleConstants.isBold(charAt(n[0], " ok")), "what follows is ordinary again");
            });
            type(n[0], "- one\ntwo\n\nafter");
            edt(() -> {
                Expect.equal(blockAt(n[0], 2), NotesEditor.BULLET, "\"- \" made a list");
                Expect.equal(blockAt(n[0], 3), NotesEditor.BULLET, "the list goes on after a line end");
                Expect.equal(blockAt(n[0], 4), NotesEditor.NORMAL, "an empty list line ends the list");
                Expect.equal(n[0].markdown(), "# Plan\nsome **bold** and *it* and ~~gone~~ ok\n- one\n- two\nafter", "kept as Markdown");
                Expect.equal(told.get(told.size() - 1), n[0].markdown(), "the owner of the note is told each edit");
            });
            type(n[0], "\n1. a\nb");
            edt(() -> Expect.isTrue(n[0].markdown().endsWith("\n1. a\n2. b"), "a numbered list counts on: " + n[0].markdown()));
        });

        Harness.test("the toolbar formats the selection, sets a line's style and its list, and shows where the caret is", () -> edt(() -> {
            NotesEditor n = new NotesEditor(null);
            n.setMarkdown("alpha beta\ngamma");
            n.formatted.select(6, 10);
            n.bold.doClick();
            Expect.isTrue(StyleConstants.isBold(charAt(n, "beta")), "Bold on the selection");
            n.formatted.select(0, 5);
            n.italic.doClick();
            n.formatted.select(0, 5);
            n.strike.doClick();
            Expect.equal(n.markdown(), "*~~alpha~~* **beta**\ngamma", "both marks written");
            n.formatted.setCaretPosition(12);
            n.bullets.doClick();
            Expect.equal(blockAt(n, 1), NotesEditor.BULLET, "Bulleted list on the caret's line");
            n.bullets.doClick();
            Expect.equal(blockAt(n, 1), NotesEditor.NORMAL, "pressed again, an ordinary line");
            n.numbers.doClick();
            Expect.equal(blockAt(n, 1), NotesEditor.NUMBER, "Numbered list");
            n.formatted.setCaretPosition(2);
            n.style.setSelectedIndex(3);
            Expect.equal(blockAt(n, 0), 3, "Heading 3 from the style list");
            Expect.equal(String.join("|", NotesEditor.STYLES), "Normal text|Heading 1|Heading 2|Heading 3|Heading 4|Heading 5|Heading 6", "the styles offered");
            for (JComponent c : new JComponent[] { n.plainToggle, n.bold, n.italic, n.strike, n.bullets, n.numbers, n.link, n.openWindow })
                Expect.isTrue(c.getToolTipText() != null && !c.getToolTipText().isBlank(), "a tooltip on each mark");
            Expect.equal(n.plainToggle.getToolTipText(), "Edit as plain text", "the plain text mark");
            Expect.equal(n.openWindow.getToolTipText(), "Open in new window", "the window mark");
        }));

        Harness.test("Edit as plain text shows the Markdown to edit, greys the formatting marks, and is read back when left", () -> {
            List<String> told = new ArrayList<>();
            NotesEditor[] n = new NotesEditor[1];
            edt(() -> {
                n[0] = new NotesEditor(told::add);
                n[0].setMarkdown("# Plan\n- one");
                n[0].plainToggle.doClick();
                Expect.equal(n[0].plain.getText(), "# Plan\n- one", "the Markdown itself");
                Expect.isFalse(n[0].bold.isEnabled() || n[0].bullets.isEnabled() || n[0].link.isEnabled(), "formatting marks greyed");
                Expect.isTrue(n[0].openWindow.isEnabled(), "the window mark stays");
                n[0].plain.setText("# Plan\n- one\n- two **b**");
            });
            edt(() -> {
                Expect.equal(told.get(told.size() - 1), "# Plan\n- one\n- two **b**", "an edit of the plain text is told");
                Expect.equal(n[0].markdown(), "# Plan\n- one\n- two **b**", "and is the note");
                n[0].plainToggle.doClick();
                Expect.equal(blockAt(n[0], 2), NotesEditor.BULLET, "read back into styled text");
                Expect.isTrue(StyleConstants.isBold(charAt(n[0], "b")) || n[0].markdown().endsWith("**b**"), "with its marks");
                Expect.isTrue(n[0].bold.isEnabled(), "the marks are back");
            });
        });

        Harness.test("Insert link puts a link where the selection was; without an address nothing changes", () -> edt(() -> {
            NotesEditor n = new NotesEditor(null);
            n.setMarkdown("see here please");
            n.formatted.select(4, 8);
            n.insertLink("the site", "https://a.test/p?x=1");
            Expect.equal(n.markdown(), "see [the site](https://a.test/p?x=1) please", "written as a link");
            n.formatted.select(0, 3);
            n.insertLink("x", "not an address with spaces");
            n.insertLink("x", "");
            Expect.equal(n.markdown(), "see [the site](https://a.test/p?x=1) please", "unchanged");
        }));

        Harness.test("a note with lists and headings paints, and a very long one is kept as plain text", () -> edt(() -> {
            NotesEditor n = new NotesEditor(null);
            n.setMarkdown("# Title\n- a\n- b\n1. c\n2. d\ntext");
            Expect.isTrue(paints(n, 360, 300), "it paints");
            String huge = "x".repeat(NotesEditor.MOST_CHARS + 10);
            n.setMarkdown(huge);
            Expect.equal(n.markdown().length(), huge.length(), "kept whole");
        }));

        Harness.test("the Notes panel beside a message editor is this editor, made when the panel is first opened", () -> edt(() -> {
            // The side strip with Inspector and Notes is the response editor's: it stands at the right of a request and response pair.
            MessageEditor ed = new MessageEditor(new osertsuite.core.SuiteContext(), MessageEditor.RESPONSE, false);
            Expect.isTrue(all(ed, NotesEditor.class).isEmpty(), "not made before it is opened");
            VerticalTab notes = null;
            for (VerticalTab v : all(ed, VerticalTab.class)) if ("Notes".equals(v.getText())) notes = v;
            Expect.isTrue(notes != null, "the editor has its Notes tab");
            notes.doClick();
            Expect.equal(all(ed, NotesEditor.class).size(), 1, "opened, the panel holds the notes editor");
        }));

        Harness.test("Open in new window moves the notes into a window of their own, and Re-attach brings them back", () -> {
            NotesEditor[] n = new NotesEditor[1];
            JFrame[] f = new JFrame[1];
            edt(() -> {
                f[0] = new JFrame();
                n[0] = new NotesEditor(null);
                n[0].setMarkdown("kept");
                f[0].add(n[0]);
                f[0].setSize(400, 300);
                n[0].openWindow.doClick();
                Expect.isTrue(n[0].poppedOut(), "in a window of its own");
                Expect.equal(n[0].openWindow.getToolTipText(), "Dock back", "its mark now docks it back");
                Expect.equal(n[0].markdown(), "kept", "the same note");
            });
            edt(() -> {
                n[0].dockBack();
                Expect.isFalse(n[0].poppedOut(), "back in its place");
                Expect.equal(n[0].openWindow.getToolTipText(), "Open in new window", "and its mark too");
                f[0].dispose();
            });
        });
    }
}
