package osertsuite.script;

import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.Set;

/**
 * Which scan checks are switched on: a check runs only while its script is
 * what the user switched on, so an import, a dropped-in file or an outside
 * edit under the same name leaves it off.
 */
public final class EnabledScriptsTest {

    private static EnabledScripts fresh() {
        Settings s = new Settings();
        s.remove(EnabledScripts.key(ScriptKind.SCAN_CHECK));
        return new EnabledScripts(s, ScriptKind.SCAN_CHECK);
    }

    public void run() {
        Harness.suite("enabled scripts");

        Harness.test("a new script is off, and on once switched on with that text", () -> {
            EnabledScripts e = fresh();
            Expect.isFalse(e.isEnabled("a-new-one", "return List.of();"), "off by default");
            e.enable("a-new-one", "return List.of();");
            Expect.isTrue(e.isEnabled("a-new-one", "return List.of();"), "on");
            e.disable("a-new-one");
            Expect.isFalse(e.isEnabled("a-new-one", "return List.of();"), "off again");
        });

        Harness.test("a changed script is off until the editor saves it", () -> {
            EnabledScripts e = fresh();
            e.enable("chk", "v1");
            Expect.isFalse(e.isEnabled("chk", "v2"), "changed outside the editor: off");
            e.repin("chk", "v2");
            Expect.isTrue(e.isEnabled("chk", "v2"), "saved from the editor: on");
            Expect.isFalse(e.isEnabled("chk", "v1"), "the old text is off");
        });

        Harness.test("saving a script that was never switched on does not switch it on", () -> {
            EnabledScripts e = fresh();
            e.repin("never", "v1");
            Expect.isFalse(e.isEnabled("never", "v1"), "still off");
        });

        Harness.test("a deleted or renamed script drops out", () -> {
            EnabledScripts e = fresh();
            e.enable("old", "v1");
            e.enable("kept", "v1");
            e.prune(Set.of("kept", "renamed"));
            Expect.isFalse(e.isEnabled("old", "v1"), "dropped");
            Expect.isFalse(e.isEnabled("renamed", "v1"), "a rename is a new script, off");
            Expect.isTrue(e.isEnabled("kept", "v1"), "kept");
        });

        Harness.test("two scripts with the same text are two entries", () -> {
            EnabledScripts e = fresh();
            e.enable("one", "same");
            Expect.isFalse(e.isEnabled("two", "same"), "the other is off");
            e.enable("two", "same");
            e.disable("one");
            Expect.isTrue(e.isEnabled("two", "same"), "unaffected");
        });

        Harness.test("odd names and the choice survive being stored and read again", () -> {
            Settings s = new Settings();
            String name = "Leaked \"key\" \u00e9 check";
            new EnabledScripts(s, ScriptKind.SCAN_CHECK).enable(name, "v1");
            Settings other = new Settings();
            other.restore(s.snapshot());
            Expect.isTrue(new EnabledScripts(other, ScriptKind.SCAN_CHECK).isEnabled(name, "v1"), "kept");
            Expect.isTrue(s.snapshot().keySet().contains(EnabledScripts.key(ScriptKind.SCAN_CHECK)), "under an ext. key, which a project never carries");
        });
    }
}
