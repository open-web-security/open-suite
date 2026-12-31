package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** Tests the process-local settings store used by the test runner. */
public final class SettingsTest {
    public void run() {
        Harness.suite("settings isolation");

        Harness.test("test mode keeps settings in the test process", () -> {
            Expect.isTrue(Settings.usingTestStore(), "test store enabled");
            String key = "test.settings.isolation";
            Settings first = new Settings();
            first.set(key, "value");
            try {
                Expect.equal(new Settings().get(key, "missing"), "value", "shared by settings instances");
            } finally {
                first.remove(key);
            }
        });

        Harness.test("a long setting survives a restart of the suite and is not listed twice", () -> {
            LongValuesTest.StrictNode store = new LongValuesTest.StrictNode();
            Settings first = new Settings(store);
            String scope = "rule-".repeat(5000);
            first.set("scope.stored", scope);
            first.set("small", "v");
            Settings restarted = new Settings(store);
            Expect.equal(restarted.get("scope.stored", "missing"), scope, "read back whole by a new Settings");
            Expect.equal(restarted.get("small", "missing"), "v", "a short one beside it");
            Expect.equal(new java.util.TreeSet<>(restarted.keys()), new java.util.TreeSet<>(java.util.List.of("scope.stored", "small")), "the pieces are not settings");
            Expect.equal(restarted.snapshot().keySet(), java.util.Set.of("scope.stored", "small"), "nor part of a snapshot after reading both");
        });

        Harness.test("changing and removing a long setting changes and removes what is stored", () -> {
            LongValuesTest.StrictNode store = new LongValuesTest.StrictNode();
            Settings s = new Settings(store);
            s.set("k", "a".repeat(30_000));
            s.set("k", "b".repeat(9_000));
            Expect.equal(new Settings(store).get("k", "").length(), 9_000, "the new value is what a restart reads");
            s.set("k", "short");
            Expect.equal(store.stored(), 1, "a short value leaves no pieces: " + store.parts().map.keySet());
            s.set("k", "c".repeat(20_000));
            s.remove("k");
            Expect.isTrue((store.stored() == 0), "removing leaves nothing: " + store.parts().map.keySet());
            Expect.equal(new Settings(store).get("k", "default"), "default", "and a restart reads the default");
            s.set("prefix.a", "x".repeat(10_000));
            s.set("prefix.b", "y");
            for (String k : new java.util.ArrayList<>(s.keys())) if (k.startsWith("prefix.")) s.remove(k);
            Expect.isTrue((store.stored() == 0), "clearing by prefix, as the settings pages do, leaves nothing: " + store.parts().map.keySet());
        });

        Harness.test("loading a whole project's settings, long ones among them, stores each and reads each back", () -> {
            LongValuesTest.StrictNode store = new LongValuesTest.StrictNode();
            java.util.Map<String, String> project = new java.util.LinkedHashMap<>();
            for (int i = 0; i < 300; i++) project.put("project.key" + i, i % 50 == 0 ? ("long" + i).repeat(3000) : "value" + i);
            new Settings(store).restore(project);
            Settings restarted = new Settings(store);
            for (java.util.Map.Entry<String, String> e : project.entrySet())
                Expect.equal(restarted.get(e.getKey(), null), e.getValue(), "after a restart: " + e.getKey());
            Expect.equal(restarted.keys().size(), 300, "and the settings listed are the 300");
        });

        Harness.test("a setting that cannot be stored is kept for the session and the suite goes on", () -> {
            LongValuesTest.StrictNode store = new LongValuesTest.StrictNode();
            store.failAfter = 0;
            Settings s = new Settings(store);
            s.set("k", "v".repeat(20_000));
            Expect.equal(s.get("k", "").length(), 20_000, "still read in this session");
            store.failAfter = -1;
            s.set("k2", "fine");
            Expect.equal(new Settings(store).get("k2", ""), "fine", "and later settings are stored");
        });

        Harness.test("a long setting with a piece missing is read as not set, not as a cut-short value", () -> {
            LongValuesTest.StrictNode store = new LongValuesTest.StrictNode();
            new Settings(store).set("k", "m".repeat(20_000));
            store.parts().map.clear();
            Expect.equal(new Settings(store).get("k", "default"), "default", "the default");
        });
    }
}
