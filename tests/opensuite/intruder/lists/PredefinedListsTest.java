package opensuite.intruder.lists;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Tests the bundled payload lists: every one is in the index, readable, and a payload once. */
public final class PredefinedListsTest {

    private static List<PredefinedLists.Entry> all() {
        return PredefinedLists.standard().groups().stream().flatMap(g -> g.entries().stream()).toList();
    }

    public void run() {
        Harness.suite("predefined payload lists");

        Harness.test("the lists come in groups, in the order the index names them, each with entries", () -> {
            List<PredefinedLists.Group> groups = PredefinedLists.standard().groups();
            Expect.isTrue(groups.size() >= 4, "several groups: " + groups.size());
            Expect.equal(groups.get(0).name(), "Words and numbers", "the first group");
            for (PredefinedLists.Group g : groups) Expect.isFalse(g.entries().isEmpty(), g.name() + " has lists");
        });

        Harness.test("every list has a name, a description and payloads, each payload once and none blank", () -> {
            Set<String> names = new HashSet<>(), ids = new HashSet<>();
            for (PredefinedLists.Entry e : all()) {
                Expect.isTrue(ids.add(e.id()), "id once: " + e.id());
                Expect.isTrue(names.add(e.name()), "name once: " + e.name());
                Expect.isFalse(e.name().isBlank() || e.description().isBlank(), e.id() + " is described");
                Expect.isFalse(e.items().isEmpty(), e.id() + " has payloads");
                Expect.equal(new HashSet<>(e.items()).size(), e.items().size(), e.id() + " holds a payload once");
                for (String p : e.items()) Expect.isFalse(p.isBlank() || p.indexOf('\r') >= 0 || p.indexOf('\n') >= 0, e.id() + " has a clean line: [" + p + "]");
            }
        });

        Harness.test("no payload file lies unused beside the index", () -> {
            Set<String> indexed = new HashSet<>();
            for (PredefinedLists.Entry e : all()) indexed.add(e.id() + ".txt");
            File[] files = new File("src/opensuite/intruder/lists").listFiles((d, n) -> n.endsWith(".txt") && !n.equals("index.txt") && !n.startsWith("LICENSE"));
            Expect.notNull(files, "the lists folder is read from the project root, where the tests run");
            for (File f : files) Expect.isTrue(indexed.contains(f.getName()), f.getName() + " is in the index");
        });

        Harness.test("every list taken from SecLists says so, and its licence and credit are kept with it", () -> {
            int taken = 0;
            for (PredefinedLists.Entry e : all()) if (e.description().contains("SecLists")) taken++;
            Expect.isTrue(taken >= 9, "the long lists: " + taken);
            try {
                String licence = java.nio.file.Files.readString(java.nio.file.Path.of("src/opensuite/intruder/lists/LICENSE-SecLists.txt"));
                Expect.isTrue(licence.contains("MIT License") && licence.contains("Daniel Miessler") && licence.contains("Permission is hereby granted"), "the MIT licence and its copyright line");
                String credits = java.nio.file.Files.readString(java.nio.file.Path.of("CREDITS.md"));
                Expect.isTrue(credits.contains("SecLists") && credits.contains("Directories - long"), "CREDITS.md names SecLists and what is taken");
            } catch (java.io.IOException ex) { throw new RuntimeException(ex); }
        });

        Harness.test("a long list is longer than its short one and holds its most common entries first", () -> {
            java.util.Map<String, PredefinedLists.Entry> byName = new java.util.HashMap<>();
            for (PredefinedLists.Entry e : all()) byName.put(e.name(), e);
            for (String[] pair : new String[][]{{"Directories - short", "Directories - long"}, {"Filenames - short", "Filenames - long"},
                    {"Extensions - short", "Extensions - long"}, {"Form field names - short", "Form field names - long"}, {"Local files - Linux", "Local files - Linux (long)"},
                    {"Passwords - top 1,000", "Passwords - top 10,000"}})
                if (byName.containsKey(pair[0])) Expect.isTrue(byName.get(pair[1]).items().size() > byName.get(pair[0]).items().size(), pair[1] + " is longer than " + pair[0]);
            Expect.equal(byName.get("Passwords - top 1,000").items().get(0), "password", "the most used first");
            Expect.isTrue(byName.get("Passwords - top 10,000").items().subList(0, 1000).equals(byName.get("Passwords - top 1,000").items()), "the top 1,000 is the start of the top 10,000");
            Expect.isTrue(byName.get("Extensions - long").items().stream().noneMatch(x -> x.startsWith(".")), "extensions have no leading dot, as in the short list");
            Expect.isTrue(byName.get("Local files - Linux (long)").items().contains("/etc/passwd"), "Linux files");
        });

        Harness.test("the well-known lists hold what their names say", () -> {
            java.util.Map<String, PredefinedLists.Entry> byName = new java.util.HashMap<>();
            for (PredefinedLists.Entry e : all()) byName.put(e.name(), e);
            Expect.equal(byName.get("Numbers 0-99").items().size(), 100, "a hundred numbers");
            Expect.equal(byName.get("Numbers 0-9").items().size(), 10, "ten digits");
            Expect.equal(byName.get("Lowercase letters").items().size(), 26, "26 letters");
            Expect.equal(byName.get("HTTP methods").items().size(), 9, "nine methods");
            for (String w : byName.get("3 letter words").items()) Expect.equal(w.length(), 3, "three letters: " + w);
            for (String w : byName.get("4 letter words").items()) Expect.equal(w.length(), 4, "four letters: " + w);
            Expect.isTrue(byName.get("Fuzzing - template injection").items().contains("{{7*7}}"), "template probes are arithmetic");
            Expect.isTrue(byName.get("Fuzzing - path traversal").items().stream().allMatch(p -> p.contains("passwd") || p.contains("win.ini") || p.contains("environ") || p.contains("version") || p.contains("hosts") || p.contains("issue")), "traversal probes read a file that shows the flaw and change nothing");
            Expect.isTrue(byName.get("Fuzzing - out of band").items().stream().allMatch(p -> p.contains("{domain}")), "every out of band payload names the Collaborator address");
            Expect.isTrue(byName.get("Fuzzing - full").items().size() > byName.get("Fuzzing - quick").items().size(), "full is larger than quick");
            Expect.isTrue(byName.get("Local files - Linux").items().contains("/etc/passwd"), "Linux files");
            Expect.isTrue(byName.get("Local files - Windows").items().stream().anyMatch(s -> s.endsWith("win.ini")), "Windows files");
        });
    }
}
