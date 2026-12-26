package opensuite.ui;

import opensuite.core.ReleaseCheck;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
                Container page = opensuite.ui.settings.SuitePages.updates(ctx);
                JCheckBox box = tick(page, "Check for updates when Open Suite starts");
                Expect.isTrue(box != null && box.isSelected(), "the page has the box, ticked");
                box.doClick();
                Expect.isFalse(UpdateNotice.wantedAtStart(ctx.settings(), "20261225-174815"), "unticked: no check at start");
                box.doClick();
                Expect.isTrue(UpdateNotice.wantedAtStart(ctx.settings(), "20261225-174815"), "ticked again");
            } finally {
                ctx.settings().remove(UpdateNotice.AT_START);
            }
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
