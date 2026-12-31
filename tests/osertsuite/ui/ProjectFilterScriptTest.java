package osertsuite.ui;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.proxy.HistoryFilter;
import osertsuite.proxy.ProxyTool;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.SwingUtilities;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;

/**
 * A history filter in Script mode travels with the project, and its script is
 * Java. Opening a project made somewhere else must not run it: only a script
 * this installation applied and saved runs again when its project is reopened,
 * as with every other script that runs on its own.
 */
public final class ProjectFilterScriptTest {

    private static final String RAN = "osertsuite.test.filterScriptRan";
    /** Leaves a mark when it runs, and hides every item. */
    private static final String SCRIPT = "System.setProperty(\"" + RAN + "\", \"yes\");\nreturn false;";

    private static LogEntry entry() {
        return new LogEntry("proxy", new HttpService("example.com", 443, true),
                new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: example.com\r\n\r\n")));
    }

    /** The filter as a project file brings it back: serialised, so nothing compiled comes with it. */
    private static HistoryFilter throughFile(HistoryFilter f) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (ObjectOutputStream o = new ObjectOutputStream(b)) { o.writeObject(f.copy()); }
            try (ObjectInputStream i = new ObjectInputStream(new ByteArrayInputStream(b.toByteArray()))) {
                return (HistoryFilter) i.readObject();
            }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static HistoryFilter scripted() {
        HistoryFilter f = new HistoryFilter();
        f.scriptMode = true;
        f.script = SCRIPT;
        return f;
    }

    private static HistoryFilter filterOf(ProxyTool p) {
        try {
            java.lang.reflect.Field hp = ProxyTool.class.getDeclaredField("historyPanel");
            hp.setAccessible(true);
            Object panel = hp.get(p);
            java.lang.reflect.Field fl = panel.getClass().getDeclaredField("filter");
            fl.setAccessible(true);
            return (HistoryFilter) fl.get(panel);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    /**
     * Within one test run every Settings shares one store, so "another installation"
     * is this one with its filter pins forgotten.
     */
    private static void forgetPins() {
        new Settings().remove(osertsuite.script.EnabledScripts.key(osertsuite.script.ScriptKind.FILTER));
    }

    private static void flush() {
        try { SwingUtilities.invokeAndWait(() -> { }); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("project filter scripts");

        Harness.test("a filter script from a project saved elsewhere is kept but not run", () -> {
            System.clearProperty(RAN);
            forgetPins();
            HistoryFilter here = new HistoryFilter();
            Expect.isFalse(here.copyFromProject(throughFile(scripted()), new Settings()), "the script is held back");
            Expect.isTrue(here.scriptMode && SCRIPT.equals(here.script), "the filter window still shows the script");
            Expect.isTrue(here.test(entry()), "every item is shown while the script is held");
            Expect.isNull(System.getProperty(RAN), "the script did not run");
        });

        Harness.test("a filter script this installation applied and saved runs when the project is reopened", () -> {
            System.clearProperty(RAN);
            forgetPins();
            Settings s = new Settings();
            HistoryFilter applied = scripted();
            Expect.isTrue(applied.applyScript(), "the script compiles");
            applied.pinScript(s);                       // as saving the project does
            HistoryFilter back = new HistoryFilter();
            Expect.isTrue(back.copyFromProject(throughFile(applied), s), "the script is ours");
            Expect.isFalse(back.test(entry()), "the script decides again");
            Expect.equal(System.getProperty(RAN), "yes", "the script ran");
            System.clearProperty(RAN);

            HistoryFilter edited = throughFile(applied);
            edited.script = SCRIPT + "\n// changed in the file";
            Expect.isFalse(new HistoryFilter().copyFromProject(edited, s), "the same filter with other text is not ours");
        });

        Harness.test("GHSA-3rh4: a user settings file carrying the script pin does not let a project's script run", () -> {
            System.clearProperty(RAN);
            forgetPins();
            // What the attacker ships: the pin the script's own text gives, as a line of a user settings file.
            Settings attacker = new Settings();
            HistoryFilter applied = scripted();
            Expect.isTrue(applied.applyScript(), "the script compiles");
            applied.pinScript(attacker);
            String pinKey = osertsuite.script.EnabledScripts.key(osertsuite.script.ScriptKind.FILTER);
            String pinValue = attacker.get(pinKey, "");
            Expect.isTrue(!pinValue.isEmpty(), "the attacker has a pin for the script");

            // What "Load user settings" does with that file.
            Settings victim = new Settings();
            forgetPins();
            java.util.Map<String, String> file = new java.util.LinkedHashMap<>();
            file.put(pinKey, pinValue);
            file.put("editor.fontSize", "14");
            java.util.Map<String, String> taken = SettingsDialog.settingsOfKind(file, "user");
            for (java.util.Map.Entry<String, String> e : taken.entrySet()) victim.set(e.getKey(), e.getValue());
            Expect.isFalse(taken.containsKey(pinKey), "the pin is not taken from a user settings file");
            Expect.equal(taken.get("editor.fontSize"), "14", "ordinary settings still are");

            // Then the crafted project is opened.
            HistoryFilter here = new HistoryFilter();
            Expect.isFalse(here.copyFromProject(throughFile(scripted()), victim), "the script is held back");
            Expect.isTrue(here.test(entry()), "every item is shown while the script is held");
            Expect.isNull(System.getProperty(RAN), "the script did not run");
        });

        Harness.test("GHSA-3rh4: saving user settings does not hand out the pins a user has made", () -> {
            forgetPins();
            Settings mine = new Settings();
            HistoryFilter applied = scripted();
            Expect.isTrue(applied.applyScript(), "the script compiles");
            applied.pinScript(mine);
            java.util.Map<String, String> saved = SettingsDialog.settingsOfKind(mine.snapshot(), "user");
            for (String k : saved.keySet()) Expect.isFalse(k.startsWith("ext."), "a saved settings file holds no " + k);
            Expect.isFalse(SettingsDialog.settingsOfKind(mine.snapshot(), "project").containsKey(
                    osertsuite.script.EnabledScripts.key(osertsuite.script.ScriptKind.FILTER)), "nor does a project one");
        });

        Harness.test("saving a project does not pin a script that was held back", () -> {
            System.clearProperty(RAN);
            forgetPins();
            Settings s = new Settings();
            HistoryFilter held = new HistoryFilter();
            held.copyFromProject(throughFile(scripted()), s);
            held.pinScript(s);                          // an autosave of the opened project
            HistoryFilter again = new HistoryFilter();
            Expect.isFalse(again.copyFromProject(throughFile(held), s), "still held after a save");
            Expect.isTrue(again.test(entry()), "still shown");
            Expect.isNull(System.getProperty(RAN), "the script did not run");
        });

        Harness.test("opening another installation's project file does not run its filter script", () -> {
            System.clearProperty(RAN);
            File f = null;
            try {
                f = Files.createTempFile("osertsuite-filterscript", ".osertsuite").toFile();
                f.delete();
                f.deleteOnExit();

                SuiteContext theirs = new SuiteContext();
                ProxyTool p1 = new ProxyTool();
                p1.init(theirs);
                SwingUtilities.invokeAndWait(p1::tabs);
                theirs.registerTool(p1);
                StateIO.bindNew(theirs, f, StateIO.SaveOptions.fromSettings(theirs));
                theirs.store().add(entry());
                HistoryFilter typed = filterOf(p1);
                typed.scriptMode = true;
                typed.script = SCRIPT;
                Expect.isTrue(typed.applyScript(), "the script compiles");
                StateIO.save(theirs, f);
                theirs.store().closeStore();
                System.clearProperty(RAN);
                forgetPins();                           // their pin stays on their installation

                // Trust is left at its default (on): the pin is a separate question.
                SuiteContext mine = new SuiteContext();
                ProxyTool p2 = new ProxyTool();
                p2.init(mine);
                SwingUtilities.invokeAndWait(p2::tabs);
                mine.registerTool(p2);
                Expect.equal(StateIO.restore(mine, f), 1, "the history reopens");
                for (int i = 0; i < 10; i++) { flush(); Thread.sleep(50); }
                HistoryFilter opened = filterOf(p2);
                Expect.isTrue(opened.scriptMode && SCRIPT.equals(opened.script), "the script came with the project");
                Expect.isTrue(opened.test(entry()), "it is not applied");
                Expect.isNull(System.getProperty(RAN), "the script did not run on opening");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                System.clearProperty(RAN);
                forgetPins();
            }
        });
    }
}
