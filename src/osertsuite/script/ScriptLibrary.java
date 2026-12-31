package osertsuite.script;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The scripts of one kind in the library folder: their names, files and text. */
public final class ScriptLibrary {

    /** One script file: its name (the file name without {@code .java}), where it is, and when and how large it was last. */
    public record Entry(String name, Path file, long modified, long size) {}

    private final Path dir;

    public ScriptLibrary(Path dir) { this.dir = dir; }

    /** The script files, by name. A missing folder or a file that went away while it was listed gives fewer, not an error. */
    public List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (var ds = Files.newDirectoryStream(dir, "*.java")) {
            for (Path p : ds) {
                try {
                    out.add(new Entry(p.getFileName().toString().replaceAll("\\.java$", ""), p,
                            Files.getLastModifiedTime(p).toMillis(), Files.size(p)));
                } catch (IOException | RuntimeException ignored) { /* changed or removed while listed: skip it */ }
            }
        } catch (IOException ignored) { /* the folder went away */ }
        out.sort((a, b) -> a.name().compareTo(b.name()));
        return out;
    }

    /** Every script's text, by name. */
    public Map<String, String> scripts() {
        Map<String, String> out = new TreeMap<>();
        for (Entry e : entries()) {
            try { out.put(e.name(), Files.readString(e.file(), StandardCharsets.UTF_8)); }
            catch (IOException | RuntimeException ignored) { /* changed or removed while read: skip it */ }
        }
        return out;
    }

    /** A number that changes when a script is added, removed or written: cheap to ask, with no file read. */
    public long stamp() {
        long h = 17;
        for (Entry e : entries()) h = 31 * (31 * (31 * h + e.name().hashCode()) + e.modified()) + e.size();
        return h;
    }
}
