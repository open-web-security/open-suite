package osertsuite.engine;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Which of the engine's add-ons are kept between runs. Runs against a throwaway home directory. */
public final class AddonStoreTest {
    private static void addon(String file, String... needs) throws java.io.IOException {
        StringBuilder xml = new StringBuilder("<zapaddon><name>x</name><dependencies><addons>");
        for (String n : needs) xml.append("<addon><id>").append(n).append("</id></addon>");
        xml.append("</addons></dependencies><extensions><extension>a.B<dependencies><addons><addon><id>optional</id></addon></addons></dependencies></extension></extensions></zapaddon>");
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(ZapEngine.addonStore().resolve(file)))) {
            z.putNextEntry(new java.util.zip.ZipEntry("ZapAddOn.xml"));
            z.write(xml.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    public void run() {
        Harness.suite("add-on store");

        Harness.test("an installed add-on is kept in place of its other versions, and can be removed", () -> {
            String home = System.getProperty("user.home");
            try {
                Path tmp = Files.createTempDirectory("osertsuite-addons"), work = Files.createDirectory(tmp.resolve("work"));
                System.setProperty("user.home", tmp.toString());
                try {
                    Expect.equal(ZapEngine.installedAddons(), Set.of(), "none at first");
                    Files.writeString(work.resolve("graphql-alpha-1.zap"), "1");
                    Files.writeString(work.resolve("ZapVersions.xml"), "x");
                    ZapEngine.keepAddons(work, ZapEngine.addonStore());
                    Files.delete(work.resolve("graphql-alpha-1.zap"));
                    Files.writeString(work.resolve("graphql-beta-2.zap"), "2");
                    Files.writeString(work.resolve("graphqlExtra-beta-1.zap"), "3");
                    ZapEngine.keepAddons(work, ZapEngine.addonStore());
                    try (var s = Files.list(ZapEngine.addonStore())) {
                        Expect.equal(s.map(p -> p.getFileName().toString()).sorted().toList(), List.of("graphql-beta-2.zap", "graphqlExtra-beta-1.zap"), "only add-ons, only the newest");
                    }
                    try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(ZapEngine.addonStore().resolve("jwt-alpha-1.0.3.zap")))) {
                        z.putNextEntry(new java.util.zip.ZipEntry("ZapAddOn.xml"));
                        z.write("<zapaddon><ascanrules><ascanrule>a.B</ascanrule></ascanrules><pscanrules><pscanrule>c</pscanrule><pscanrule>d</pscanrule></pscanrules></zapaddon>".getBytes());
                    }
                    Expect.equal(java.util.Arrays.toString(ZapEngine.addonChecks("jwt")), "[1, 2]", "the checks an add-on brings");
                    Expect.isNull(ZapEngine.addonChecks("none"), "nothing for one not installed");
                    Files.delete(ZapEngine.addonStore().resolve("jwt-alpha-1.0.3.zap"));
                    Expect.equal(ZapEngine.removeAddon("graphql"), Set.of(), "nothing was installed for it");
                    Expect.equal(ZapEngine.installedAddons(), Set.of("graphqlExtra"), "only the one asked for goes");
                    // A file from disk is kept only if it is named and built as an add-on.
                    Path bad = Files.writeString(tmp.resolve("notes.zap"), "x"), notZip = Files.writeString(tmp.resolve("thing-beta-1.zap"), "x");
                    for (Path p : List.of(bad, notZip)) {
                        boolean refused = false;
                        try { ZapEngine.importAddon(p); } catch (java.io.IOException e) { refused = true; }
                        Expect.isTrue(refused, p.getFileName() + " is refused");
                    }
                    Files.createDirectories(tmp.resolve("in"));
                    Path good = tmp.resolve("in").resolve("mine-release-2.0.1.zap");
                    try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(good))) {
                        z.putNextEntry(new java.util.zip.ZipEntry("ZapAddOn.xml"));
                        z.write("<zapaddon/>".getBytes());
                    }
                    Expect.equal(ZapEngine.importAddon(good), "mine", "a real one is kept, by its identifier");
                    Expect.equal(ZapEngine.addonVersion("mine"), "2.0.1", "its version is its file's");
                    Expect.equal(ZapEngine.removeAddon("mine"), Set.of(), "and goes again");
                    // What was installed for an add-on goes with it, unless another add-on needs it too.
                    addon("sequence-beta-10.zap", "exim", "network", "shared");
                    addon("exim-beta-1.zap", "commonlib", "deep");
                    addon("deep-beta-1.zap");
                    addon("shared-beta-1.zap");
                    addon("other-beta-1.zap", "shared");
                    Expect.equal(ZapEngine.needs("sequence"), Set.of("exim", "network", "optional", "shared"), "what an add-on says it needs, for the whole of it or for one part");
                    Expect.equal(ZapEngine.removeAddon("sequence"), Set.of("deep", "exim"), "its own needs go, and theirs");
                    Expect.equal(ZapEngine.installedAddons(), Set.of("graphqlExtra", "other", "shared"), "what another add-on needs stays");
                } finally {
                    System.setProperty("user.home", home);
                    try (var all = Files.walk(tmp)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
                }
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
        });
    }
}
