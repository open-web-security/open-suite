package opensuite.organizer;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;

/** The Organizer's notes box: typing is saved as typed, and Preview shows the same text as Markdown. */
public final class NotesPreviewTest {

    private static void ui(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("organizer notes preview");

        Harness.test("typing reports the text as typed, and the preview is off at first", () -> {
            List<String> seen = new ArrayList<>();
            boolean[] on = new boolean[1];
            ui(() -> {
                NotesPane p = new NotesPane(seen::add);
                p.setText("x");
                p.area().setText("# hi **there**");
                on[0] = p.previewing();
            });
            Expect.isTrue(!on[0], "editing first");
            Expect.equal(seen.get(seen.size() - 1), "# hi **there**", "the raw text is what is saved");
        });

        Harness.test("Preview shows the rendered text, and switching back leaves the text untouched", () -> {
            String[] html = new String[2];
            String[] raw = new String[1];
            ui(() -> {
                NotesPane p = new NotesPane(s -> { });
                p.setText("# Plan\n- one\n- two");
                p.setPreview(true);
                html[0] = p.renderedHtml();
                p.setPreview(false);
                raw[0] = p.text();
                html[1] = "";
            });
            Expect.isTrue(html[0].contains("Plan") && html[0].toLowerCase().contains("<li>") , html[0]);
            Expect.equal(raw[0], "# Plan\n- one\n- two", "text unchanged");
        });

        Harness.test("while previewing, choosing another item shows that item's notes", () -> {
            String[] html = new String[1];
            ui(() -> {
                NotesPane p = new NotesPane(s -> { });
                p.setText("first");
                p.setPreview(true);
                p.setText("**second**");
                html[0] = p.renderedHtml();
            });
            Expect.isTrue(html[0].contains("second") && !html[0].contains("first"), html[0]);
        });

        Harness.test("the preview cannot be typed into, and a note's markup never runs", () -> {
            boolean[] editable = new boolean[1];
            String[] html = new String[1];
            ui(() -> {
                NotesPane p = new NotesPane(s -> { });
                p.setText("<script>x</script><img src=http://a.test/p.png>");
                p.setPreview(true);
                editable[0] = p.previewEditable();
                html[0] = p.renderedHtml();
            });
            Expect.isTrue(!editable[0], "read-only");
            Expect.isTrue(!html[0].contains("<script") && !html[0].contains("<img"), html[0]);
        });

        Harness.test("the preview has no link target to follow", () -> {
            boolean[] follows = new boolean[1];
            ui(() -> follows[0] = new NotesPane(s -> { }).followsLinks());
            Expect.isTrue(!follows[0], "a note's link is shown, not opened");
        });
    }
}
