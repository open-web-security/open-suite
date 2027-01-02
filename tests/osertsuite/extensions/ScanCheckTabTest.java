package osertsuite.extensions;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.script.ScanChecks;
import osertsuite.script.ScriptKind;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;

/**
 * The custom scan checks tab: which checks are on, trying one on the history,
 * removing what it found, and saying plainly when a check switched itself off.
 */
public final class ScanCheckTabTest {

    private static final HttpService SVC = new HttpService("example.test", 80, false);
    private static final String GOOD = "return List.of(Issue.of(\"found\", Issue.Severity.LOW));";

    private interface Body { void run(SuiteContext ctx, Path dir); }

    /** A suite in a home folder of its own, with the scan checks folder ready. */
    private static void inHome(Body body) {
        String home = System.getProperty("user.home");
        try {
            Path tmp = Files.createTempDirectory("scan-tab-");
            System.setProperty("user.home", tmp.toString());
            Path dir = Files.createDirectories(ScriptKind.SCAN_CHECK.dir(ScriptKind.root()));
            SuiteContext ctx = new SuiteContext();
            ctx.settings().remove(osertsuite.script.EnabledScripts.key(ScriptKind.SCAN_CHECK));
            try { body.run(ctx, dir); } finally { ctx.scanChecks().close(); }
        } catch (IOException e) {
            throw new AssertionError(e);
        } finally {
            System.setProperty("user.home", home);
        }
    }

    /** The tab as the tool builds it: the library panel and the scan check controls it was given. */
    private record Tab(ScriptLibraryPanel panel, ScanCheckControls controls) {}

    private static Tab panel(SuiteContext ctx) { return panel(ctx, ctx.scanChecks()); }

    private static Tab panel(SuiteContext ctx, ScanChecks checks) {
        Tab[] t = new Tab[1];
        onEdt(() -> {
            ScanCheckControls controls = new ScanCheckControls(checks);
            t[0] = new Tab(new ScriptLibraryPanel(ScriptKind.SCAN_CHECK, "t", "b", "e", "x",
                    (kind, source) -> kind.runnable() ? ctx.scripts().compiler().compile(kind, source).errors() : null, controls), controls);
        });
        return t[0];
    }

