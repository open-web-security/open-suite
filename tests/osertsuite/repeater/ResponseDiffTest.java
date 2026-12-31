package osertsuite.repeater;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.MessageEditor;

import javax.swing.*;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/** The Diff view of a Repeater response: which response it compares with, what it shows, and the editor hook that carries it. */
public final class ResponseDiffTest {

    private static HttpMessage response(String body) {
        return new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n" + body));
    }

    private static HttpMessage gzipped(String body) {
        try {
            ByteArrayOutputStream zipped = new ByteArrayOutputStream();
            try (GZIPOutputStream z = new GZIPOutputStream(zipped)) { z.write(Bytes.bytes(body)); }
            return new HttpMessage(Bytes.concat(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\n\r\n"), zipped.toByteArray()));
        } catch (java.io.IOException e) { throw new AssertionError(e); }
    }

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new AssertionError(e); }
    }

    private static <T> List<T> find(java.awt.Container root, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (java.awt.Component c : root.getComponents()) {
            if (type.isInstance(c)) out.add(type.cast(c));
            if (c instanceof java.awt.Container k) out.addAll(find(k, type));
        }
        return out;
    }

    public void run() {
        Harness.suite("repeater response diff");

        Harness.test("the baseline is the nearest earlier response, or the first, and a failed send is skipped", () -> {
            List<HttpMessage> h = new ArrayList<>(Arrays.asList(response("a"), null, response("b"), response("c")));
            Expect.equal(ResponseDiff.baselineOf(h, 3, ResponseDiff.Against.PREVIOUS), 2, "previous");
            Expect.equal(ResponseDiff.baselineOf(h, 2, ResponseDiff.Against.PREVIOUS), 0, "previous skips the failed one");
            Expect.equal(ResponseDiff.baselineOf(h, 3, ResponseDiff.Against.FIRST), 0, "first");
            Expect.equal(ResponseDiff.baselineOf(h, 0, ResponseDiff.Against.PREVIOUS), -1, "nothing before the first");
            Expect.equal(ResponseDiff.baselineOf(h, 0, ResponseDiff.Against.FIRST), -1, "the first is not compared with itself");
        });

        Harness.test("a compressed body is compared as the text it holds", () -> {
            Expect.isTrue(Bytes.str(ResponseDiff.plain(gzipped("hello"))).endsWith("\r\n\r\nhello"), "unpacked");
            Expect.isTrue(Arrays.equals(ResponseDiff.plain(response("x")), response("x").raw()), "a plain one is as it came");
        });

        Harness.test("the view shows what changed, counts it, steps through it, and says when there is nothing to compare", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            onEdt(() -> {
                ResponseDiff d = new ResponseDiff();
                d.setResponses(List.of(response("one two three")), 0);
                d.refresh();
                Expect.isTrue(d.noteText().startsWith("No earlier response"), d.noteText());
                d.setResponses(List.of(response("one two three"), response("one TWO three"), response("one TWO three")), 1);
                d.refresh();
                Expect.equal(d.countText(), "1 difference", "one word changed");
                Expect.isTrue(d.shownText().contains("two") && d.shownText().contains("TWO"), "both sides are shown: " + d.shownText());
                d.stepForTest(1);
                Expect.equal(d.countText(), "1 of 1 difference", "stepping says where it is");
                d.setResponses(List.of(response("one two three"), response("one TWO three"), response("one TWO three")), 2);
                d.refresh();
                Expect.equal(d.countText(), "0 differences (identical)", "identical to the previous");
                d.against(ResponseDiff.Against.FIRST);
                Expect.equal(d.countText(), "1 difference", "but not to the first");
                d.setResponses(java.util.Arrays.asList(response("a"), null), 1);
                d.refresh();
                Expect.equal(d.noteText(), "No response was received for this request.", "a failed send");
            });
        });

        Harness.test("the Diff mark in the response toolbar shows the view in place of the others, and is not offered for a headerless message", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            onEdt(() -> {
                int[] shown = {0};
                MessageEditor ed = new MessageEditor(null, MessageEditor.RESPONSE, false);
                JPanel view = new JPanel();
                ed.setExtraView("Diff", view, () -> shown[0]++);
                JToggleButton toggle = null;
                for (JToggleButton t : find(ed, JToggleButton.class)) if ("Show what changed from the previous response".equals(t.getToolTipText())) toggle = t;
                Expect.notNull(toggle, "a Diff mark among the response view tools");
                JTabbedPane views = find(ed, JTabbedPane.class).get(0);
                Expect.equal(views.indexOfTab("Diff"), -1, "not one of the view tabs");
                toggle.doClick();
                Expect.equal(shown[0], 1, "told when it is turned on");
                Expect.isTrue(ed.extraShowing() && view.isVisible() && !views.getParent().isVisible(), "shown in place of the views");
                toggle.doClick();
                Expect.isTrue(!ed.extraShowing() && views.getParent().isVisible(), "off again, the views are back");
                ed.setExtraView("Diff", view, () -> shown[0]++);
                ed.showExtra(true);
                Expect.equal(shown[0], 2, "still works after it was set again");
                ed.setHeaderless();
                Expect.isFalse(ed.extraShowing(), "a headerless message turns it off");
                for (JToggleButton t : find(ed, JToggleButton.class)) if ("Show what changed from the previous response".equals(t.getToolTipText())) Expect.isFalse(t.isVisible(), "and hides the toggle");
            });
        });

        Harness.test("the view and the toggle paint", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            onEdt(() -> {
                MessageEditor ed = new MessageEditor(null, MessageEditor.RESPONSE, false);
                ResponseDiff d = new ResponseDiff();
                ed.setExtraView("Diff", d, d::refresh);
                d.setResponses(List.of(response("one two"), response("one three")), 1);
                ed.showExtra(true);
                ed.setSize(700, 400);
                ed.doLayout();
                for (java.awt.Component c : find(ed, java.awt.Component.class)) if (c instanceof java.awt.Container k) k.doLayout();
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(700, 400, java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = img.createGraphics();
                try { ed.paint(g); } finally { g.dispose(); }
                Expect.equal(d.countText(), "1 difference", "compared once shown");
            });
        });
    }
}
