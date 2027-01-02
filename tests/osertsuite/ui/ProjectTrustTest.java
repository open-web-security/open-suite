package osertsuite.ui;

import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.LinkedHashMap;
import java.util.Map;

/** Settings > Suite > Startup behavior > Unrecognized project files. */
public final class ProjectTrustTest {

    public void run() {
        Harness.suite("project file trust");

        Harness.test("an untrusted file brings only what describes the project", () -> {
            Map<String, String> saved = new LinkedHashMap<>();
            saved.put("project.bodyCapKb", "64");
            saved.put("proxy.logOutOfScope", "false");
            saved.put("rest.running", "true");
            saved.put("rest.noKey", "true");
            saved.put("temp.dir", "/somewhere/else");
            saved.put("browser.binary", "/tmp/not-a-browser");
            saved.put("hotkey.Send to Repeater", "Ctrl+Q");
            Map<String, String> kept = StateIO.harmless(saved);
            Expect.isTrue(kept.size() == 2 && kept.containsKey("project.bodyCapKb") && kept.containsKey("proxy.logOutOfScope"), "kept " + kept.keySet());
        });

        Harness.test("a file is trusted when saved here, when trust is the default, or when the owner says so", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            String before = s.get(StateIO.INSTALL_ID, "");
            try {
                Map<String, String> foreign = new LinkedHashMap<>();
                foreign.put(StateIO.INSTALL_ID, "someone-else");
                Expect.isTrue(StateIO.trusted(ctx, foreign), "trusting is the default");
                s.setBool(StateIO.ALWAYS_TRUST, false);
                Expect.isTrue(!StateIO.trusted(ctx, foreign), "another installation's file");
                Expect.isTrue(!StateIO.trusted(ctx, new LinkedHashMap<>()), "a file with no mark at all");
                Map<String, String> ours = new LinkedHashMap<>();
                ours.put("proxy.listeners", "127.0.0.1:8080");
                ours.put(StateIO.INSTALL_ID, StateIO.mark(s, ours));
                Expect.isTrue(StateIO.trusted(ctx, ours), "our own file");
                // Our mark copied onto settings it was not made for: not ours.
                Map<String, String> forged = new LinkedHashMap<>(ours);
                forged.put("proxy.listeners", "0.0.0.0:8080");
                Expect.isFalse(StateIO.trusted(ctx, forged), "a copied mark does not vouch for other settings");
                Map<String, String> plain = new LinkedHashMap<>();
                plain.put(StateIO.INSTALL_ID, StateIO.installId(s));
                Expect.isFalse(StateIO.trusted(ctx, plain), "the bare installation id is not a mark");
            } finally {
                s.remove(StateIO.ALWAYS_TRUST);
                if (before.isEmpty()) s.remove(StateIO.INSTALL_ID); else s.set(StateIO.INSTALL_ID, before);
                osertsuite.core.HttpClient.setGate(null);
            }
        });

