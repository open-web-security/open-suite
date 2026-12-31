package osertsuite.ui;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.awt.Font;

/** The message editor font: how a saved font is read, and the editors showing their text in it as the setting changes. */
public final class EditorFontTest {

    private static final Font FALLBACK = new Font(Font.MONOSPACED, Font.PLAIN, 12);

    public void run() {
        Harness.suite("message editor font");

        Harness.test("a saved font is a family and a size in points, and anything else is the usual font", () -> {
            Font f = EditorFont.parse("DejaVu Sans Mono 15pt", FALLBACK);
            Expect.equal(f.getFamily().isEmpty() ? "" : "ok", "ok", "a font");
            Expect.equal(f.getSize(), 15, "its size");
            Expect.equal(EditorFont.parse("  Courier New   9pt ", FALLBACK).getSize(), 9, "spacing about it");
            for (String bad : new String[]{null, "", "Monospaced", "Monospaced pt", "12pt", "Monospaced 12", "Monospaced -3pt", "Monospaced 1.5pt", "Monospaced xpt", "Monospaced 12pt extra"})
                Expect.isTrue(EditorFont.parse(bad, FALLBACK) == FALLBACK, "the usual font for: " + bad);
        });

        Harness.test("a size outside the range is brought into it, and a family is kept with its spaces", () -> {
            Expect.equal(EditorFont.parse("Monospaced 2pt", FALLBACK).getSize(), EditorFont.MIN_SIZE, "too small");
            Expect.equal(EditorFont.parse("Monospaced 900pt", FALLBACK).getSize(), EditorFont.MAX_SIZE, "too large");
            Expect.equal(EditorFont.parse("Monospaced 9999pt", FALLBACK).getSize(), EditorFont.MAX_SIZE, "four digits");
            Expect.equal(EditorFont.parse("Monospaced 99999pt", FALLBACK) == FALLBACK ? "usual" : "font", "usual", "five digits are not a size");
            Expect.equal(EditorFont.format("Liberation Mono", 14), "Liberation Mono 14pt", "written as it is read");
            Expect.equal(EditorFont.format("X", 1), "X 6pt", "and brought into the range when written");
            Expect.equal(EditorFont.parse(EditorFont.format("Some Family Name", 11), FALLBACK).getSize(), 11, "a round trip");
            Expect.equal(EditorFont.parse("A".repeat(300) + " 12pt", FALLBACK) == FALLBACK ? "usual" : "font", "usual", "a family too long to be one");
        });

        Harness.test("the editors show their text in the setting's font, follow it when it changes, and go back to the usual one when it is cleared", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                ctx.settings().set(EditorFont.KEY, "Monospaced 20pt");
                MessageEditor editor = new MessageEditor(ctx, MessageEditor.REQUEST, true);
                Expect.equal(editor.textFont().getSize(), 20, "the font it is made with");
                for (LineGutter g : gutters(editor)) Expect.equal(g.getFont().getSize(), 20, "and its line numbers are in it from the start");
                ctx.settings().set(EditorFont.KEY, "Monospaced 8pt");
                javax.swing.SwingUtilities.invokeAndWait(() -> { });
                // An editor that is not shown does not follow: it is told when it is shown, and takes the setting then.
                javax.swing.JFrame frame = new javax.swing.JFrame();
                try {
                    frame.add(editor);
                    javax.swing.SwingUtilities.invokeAndWait(() -> frame.pack());
                    Expect.equal(editor.textFont().getSize(), 8, "taken when shown");
                    ctx.settings().set(EditorFont.KEY, "Monospaced 13pt");
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.equal(editor.textFont().getSize(), 13, "followed while shown");
                    for (LineGutter g : gutters(editor)) Expect.equal(g.getFont().getSize(), 13, "and so are its line numbers");
                    ctx.settings().remove(EditorFont.KEY);
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.equal(editor.textFont().getSize(), Ui.MONO.getSize(), "the usual size once cleared");
                    frame.remove(editor);
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    ctx.settings().set(EditorFont.KEY, "Monospaced 30pt");
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.equal(editor.textFont().getSize(), Ui.MONO.getSize(), "a removed editor is no longer told");
                } finally { frame.dispose(); }
            } catch (Exception x) { throw new RuntimeException(x); }
            finally {
                ctx.settings().remove(EditorFont.KEY);   // the test settings are one store for the whole run: nothing is left for the next test
                ctx.scanChecks().close();
            }
        });
    }

    /** The line number gutters of an editor: one beside Pretty and one beside Raw. */
    private static java.util.List<LineGutter> gutters(java.awt.Container c) {
        java.util.List<LineGutter> out = new java.util.ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof LineGutter g) out.add(g);
            if (k instanceof java.awt.Container kc) out.addAll(gutters(kc));
        }
        return out;
    }
}
