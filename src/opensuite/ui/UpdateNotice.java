package opensuite.ui;

import opensuite.core.ReleaseCheck;
import opensuite.core.Settings;
import opensuite.core.SuiteContext;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.util.function.Function;

/**
 * Telling the user about a newer release: when they ask (Help > Check for updates, Settings > Suite > Updates), and once at
 * start unless they have switched that off. The check is {@link ReleaseCheck}'s; nothing is downloaded or installed here, the
 * button opens the download page in the system's browser.
 */
public final class UpdateNotice {

    private UpdateNotice() {}

    /** Whether a check is made at start. On unless the user has unticked it. */
    public static final String AT_START = "updates.checkAtStart";
    /** The release the user asked not to be told about at start again. */
    static final String PASSED_OVER = "updates.passedOver";

    static final String OPEN_PAGE = "Open download page";
    static final String CLOSE = "Close";
    static final String NOT_AGAIN = "Do not tell me about this release again";

    /** What a notice says: its kind, its paragraph, and whether it offers the download page. */
    record Words(NoticeDialog.Kind kind, String text, boolean offersPage) {}

    /** The words for an outcome, for a build that calls itself {@code mine}. */
    static Words words(ReleaseCheck.Outcome o, String mine) {
        boolean released = ReleaseCheck.newer("99999999-999999", mine);   // a build with a release tag of its own
        return switch (o.kind()) {
            case NEWER -> new Words(NoticeDialog.Kind.INFO,
                    "Open Suite " + o.tag() + " is out. This is " + mine + ".\n"
                    + "The download page has the file for each system. Settings and projects are kept as they are.", true);
            case CURRENT -> released
                    ? new Words(NoticeDialog.Kind.INFO, "This is the latest release, " + mine + ".", false)
                    : new Words(NoticeDialog.Kind.INFO, "The latest release is " + o.tag() + ". This build carries no release name of its own, so it cannot be compared.", true);
            case UNKNOWN -> new Words(NoticeDialog.Kind.ERROR,
                    "Could not tell whether a newer release is out: " + o.reason() + ".\nThe download page shows the latest release.", true);
        };
    }

    /** The user asked: check now, away from the event thread, and say what was found. */
    public static void checkNow(Component owner, SuiteContext ctx) {
        checkNow(owner, ctx, ReleaseCheck::check);
    }

    static void checkNow(Component owner, SuiteContext ctx, Function<String, ReleaseCheck.Outcome> check) {
        Thread t = new Thread(() -> {
            ReleaseCheck.Outcome o = check.apply(Main.VERSION);
            SwingUtilities.invokeLater(() -> {
                Words w = words(o, Main.VERSION);
                NoticeDialog.Answer a = w.offersPage()
                        ? NoticeDialog.ask(owner, w.kind(), "Check for updates", w.text(), null, null, null, 0, OPEN_PAGE, CLOSE)
                        : NoticeDialog.ask(owner, w.kind(), "Check for updates", w.text(), null, null, null, 0, CLOSE);
                if (w.offersPage() && a.button() == 0) WebLinks.open(ReleaseCheck.DOWNLOAD_PAGE);
            });
        }, "update-check");
        t.setDaemon(true);
        t.start();
    }

    /**
     * At start: one check, unless switched off. Only a newer release is spoken of, and one the user has passed over is not
     * spoken of again; a check that could not be made is left in the debug log.
     */
    public static void atStart(Component owner, SuiteContext ctx) {
        atStart(owner, ctx, ReleaseCheck::check);
    }

    static void atStart(Component owner, SuiteContext ctx, Function<String, ReleaseCheck.Outcome> check) {
        Settings s = ctx.settings();
        if (!wantedAtStart(s, Main.VERSION)) return;
        Thread t = new Thread(() -> {
            ReleaseCheck.Outcome o = check.apply(Main.VERSION);
            if (o.kind() != ReleaseCheck.Kind.NEWER) {
                if (o.kind() == ReleaseCheck.Kind.UNKNOWN) opensuite.core.Debug.log("update check at start: " + o.reason());
                return;
            }
            ctx.alert("suite", "Open Suite " + o.tag() + " is out (Help > Check for updates)");
            if (o.tag().equals(s.get(PASSED_OVER, ""))) return;
            SwingUtilities.invokeLater(() -> {
                Words w = words(o, Main.VERSION);
                NoticeDialog.Answer a = NoticeDialog.ask(owner, w.kind(), "Update available", w.text(), null, null, NOT_AGAIN, 0, OPEN_PAGE, CLOSE);
                if (a.ticked()) s.set(PASSED_OVER, o.tag());
                if (a.button() == 0) WebLinks.open(ReleaseCheck.DOWNLOAD_PAGE);
            });
        }, "update-check");
        t.setDaemon(true);
        t.start();
    }

    /** A check at start is made by a released build whose user has not switched it off. */
    static boolean wantedAtStart(Settings s, String mine) {
        return s.getBool(AT_START, true) && ReleaseCheck.newer("99999999-999999", mine);
    }
}
