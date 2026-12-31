package osertsuite.script;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

/** The library folder: what is in it, and a cheap way to tell that it changed. */
public final class ScriptLibraryTest {

    private static void write(Path dir, String name, String text, long modified) {
        try {
            Path f = dir.resolve(name + ".java");
            Files.writeString(f, text);
            Files.setLastModifiedTime(f, FileTime.fromMillis(modified));
        } catch (IOException e) { throw new AssertionError(e); }
    }

    public void run() {
        Harness.suite("script library");

        Harness.test("a missing folder is an empty library", () -> {
            ScriptLibrary lib = new ScriptLibrary(Path.of(System.getProperty("java.io.tmpdir"), "no-such-folder-" + System.nanoTime()));
            Expect.equal(lib.entries().size(), 0, "no entries");
            Expect.equal(lib.scripts().size(), 0, "no scripts");
        });

        Harness.test("entries are the java files by name, with their text readable", () -> {
            try {
                Path dir = Files.createTempDirectory("lib-");
                write(dir, "b", "two", 2000);
                write(dir, "a", "one", 1000);
                Files.writeString(dir.resolve("notes.txt"), "not a script");
                ScriptLibrary lib = new ScriptLibrary(dir);
                Expect.equal(lib.entries().stream().map(ScriptLibrary.Entry::name).toList(), List.of("a", "b"), "sorted, scripts only");
                Expect.equal(lib.entries().get(0).modified(), 1000L, "modified");
                Expect.equal(lib.scripts().get("b"), "two", "text");
            } catch (IOException e) { throw new AssertionError(e); }
        });

        Harness.test("the stamp changes when a script is added, written or removed, and not otherwise", () -> {
            try {
                Path dir = Files.createTempDirectory("lib-");
                write(dir, "a", "one", 1000);
                ScriptLibrary lib = new ScriptLibrary(dir);
                long first = lib.stamp();
                Expect.equal(lib.stamp(), first, "unchanged");
                write(dir, "b", "two", 1000);
                long added = lib.stamp();
                Expect.isTrue(added != first, "added");
                write(dir, "b", "two", 2000);
                long written = lib.stamp();
                Expect.isTrue(written != added, "written later");
                write(dir, "b", "longer text", 2000);
                Expect.isTrue(lib.stamp() != written, "a different size");
                Files.delete(dir.resolve("b.java"));
                Expect.equal(lib.stamp(), first, "removed again: as it was");
            } catch (IOException e) { throw new AssertionError(e); }
        });
    }
}
