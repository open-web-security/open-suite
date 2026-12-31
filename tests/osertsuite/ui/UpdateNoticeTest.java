package osertsuite.ui;

import osertsuite.core.ReleaseCheck;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JCheckBox;
import java.awt.Component;
import java.awt.Container;

/** What the user is told about a newer release, and the switch for the check at start. */
public final class UpdateNoticeTest {

    private static JCheckBox tick(Container in, String text) {
        for (Component c : in.getComponents()) {
            if (c instanceof JCheckBox b && text.equals(b.getText())) return b;
            if (c instanceof Container inner) { JCheckBox b = tick(inner, text); if (b != null) return b; }
        }
        return null;
    }

    private static void collect(Component c, java.util.List<javax.swing.JButton> buttons, java.util.List<String> texts) {
        if (c instanceof javax.swing.JButton b) buttons.add(b);
        if (c instanceof javax.swing.JLabel l && l.getText() != null) texts.add(l.getText());
        if (c instanceof Container k) for (Component each : k.getComponents()) collect(each, buttons, texts);
    }

    public void run() {
        Harness.suite("the notice of a newer release");

        Harness.test("a newer release is named with the build in hand, and the download page is offered", () -> {
            UpdateNotice.Words w = UpdateNotice.words(new ReleaseCheck.Outcome(ReleaseCheck.Kind.NEWER, "20270102-030405", ""), "20261225-174815");
            Expect.isTrue(w.text().contains("20270102-030405") && w.text().contains("20261225-174815"), "both are named: " + w.text());
            Expect.isTrue(w.offersPage(), "the download page is offered");
            Expect.equal(w.kind(), NoticeDialog.Kind.INFO, "as a plain notice");
        });

        Harness.test("the latest release is said to be the latest, and a build with no release name is told it cannot be compared", () -> {
            UpdateNotice.Words same = UpdateNotice.words(new ReleaseCheck.Outcome(ReleaseCheck.Kind.CURRENT, "20261225-174815", ""), "20261225-174815");
            Expect.isTrue(same.text().contains("latest release") && !same.offersPage(), "nothing to fetch: " + same.text());
            UpdateNotice.Words dev = UpdateNotice.words(new ReleaseCheck.Outcome(ReleaseCheck.Kind.CURRENT, "20261225-174815", ""), "dev");
            Expect.isTrue(dev.text().contains("20261225-174815") && dev.text().contains("cannot be compared") && dev.offersPage(), "a development build: " + dev.text());
        });

        Harness.test("a check that could not be made says why, as an error, and still offers the download page", () -> {
            UpdateNotice.Words w = UpdateNotice.words(new ReleaseCheck.Outcome(ReleaseCheck.Kind.UNKNOWN, "", "the signature is not the project's"), "20261225-174815");
            Expect.equal(w.kind(), NoticeDialog.Kind.ERROR, "as an error");
            Expect.isTrue(w.text().contains("the signature is not the project's") && w.offersPage(), "the reason and the page: " + w.text());
        });

        Harness.test("the check at start is on for a released build until unticked on Settings > Suite > Updates, and never made by a development build", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                ctx.settings().remove(UpdateNotice.AT_START);
                Expect.isTrue(UpdateNotice.wantedAtStart(ctx.settings(), "20261225-174815"), "on at first");
                Expect.isFalse(UpdateNotice.wantedAtStart(ctx.settings(), "dev"), "not for a development build");
                Container page = osertsuite.ui.settings.SuitePages.updates(ctx);
                JCheckBox box = tick(page, "Check for updates when OSERT Suite starts");
                Expect.isTrue(box != null && box.isSelected(), "the page has the box, ticked");
                box.doClick();
                Expect.isFalse(UpdateNotice.wantedAtStart(ctx.settings(), "20261225-174815"), "unticked: no check at start");
                box.doClick();
                Expect.isTrue(UpdateNotice.wantedAtStart(ctx.settings(), "20261225-174815"), "ticked again");
            } finally {
                ctx.settings().remove(UpdateNotice.AT_START);
            }
        });

        Harness.test("the notice at start is drawn inside the main window, not as a window of its own, and is said once for a release", () -> {
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    javax.swing.JFrame frame = new javax.swing.JFrame("main");
                    try {
                        frame.setSize(900, 500);
                        int windows = java.awt.Window.getWindows().length;
                        int[] pages = { 0 };
                        ctx.settings().remove(UpdateNotice.PASSED_OVER);
                        UpdateNotice.sayAtStart(frame, ctx.settings(), "20270102-030405", "20261225-174815", () -> pages[0]++);
                        Expect.equal(java.awt.Window.getWindows().length, windows, "no window was opened for it");
                        ExitPrompt shown = null;
                        for (Component c : frame.getLayeredPane().getComponents()) if (c instanceof ExitPrompt p) shown = p;
                        Expect.isTrue(shown != null, "the notice is a panel in the main window's own layers");
                        java.util.List<javax.swing.JButton> buttons = new java.util.ArrayList<>();
                        java.util.List<String> texts = new java.util.ArrayList<>();
                        collect(shown, buttons, texts);
                        Expect.isTrue(texts.toString().contains("20270102-030405") && texts.toString().contains("20261225-174815"), "it names both releases: " + texts);
                        javax.swing.JButton cancel = null, page = null;
                        for (javax.swing.JButton b : buttons) { if ("Cancel".equals(b.getText())) cancel = b; if (UpdateNotice.OPEN_PAGE.equals(b.getText())) page = b; }
                        Expect.isTrue(cancel != null && page != null, "with a way to the download page and a way to carry on");
                        cancel.doClick();
                        Expect.equal(pages[0], 0, "carrying on opens nothing");
                        Expect.equal(ctx.settings().get(UpdateNotice.PASSED_OVER, ""), "20270102-030405", "and the release is not announced at the next start");
                        boolean still = false;
                        for (Component c : frame.getLayeredPane().getComponents()) if (c instanceof ExitPrompt) still = true;
                        Expect.isFalse(still, "the notice is gone from the window");
                    } finally {
                        ctx.settings().remove(UpdateNotice.PASSED_OVER);
                        frame.dispose();
                    }
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("About is a window that does not hold the application, closed by its button", () -> {
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    javax.swing.JDialog about = AboutDialog.build(null);
                    try {
                        Expect.equal(about.getModalityType(), java.awt.Dialog.ModalityType.MODELESS, "it does not have to be answered before the application works");
                        Expect.equal(about.getTitle(), "About OSERT Suite", "its title");
                        about.getContentPane().doLayout();
                        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(Math.max(1, about.getWidth()), Math.max(1, about.getHeight()), java.awt.image.BufferedImage.TYPE_INT_RGB);
                        java.awt.Graphics2D g = img.createGraphics();
                        about.getContentPane().paint(g);
                        g.dispose();
                        java.util.List<javax.swing.JButton> buttons = new java.util.ArrayList<>();
                        collect(about.getContentPane(), buttons, new java.util.ArrayList<>());
                        javax.swing.JButton close = null;
                        for (javax.swing.JButton b : buttons) if ("Close".equals(b.getText())) close = b;
                        Expect.isTrue(close != null, "it has a Close button");
                        Expect.isTrue(about.isDisplayable(), "it is there before Close");
                        close.doClick();
                        Expect.isFalse(about.isDisplayable(), "and gone after it");
                    } finally {
                        about.dispose();
                    }
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("at start nothing is asked of the release site when the check is switched off or the build has no release name", () -> {
            SuiteContext ctx = new SuiteContext();
            java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
            try {
                ctx.settings().setBool(UpdateNotice.AT_START, false);
                UpdateNotice.atStart(null, ctx, mine -> { asked.incrementAndGet(); return new ReleaseCheck.Outcome(ReleaseCheck.Kind.CURRENT, mine, ""); });
                ctx.settings().remove(UpdateNotice.AT_START);
                // The tests run a build with no release name.
                UpdateNotice.atStart(null, ctx, mine -> { asked.incrementAndGet(); return new ReleaseCheck.Outcome(ReleaseCheck.Kind.CURRENT, mine, ""); });
                try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                Expect.equal(asked.get(), 0, "no check was made");
            } finally {
                ctx.settings().remove(UpdateNotice.AT_START);
            }
        });
    }
}
