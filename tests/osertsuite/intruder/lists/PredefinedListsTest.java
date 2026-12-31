package osertsuite.intruder.lists;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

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

        Harness.test("the lists come in the order the index names them, the quick fuzzing list first", () -> {
            List<String> names = PredefinedLists.standard().entries().stream().map(PredefinedLists.Entry::name).toList();
            Expect.equal(names.subList(0, 8), List.of("Fuzzing - quick", "Fuzzing - full", "Usernames", "Passwords", "Short words", "a-z", "A-Z", "0-9"),
                    "the first eight");
            Expect.equal(names.size(), all().size(), "every list once");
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
            File[] files = new File("src/osertsuite/intruder/lists").listFiles((d, n) -> n.endsWith(".txt") && !n.equals("index.txt") && !n.startsWith("LICENSE"));
            Expect.notNull(files, "the lists folder is read from the project root, where the tests run");
            for (File f : files) Expect.isTrue(indexed.contains(f.getName()), f.getName() + " is in the index");
        });

        Harness.test("every list taken from SecLists says so, and its licence and credit are kept with it", () -> {
            int taken = 0;
            for (PredefinedLists.Entry e : all()) if (e.description().contains("SecLists")) taken++;
            Expect.equal(taken, 4, "the four long lists");
            try {
                String licence = java.nio.file.Files.readString(java.nio.file.Path.of("src/osertsuite/intruder/lists/LICENSE-SecLists.txt"));
                Expect.isTrue(licence.contains("MIT License") && licence.contains("Daniel Miessler") && licence.contains("Permission is hereby granted"), "the MIT licence and its copyright line");
                String credits = java.nio.file.Files.readString(java.nio.file.Path.of("CREDITS.md"));
                Expect.isTrue(credits.contains("SecLists") && credits.contains("Directories - long"), "CREDITS.md names SecLists and what is taken");
            } catch (java.io.IOException ex) { throw new RuntimeException(ex); }
        });

        Harness.test("a long list is longer than its short one and holds its most common entries first", () -> {
            java.util.Map<String, PredefinedLists.Entry> byName = new java.util.HashMap<>();
            for (PredefinedLists.Entry e : all()) byName.put(e.name(), e);
            for (String[] pair : new String[][]{{"Directories - short", "Directories - long"}, {"Filenames - short", "Filenames - long"},
                    {"Extensions - short", "Extensions - long"}, {"Form field names - short", "Form field names - long"}})
                if (byName.containsKey(pair[0])) Expect.isTrue(byName.get(pair[1]).items().size() > byName.get(pair[0]).items().size(), pair[1] + " is longer than " + pair[0]);
            Expect.isTrue(byName.get("Extensions - long").items().stream().noneMatch(x -> x.startsWith(".")), "extensions have no leading dot, as in the short list");
            java.util.List<String> order = new java.util.ArrayList<>();
            for (PredefinedLists.Entry e : all()) order.add(e.name());
            for (String[] pair : new String[][]{{"Directories - short", "Directories - long"}, {"Filenames - short", "Filenames - long"},
                    {"Extensions - short", "Extensions - long"}, {"Form field names - short", "Form field names - long"}})
                Expect.equal(order.indexOf(pair[1]), order.indexOf(pair[0]) + 1, pair[1] + " comes right after " + pair[0]);
            for (String name : new String[]{"Directories - long", "Filenames - long", "Extensions - long", "Form field names - long"})
                for (String item : byName.get(name).items())
                    Expect.isTrue(item.codePoints().noneMatch(c -> (c >= 0x200B && c <= 0x200F) || (c >= 0x202A && c <= 0x202E) || (c >= 0x2066 && c <= 0x2069) || c == 0xFEFF),
                            name + " has no invisible characters");
        });

        Harness.test("the well-known lists hold what their names say", () -> {
            java.util.Map<String, PredefinedLists.Entry> byName = new java.util.HashMap<>();
            for (PredefinedLists.Entry e : all()) byName.put(e.name(), e);
            Expect.equal(byName.get("Numbers 0-99").items().size(), 100, "a hundred numbers");
            Expect.equal(byName.get("0-9").items().size(), 10, "ten digits");
            Expect.equal(byName.get("a-z").items().size(), 26, "26 letters");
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