    /** What the one-second timer does. */
    private static void refresh(Tab t) { t.panel().refreshRows(); t.controls().update(); }

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new AssertionError(e); }
    }

    private static boolean await(BooleanSupplier condition, long millis) {
        long end = System.nanoTime() + millis * 1_000_000;
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return true;
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return condition.getAsBoolean();
    }

    private static LogEntry entry(String path) {
        LogEntry e = new LogEntry("proxy", SVC, new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: example.test\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nhello")));
        return e;
    }

    private static void write(Path dir, String name, String body) {
        try { Files.writeString(dir.resolve(name + ".java"), body); } catch (IOException e) { throw new AssertionError(e); }
    }

    public void run() {
        Harness.suite("scan check tab");

        Harness.test("a tick switches a check on, space ticks the selected one, an outside edit reads as off", () -> inHome((ctx, dir) -> {
            write(dir, "chk", GOOD);
            Tab t = panel(ctx);
            ScriptLibraryPanel p = t.panel();
            Expect.equal(p.table().getRowCount(), 1, "one check");
            Expect.equal(p.table().getValueAt(0, 0), false, "off to begin with");
            onEdt(() -> { p.table().setRowSelectionInterval(0, 0); p.toggleSelected(); });
            Expect.isTrue(ctx.scanChecks().enabled().isEnabled("chk", GOOD), "on in the stored set");
            Expect.equal(p.table().getValueAt(0, 0), true, "ticked");
            write(dir, "chk", GOOD + "\n// edited elsewhere");
            onEdt(() -> refresh(t));
            Expect.equal(p.table().getValueAt(0, 0), false, "an edit made outside the editor switches it off");
            onEdt(() -> { p.table().setRowSelectionInterval(0, 0); p.toggleSelected(); });
            Expect.equal(p.table().getValueAt(0, 0), true, "ticked again");
            onEdt(p::toggleSelected);
            Expect.equal(p.table().getValueAt(0, 0), false, "and unticked");
        }));

        Harness.test("a check that takes the name of one that is on is off, and the editor follows a check that was written outside", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;   // it asks
            inHome((ctx, dir) -> {
                write(dir, "on", GOOD);
                write(dir, "off", GOOD + "\n// never ticked");
                Tab t = panel(ctx);
                ScriptLibraryPanel p = t.panel();
                onEdt(() -> { p.reveal("on"); p.toggleSelected(); p.reveal("off"); });
                write(dir, "off", GOOD + "\n// never ticked, longer");
                onEdt(() -> refresh(t));
                Expect.isTrue(p.editor().getText().endsWith("longer"), "what was written outside is in the editor");
                javax.swing.JTextField name = osertsuite.testkit.Screen.onEdt(() -> { var all = osertsuite.testkit.Screen.all(p, javax.swing.JTextField.class); return all.get(all.size() - 1); });
                onEdt(() -> name.setText("on"));
                osertsuite.testkit.Screen.inDialog(p, "Save", ask -> osertsuite.testkit.Screen.press(ask, javax.swing.UIManager.getString("OptionPane.yesButtonText")));
                Expect.equal(p.table().getRowCount(), 1, "one took the place of the other");
                Expect.equal(p.table().getValueAt(0, 0), false, "and is not switched on by its name");
                Expect.isFalse(ctx.scanChecks().enabled().isEnabled("on", p.editor().getText()), "nor in the stored set");
            });
        });

        Harness.test("a file rewritten outside with the same time but another size still reads as off", () -> inHome((ctx, dir) -> {
            write(dir, "chk", GOOD);
            Path file = dir.resolve("chk.java");
            java.nio.file.attribute.FileTime then;
            try { then = Files.getLastModifiedTime(file); } catch (IOException e) { throw new AssertionError(e); }
            Tab t = panel(ctx);
            ScriptLibraryPanel p = t.panel();
            onEdt(() -> { p.table().setRowSelectionInterval(0, 0); p.toggleSelected(); });
            Expect.equal(p.table().getValueAt(0, 0), true, "ticked");
            try {
                Files.writeString(file, GOOD + "\n// a longer script, written at the same time");
                Files.setLastModifiedTime(file, then);
            } catch (IOException e) { throw new AssertionError(e); }
            onEdt(() -> refresh(t));
            Expect.equal(p.table().getValueAt(0, 0), false, "the cached text was not trusted");
        }));

        Harness.test("scripts added or deleted elsewhere are listed when the tab is shown, unless an edit would be lost", () -> inHome((ctx, dir) -> {
            write(dir, "one", GOOD);
            Tab t = panel(ctx);
            ScriptLibraryPanel p = t.panel();
            Expect.equal(p.table().getRowCount(), 1, "one");
            write(dir, "two", GOOD);   // made in the Script library tab, say
            onEdt(p::relist);
            Expect.equal(p.table().getRowCount(), 2, "the new one is listed");
            try { Files.delete(dir.resolve("one.java")); } catch (IOException e) { throw new AssertionError(e); }
            onEdt(p::relist);
            Expect.equal(p.table().getRowCount(), 1, "the deleted one is gone, so it cannot be ticked");
            onEdt(() -> { p.reveal("two"); p.editor().setText(GOOD + "\n// typed, not saved"); });
            write(dir, "three", GOOD);
            onEdt(p::relist);
            Expect.equal(p.table().getRowCount(), 1, "not while an unsaved edit is open");
            Expect.isTrue(p.editor().getText().contains("typed, not saved"), "and the edit is still there");
        }));

        Harness.test("Check lists a scan check's errors at the user's line", () -> inHome((ctx, dir) -> {
            write(dir, "bad", "int a = 1;\nreturn List.off();\n");
            write(dir, "good", GOOD);
            Tab t = panel(ctx);
            ScriptLibraryPanel p = t.panel();
            Object[] got = new Object[2];
            onEdt(() -> {
                p.reveal("bad");
                got[0] = p.checkNow();
                p.reveal("good");
                got[1] = p.checkNow();
            });
            @SuppressWarnings("unchecked") List<String> bad = (List<String>) got[0];
            Expect.equal(bad.size(), 1, "one error: " + bad);
            Expect.isTrue(bad.get(0).startsWith("line 2:"), "at line 2: " + bad);
            Expect.equal(got[1], List.of(), "a clean check");
        }));

        Harness.test("run on history needs the saved script, and the box says what is true", () -> inHome((ctx, dir) -> {
            write(dir, "chk", GOOD);
            Tab t = panel(ctx);
            ScriptLibraryPanel p = t.panel();
            onEdt(() -> p.reveal("chk"));
            Expect.isTrue(t.controls().runButton().isEnabled(), "enabled for a saved script");
            onEdt(() -> p.editor().setText(GOOD + "\n// unsaved"));
            Expect.isFalse(t.controls().runButton().isEnabled(), "not with unsaved changes");
            Expect.isTrue(t.controls().runButton().getToolTipText().contains("save first"), "tip: " + t.controls().runButton().getToolTipText());
            Expect.equal(t.controls().statusText(), "not run yet", "box");
            Expect.equal(t.controls().liveText(), "live audit is off: proxied traffic is not checked", "the live line");
            ctx.scanChecks().live(true);
            onEdt(() -> refresh(t));
            Expect.equal(t.controls().liveText(), "", "no line while live audit is on");
        }));

        Harness.test("run on history keeps the window answering, and its result and stop work", () -> inHome((ctx, dir) -> {
            write(dir, "slow", "Thread.sleep(100); return List.of(Issue.of(\"found\", Issue.Severity.LOW));");
            for (int n = 0; n < 40; n++) ctx.store().add(entry("/p" + n));
            Tab t = panel(ctx);
            ScriptLibraryPanel p = t.panel();
            onEdt(() -> { p.reveal("slow"); t.controls().runOrStop(); });
            Expect.isTrue(t.controls().running(), "running");
            Expect.equal(t.controls().runButton().getText(), "stop", "the button says stop");
            long worst = 0;
            for (int n = 0; n < 10; n++) {
                long start = System.nanoTime();
                onEdt(() -> { });
                worst = Math.max(worst, (System.nanoTime() - start) / 1_000_000);
                try { Thread.sleep(30); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            Expect.isTrue(worst < 300, "the window waited at most " + worst + " ms");
            // On a slow machine the check is still being compiled by now: stop only once it has checked a message.
            Expect.isTrue(await(() -> ctx.scanChecks().findingCount("slow") > 0, 10_000), "the run got going");
            long stopped = System.nanoTime();
            onEdt(t.controls()::runOrStop);
            Expect.isTrue(await(() -> !t.controls().running(), 3000), "stop ended the run");
            Expect.isTrue((System.nanoTime() - stopped) / 1_000_000 < 2500, "well before it would have ended by itself");
            Expect.equal(t.controls().runButton().getText(), "run on history", "the button is back");
            // The box is brought up to date a moment after the run ends, not in the same step.
            Expect.isTrue(await(() -> t.controls().statusText().contains("on history") && t.controls().statusText().contains("checked"), 3000),
                    "box: " + t.controls().statusText());
            Expect.isTrue(await(() -> t.controls().removeButton().isEnabled(), 2000), "findings can be removed");
        }));

        Harness.test("remove findings asks first, defaults to Cancel, and takes out only that check's", () -> inHome((ctx, dir) -> {
            write(dir, "one", GOOD);
            write(dir, "two", "return List.of(Issue.of(\"other\", Issue.Severity.LOW));");
            for (int n = 0; n < 3; n++) ctx.store().add(entry("/p" + n));
            ctx.scanChecks().runOnHistory("one", () -> false);
            ctx.scanChecks().runOnHistory("two", () -> false);
            Expect.equal(ScanCheckControls.REMOVE_DEFAULT, "Cancel", "the default is Cancel");
            Expect.equal(ScanCheckControls.removeQuestion("one", 3), "Remove the 3 findings raised by \"one\"? This cannot be undone.", "the question");
            Tab t = panel(ctx);
            ScriptLibraryPanel p = t.panel();
            onEdt(() -> p.reveal("one"));
            Expect.equal(t.controls().removeButton().getText(), "remove 3 findings", "counted");
            AtomicInteger asked = new AtomicInteger();
            t.controls().confirmRemove = (name, n) -> { asked.incrementAndGet(); return false; };
            onEdt(() -> t.controls().removeButton().doClick());
            Expect.equal(asked.get(), 1, "asked");
            Expect.equal(ctx.scanChecks().findingCount("one"), 3, "declined: nothing removed");
            t.controls().confirmRemove = (name, n) -> true;
            onEdt(() -> t.controls().removeButton().doClick());
            Expect.equal(ctx.scanChecks().findingCount("one"), 0, "removed");
            Expect.equal(ctx.scanChecks().findingCount("two"), 3, "the other check's findings stay");
            Expect.isFalse(t.controls().removeButton().isEnabled(), "nothing left to remove");
        }));

        Harness.test("a check that switched itself off says so, in the row and in the box", () -> inHome((ctx, dir) -> {
            String body = "throw new RuntimeException(\"boom\");";
            write(dir, "flaky", body);
            ctx.scanChecks().enabled().enable("flaky", body);
            for (int n = 0; n < 6; n++) ctx.scanChecks().submit(entry("/p" + n), "Scan 1");
            Expect.isTrue(await(() -> ctx.scanChecks().status("flaky").switchedOff(), 5000), "switched off");
            Tab t = panel(ctx);
            ScriptLibraryPanel p = t.panel();
            onEdt(() -> p.reveal("flaky"));
            Expect.equal(p.table().getValueAt(0, 0), false, "unticked");
            Expect.isTrue(String.valueOf(p.table().getValueAt(0, 1)).endsWith("off"), "the name says off: " + p.table().getValueAt(0, 1));
            Expect.isTrue(t.controls().statusText().contains("switched off at") && t.controls().statusText().contains("5 messages in a row")
                    && t.controls().statusText().contains("tick Enabled to switch it on again"), "box: " + t.controls().statusText());
        }));

        Harness.test("the box describes a check that has run, and one that has not", () -> {
            long t = System.currentTimeMillis();
            ScanChecks.Status ran = new ScanChecks.Status(false, "", 0, t, "history", 412, 3, 0, "");
            String text = ScanCheckControls.describe(ran, true);
            Expect.isTrue(text.startsWith("last run ") && text.contains(" on history: 412 checked, 3 findings, 0 failed"), text);
            Expect.equal(ScanCheckControls.describe(new ScanChecks.Status(false, "", 0, 0, "", 0, 0, 0, ""), false), "not run yet", "never run");
            Expect.isTrue(ScanCheckControls.describe(new ScanChecks.Status(false, "", 0, t, "Scan 1", 5, 1, 2, "boom at line 1"), true)
                    .contains("last error: boom at line 1"), "the last error");
        });

        Harness.test("a lane held up by scripts that cannot be stopped says so, and what was not checked is in the tip", () -> inHome((ctx, dir) -> {
            String deaf = "long end = System.nanoTime() + 8_000_000_000L;\n"
                    + "while (System.nanoTime() < end) { try { Thread.sleep(10); } catch (InterruptedException e) { } }\nreturn List.of();";
            for (String n : new String[]{"a1", "a2", "a3"}) { write(dir, n, deaf); ctx.scanChecks().enabled().enable(n, deaf); }
            // Short limits, so that the lane is held up within a moment.
            ScanChecks fast = new ScanChecks(ctx.scripts().compiler(), new osertsuite.script.ScriptLibrary(dir), ctx.scanChecks().enabled(),
                    new ScanChecks.Findings(ctx::addIssue, ctx::countIssuesWhere, ctx::removeIssuesWhere),
                    m -> { }, (svc, path) -> true, ctx.store(), 200, 100, 0, null);
            try {
                fast.submit(entry("/a"), "Scan 1");
                Expect.isTrue(await(fast::paused, 8000), "held up");
                Tab t = panel(ctx, fast);
                ScriptLibraryPanel p = t.panel();
                onEdt(() -> { p.reveal("a1"); refresh(t); });
                Expect.isTrue(t.controls().statusText().contains("could not be stopped"), "box: " + t.controls().statusText());
                Expect.isTrue(t.controls().statusTip().contains("not checked"), "tip: " + t.controls().statusTip());
            } finally {
                fast.close();
            }
        }));

        Harness.test("the library's help carries the trust warning", () -> {
            Expect.isTrue(ScriptLibraryPanel.TRUST.contains("your permissions") && ScriptLibraryPanel.TRUST.contains("in-scope response"), "wording");
            Expect.isTrue(ScriptLibraryPanel.aboutText().contains(ScriptLibraryPanel.TRUST), "shown in the help");
        });
    }
}