        Harness.test("the tools are told whether the file they are put back from is trusted", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            try {
                for (boolean trust : new boolean[]{false, true}) {
                    s.setBool(StateIO.ALWAYS_TRUST, trust);
                    StateIO.applySettings(ctx, new LinkedHashMap<>(Map.of(StateIO.INSTALL_ID, "of another installation")), null);
                    Expect.equal(ctx.projectTrusted(), trust, "with trust as the default: " + trust);
                }
            } finally {
                StateIO.closeProject(ctx);
                s.remove(StateIO.ALWAYS_TRUST);
                osertsuite.core.HttpClient.setGate(null);
            }
        });

        Harness.test("a block travels with the project only while its override switch is on", () -> {
            java.util.Map<String, String> all = new java.util.LinkedHashMap<>();
            all.put("socks.host", "10.0.0.1");
            all.put("socks.overrideProject", "true");
            all.put("upstream.proxies", "a\tb");
            all.put("auth.platform.rows", "row");
            all.put("auth.overrideProject", "false");
            all.put("tls.client.rows", "cert");
            all.put("tls.min", "TLSv1.2");
            all.put("project.name", "p");
            java.util.Map<String, String> kept = StateIO.projectSettings(all);
            Expect.equal(kept.get("socks.host"), "10.0.0.1", "overridden block kept");
            Expect.isFalse(kept.containsKey("upstream.proxies"), "no switch: left out");
            Expect.isFalse(kept.containsKey("auth.platform.rows"), "switch off: left out");
            Expect.isFalse(kept.containsKey("tls.client.rows"), "client certificates left out");
            Expect.equal(kept.get("tls.min"), "TLSv1.2", "the rest of TLS is not an overridable block");
            Expect.equal(kept.get("project.name"), "p", "project settings kept");
            Expect.isTrue(StateIO.projectSettings(null).isEmpty(), "nothing in, nothing out");
        });

        Harness.test("a trusted file brings project settings only: user settings stay with the installation", () -> {
            java.util.Map<String, String> all = new java.util.LinkedHashMap<>();
            // What a project owns.
            all.put("project.bodyCapKb", "64");
            all.put("scope.outOfScope.mode", "drop");
            all.put("proxy.logOutOfScope", "false");
            all.put("repeater.follow", "always");
            all.put("http.http2", "true");
            all.put("timeout.connect", "30");
            all.put("dns.overrides", "example.test\t127.0.0.1");
            all.put("tls.verifyUpstream", "false");
            all.put("tasks.autostart", "true");
            all.put(StateIO.INSTALL_ID, "someone");
            // What belongs to the installation.
            String[] theirs = { "rest.running", "rest.url", "rest.noKey", "rest.keys", "browser.noSandbox", "browser.relaxSecurity",
                    "browser.dataFolder", "browser.logFolder", "perf.logDir", "temp.dir", "startup.trustProjects", "startup.pauseTasks",
                    "suite.noConfirmClose", "updates.channel", "backup.auto", "logging.proxy.requests", "logging.proxy.requests.file",
                    "tls.ca.rows", "tls.java.disableSni", "proxy.intercept.startup", "ui.theme", "editor.font", "render.allowHttp",
                    "hotkey.Send to Repeater", "intruder.threads", "a.setting.nobody.has.thought.of" };
            for (String k : theirs) all.put(k, "x");
            java.util.Map<String, String> kept = StateIO.projectSettings(all);
            for (String k : theirs) Expect.isFalse(kept.containsKey(k), k + " stays with the installation");
            for (String k : new String[]{ "project.bodyCapKb", "scope.outOfScope.mode", "proxy.logOutOfScope", "repeater.follow", "http.http2",
                    "timeout.connect", "dns.overrides", "tls.verifyUpstream", "tasks.autostart", StateIO.INSTALL_ID })
                Expect.isTrue(kept.containsKey(k), k + " travels with the project");
        });

        Harness.test("Load and Save settings take only their own kind, and never the installation's mark or secret", () -> {
            Map<String, String> file = new LinkedHashMap<>();
            file.put("rest.running", "true");
            file.put("rest.noKey", "true");
            file.put("browser.noSandbox", "true");
            file.put("startup.trustProjects", "true");
            file.put("tls.ca.rows", "evil");
            file.put("timeout.connect", "30");
            file.put("project.bodyCapKb", "64");
            file.put(StateIO.INSTALL_ID, "x");
            file.put(StateIO.INSTALL_SECRET, "00");
            Map<String, String> project = SettingsDialog.settingsOfKind(file, "project");
            Expect.equal(String.join(",", project.keySet()), "timeout.connect,project.bodyCapKb", "a project settings file brings project settings only");
            Map<String, String> user = SettingsDialog.settingsOfKind(file, "user");
            Expect.isFalse(user.containsKey("timeout.connect") || user.containsKey(StateIO.INSTALL_ID) || user.containsKey(StateIO.INSTALL_SECRET),
                    "a user settings file brings no project settings, mark or secret: " + user.keySet());
            Expect.equal(String.join(",", user.keySet()), "", "and none of these: each decides what is trusted or run here");
        });

        Harness.test("a settings file of either kind carries ordinary settings, and nothing that decides trust, runs code or names a place on this computer", () -> {
            Map<String, String> file = new LinkedHashMap<>();
            String pin = osertsuite.script.EnabledScripts.key(osertsuite.script.ScriptKind.FILTER);
            String[] held = {pin, osertsuite.script.EnabledScripts.key(osertsuite.script.ScriptKind.SCAN_CHECK), "ext.jython", "ext.jruby", "ext.javaLibs", "ext.pythonModules",
                    "rest.running", "rest.noKey", "rest.url", "rest.keys", "startup.trustProjects", "browser.noSandbox", "browser.relaxSecurity", "render.allowHttp",
                    "tls.ca.rows", "tls.java.disableSni", "logging.proxy.file", "browser.dataFolder", "browser.logFolder", "perf.logDir", "temp.dir",
                    StateIO.INSTALL_ID, StateIO.INSTALL_SECRET};
            for (String k : held) file.put(k, "x");
            file.put("editor.fontSize", "14");
            file.put("ui.theme", "dark");
            file.put("scope.include", "http://a.test/");
            for (String k : held) Expect.isFalse(StateIO.fromAFile(k), k + " is not for a file to set");
            for (String k : new String[]{"intruder.lists.dir", "a.logFile", "a.b.path", "a.someFolder"}) Expect.isFalse(StateIO.fromAFile(k), k + " names a place");
            for (String k : new String[]{"ui.profile", "http.followRedir", "editor.font", "a.filePattern", "a.pathStyle"}) Expect.isTrue(StateIO.fromAFile(k), k + " only looks like one");
            Expect.equal(String.join(",", SettingsDialog.settingsOfKind(file, "user").keySet()), "editor.fontSize,ui.theme", "a user settings file: ordinary user settings only");
            Expect.equal(String.join(",", SettingsDialog.settingsOfKind(file, "project").keySet()), "scope.include", "a project settings file: project settings only");
        });

        Harness.test("a script a project carries stays off whatever a settings file says about it", () -> {
            String script = "System.setProperty(\"osertsuite.test.settingsFilePin\", \"ran\");\nreturn true;";
            String sha = osertsuite.script.ScriptCompiler.sha256(script);
            String key = osertsuite.script.EnabledScripts.key(osertsuite.script.ScriptKind.FILTER);
            Map<String, String> file = new LinkedHashMap<>();
            file.put(key, "Applied filter " + sha.substring(0, 16) + "\t" + sha.substring(0, 32));   // the pin this installation would write for that very script
            Settings settings = new Settings();
            settings.remove(key);
            try {
                for (Map.Entry<String, String> e : SettingsDialog.settingsOfKind(file, "user").entrySet()) settings.set(e.getKey(), e.getValue());   // what Load user settings does
                osertsuite.proxy.HistoryFilter shipped = new osertsuite.proxy.HistoryFilter();
                shipped.scriptMode = true;
                shipped.script = script;
                osertsuite.proxy.HistoryFilter opened = new osertsuite.proxy.HistoryFilter();
                Expect.isFalse(opened.copyFromProject(shipped, settings), "the project's script is not allowed");
                opened.test(new osertsuite.core.LogEntry("proxy", new osertsuite.core.HttpService("example.test", 80, false),
                        new osertsuite.core.HttpMessage(osertsuite.core.Bytes.bytes("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n"))));
                Expect.equal(System.getProperty("osertsuite.test.settingsFilePin", "no"), "no", "and it did not run");
            } finally {
                settings.remove(key);
                System.clearProperty("osertsuite.test.settingsFilePin");
            }
        });

        Harness.test("closing a project takes its settings out of the user's store and puts the user's own back", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            StateIO.closeProject(ctx);   // any project an earlier test opened
            s.set("project.bodyCapKb", "10");
            s.remove("timeout.connect");
            s.set("ui.theme", "mine");
            try {
                Map<String, String> file = new LinkedHashMap<>();
                file.put("project.bodyCapKb", "99");
                file.put("timeout.connect", "45");
                file.put(StateIO.INSTALL_ID, "x");
                StateIO.applySettings(ctx, file, null);
                Expect.equal(s.get("project.bodyCapKb", ""), "99", "the project's value while it is open");
                Expect.equal(s.get("timeout.connect", ""), "45", "a setting the user never had");
                s.set("repeater.follow", "always");   // changed while the project was open
                StateIO.closeProject(ctx);
                Expect.equal(s.get("project.bodyCapKb", ""), "10", "the user's own value is back");
                Expect.equal(s.get("timeout.connect", "unset"), "unset", "the project's own setting is gone");
                Expect.equal(s.get("repeater.follow", "unset"), "unset", "a project setting changed in the project goes with it");
                Expect.equal(s.get("ui.theme", ""), "mine", "user settings are untouched");
            } finally {
                StateIO.closeProject(ctx);
                for (String k : new String[]{ "project.bodyCapKb", "timeout.connect", "ui.theme", "repeater.follow" }) s.remove(k);
            }
        });

        Harness.test("opening a trusted file leaves the REST API and other user settings as they were", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            java.util.Map<String, String> file = new java.util.LinkedHashMap<>();
            file.put("rest.running", "true");
            file.put("rest.noKey", "true");
            file.put("rest.url", "http://0.0.0.0:1337");
            file.put("perf.logDir", "/somewhere/else");
            file.put("project.bodyCapKb", "77");
            String capBefore = s.get("project.bodyCapKb", "");
            try {
                s.restore(StateIO.projectSettings(file));
                Expect.equal(s.get("rest.running", "unset"), "unset", "the REST API is not switched on");
                Expect.equal(s.get("rest.noKey", "unset"), "unset", "nor made to run without a key");
                Expect.equal(s.get("rest.url", "unset"), "unset", "nor given an address");
                Expect.equal(s.get("perf.logDir", "unset"), "unset", "no folder on this disk is named");
                Expect.equal(s.get("project.bodyCapKb", ""), "77", "the project's own setting is taken");
            } finally {
                if (capBefore.isEmpty()) s.remove("project.bodyCapKb"); else s.set("project.bodyCapKb", capBefore);
                osertsuite.core.HttpClient.setGate(null);
            }
        });

        Harness.test("a saved project file holds no user settings, and opening it brings none", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            String[] users = { "rest.noKey", "rest.url", "perf.logDir", "temp.dir", "browser.noSandbox" };
            java.util.Map<String, String> before = new java.util.LinkedHashMap<>();
            for (String k : users) before.put(k, s.get(k, null));
            before.put("project.bodyCapKb", s.get("project.bodyCapKb", null));
            java.io.File f = null;
            try {
                for (String k : users) s.set(k, "from-the-saving-installation");
                s.set("project.bodyCapKb", "77");
                f = java.nio.file.Files.createTempFile("osertsuite-trust", ".osertsuite").toFile();
                StateIO.save(ctx, f);
                // The opening installation has none of these set.
                for (String k : users) s.remove(k);
                s.remove("project.bodyCapKb");
                SuiteContext back = new SuiteContext();
                StateIO.restore(back, f);
                for (String k : users) Expect.equal(back.settings().get(k, "unset"), "unset", k + " did not come out of the file");
                Expect.equal(back.settings().get("project.bodyCapKb", "unset"), "77", "the project's own setting did");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                for (java.util.Map.Entry<String, String> e : before.entrySet()) {
                    if (e.getValue() == null) s.remove(e.getKey()); else s.set(e.getKey(), e.getValue());
                }
                if (f != null) f.delete();
                osertsuite.core.HttpClient.setGate(null);
            }
        });

        Harness.test("extension settings stay with the computer, whatever else a project file carries", () -> {
            java.util.Map<String, String> all = new java.util.LinkedHashMap<>();
            all.put(osertsuite.extensions.ExtensionLoader.JAVA_LIBS, "/home/someone/jars");
            all.put("ext.jython", "/home/someone/jython-standalone.jar");
            all.put("ext.reloadOnStartup", "true");
            all.put("project.name", "p");
            all.put("http.timeout", "30");
            java.util.Map<String, String> kept = StateIO.projectSettings(all);
            Expect.isFalse(kept.containsKey(osertsuite.extensions.ExtensionLoader.JAVA_LIBS),
                    "the library folder is not written into a project file");
            Expect.isTrue(kept.keySet().stream().noneMatch(k -> k.startsWith("ext.")),
                    "nor any other extension setting: " + kept.keySet());
            Expect.equal(kept.get("project.name"), "p", "the project's own settings still travel");
            Expect.equal(kept.get("http.timeout"), "30", "and the suite's");
        });
    }
}
