package osertsuite.proxy;

import osertsuite.core.JsonValue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** The testing browser's start: its own calls home off, what a page may do left alone, and its preferences file written safely. */
public final class BrowserFlagsTest {

    public void run() {
        Harness.test("a browser opened for an extension is reached only where it wrote its own loopback DevTools address", io(() -> {
            Path dir = Files.createTempDirectory("os-session");
            try {
                Expect.isNull(EmbeddedBrowser.debugAddress(dir), "nothing written yet");
                Files.writeString(dir.resolve(EmbeddedBrowser.DEBUG_FILE), "41233\n/devtools/browser/0f3c2a1e-9b7d-4c55-8e21-aa01bb02cc03\n");
                Expect.equal(EmbeddedBrowser.debugAddress(dir), "ws://127.0.0.1:41233/devtools/browser/0f3c2a1e-9b7d-4c55-8e21-aa01bb02cc03", "the address");
                for (String bad : List.of("41233\n", "0\n/devtools/browser/x\n", "99999\n/devtools/browser/x\n", "port\n/devtools/browser/x\n",
                        "41233\n/devtools/browser/x@evil.test/y\n", "41233\n//evil.test/devtools/browser/x\n")) {
                    Files.writeString(dir.resolve(EmbeddedBrowser.DEBUG_FILE), bad);
                    Expect.isNull(EmbeddedBrowser.debugAddress(dir), "refused: " + bad.replace("\n", " "));
                }
            } finally {
                delete(dir);
            }
        }));

        Harness.test("the testing browser starts with its own services off and nothing that changes what a page can do", io(() -> {
            for (boolean relax : new boolean[] { true, false }) {
                List<String> flags = BrowserFlags.forTesting(relax);
                for (String f : List.of("--metrics-recording-only", "--disable-breakpad", "--disable-domain-reliability"))
                    Expect.isTrue(flags.contains(f), f);
                String off = flags.stream().filter(f -> f.startsWith("--disable-features=")).findFirst().orElse("");
                for (String feature : List.of("AutofillServerCommunication", "OptimizationHints", "NetworkTimeServiceQuerying"))
                    Expect.isTrue(off.contains(feature), "off: " + feature);
                for (String f : flags) {
                    Expect.isFalse(f.startsWith("--no-pings") || f.startsWith("--webrtc-ip-handling-policy"), "a page's own behaviour is left alone: " + f);
                    Expect.isFalse(f.startsWith("--proxy-bypass") || f.startsWith("--proxy-server"), "no proxy rule of its own: " + f);
                }
            }
        }));

        Harness.test("a new profile is given the preferences that stop the browser's own calls, and nothing that changes a page", io(() -> {
            Path dir = Files.createTempDirectory("os-prefs");
            try {
                BrowserFlags.prepareProfile(dir);
                JsonValue p = JsonValue.parse(Files.readString(dir.resolve("Default/Preferences")));
                Expect.isFalse(p.get("search").get("suggest_enabled").asBoolean(), "no search suggestions");
                Expect.isFalse(p.get("profile").get("password_manager_leak_detection").asBoolean(), "no password leak checks");
                Expect.isFalse(p.get("spellcheck").get("use_spelling_service").asBoolean(), "no spelling service");
                Expect.isNull(p.get("enable_a_ping"), "pings left alone");
                Expect.isNull(p.get("net"), "prefetching left alone");
                Expect.isNull(p.get("privacy_sandbox"), "a page's ad features left alone");
            } finally { delete(dir); }
        }));

        Harness.test("a profile's own preferences are kept as written, numbers too large for a double included", io(() -> {
            Path dir = Files.createTempDirectory("os-prefs");
            try {
                Files.createDirectories(dir.resolve("Default"));
                Files.writeString(dir.resolve("Default/Preferences"),
                        "{\"browser\":{\"window_placement\":{\"left\":10}},\"id\":12345678901234567890123,\"search\":{\"engine\":\"x\",\"suggest_enabled\":true}}");
                BrowserFlags.prepareProfile(dir);
                String text = Files.readString(dir.resolve("Default/Preferences"));
                Expect.isTrue(text.contains("12345678901234567890123"), "the long number kept as written");
                JsonValue p = JsonValue.parse(text);
                Expect.equal(p.get("browser").get("window_placement").get("left").raw(), "10", "other settings kept");
                Expect.equal(p.get("search").get("engine").asString(), "x", "a setting beside ours kept");
                Expect.isFalse(p.get("search").get("suggest_enabled").asBoolean(), "ours set");
            } finally { delete(dir); }
        }));

        Harness.test("a damaged or linked preferences file is refused and left as it is", io(() -> {
            Path dir = Files.createTempDirectory("os-prefs");
            try {
                Files.createDirectories(dir.resolve("Default"));
                Path prefs = dir.resolve("Default/Preferences");
                for (String bad : List.of("{\"a\":1,\"a\":2}", "{\"a\":1} trailing", "not json", "[1]")) {
                    Files.writeString(prefs, bad);
                    boolean refused = false;
                    try { BrowserFlags.prepareProfile(dir); } catch (java.io.IOException e) { refused = true; }
                    Expect.isTrue(refused, "refused: " + bad);
                    Expect.equal(Files.readString(prefs), bad, "left as it was: " + bad);
                }
                Files.delete(prefs);
                Path elsewhere = Files.createTempFile("os-prefs-target", ".json");
                Files.writeString(elsewhere, "{}");
                Files.createSymbolicLink(prefs, elsewhere);
                boolean refused = false;
                try { BrowserFlags.prepareProfile(dir); } catch (java.io.IOException e) { refused = true; }
                Expect.isTrue(refused, "a linked file is refused");
                Expect.equal(Files.readString(elsewhere), "{}", "the file it points to is not written");
                Files.delete(elsewhere);
            } finally { delete(dir); }
        }));
    }

    private interface Body { void run() throws Exception; }

    private static Runnable io(Body b) {
        return () -> { try { b.run(); } catch (Exception e) { throw new RuntimeException(e); } };
    }

    private static void delete(Path dir) throws java.io.IOException {
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
