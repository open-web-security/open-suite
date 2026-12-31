package osertsuite.intruder.lists;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * The bundled payload lists of the "Add from list" chooser, read once from the files beside this class.
 * {@code index.txt} names each list (id, group, name, description, separated by |) and says where its payloads
 * are: the text file {@code <id>.txt}, one payload a line, a payload once. Nothing in it changes after it is built.
 */
public final class PredefinedLists {

    /** One list: what the chooser calls it, what it is for, and its payloads in order. */
    public record Entry(String id, String name, String description, List<String> items) {
        public Entry { items = List.copyOf(items); }
    }

    /** The lists that belong together under one heading of the chooser. */
    public record Group(String name, List<Entry> entries) {
        public Group { entries = List.copyOf(entries); }
    }

    private final List<Group> groups;
    private final List<Entry> entries;

    private PredefinedLists(List<Group> groups, List<Entry> entries) { this.groups = List.copyOf(groups); this.entries = List.copyOf(entries); }

    private static final class Holder {
        static final PredefinedLists STANDARD = load();
    }

    /** The bundled lists. */
    public static PredefinedLists standard() { return Holder.STANDARD; }

    /** The groups, in the order the index first names them. */
    public List<Group> groups() { return groups; }

    /** Every list, in the order the index names them: the order the chooser offers them in. */
    public List<Entry> entries() { return entries; }

    private static PredefinedLists load() {
        Map<String, List<Entry>> byGroup = new LinkedHashMap<>();
        List<Entry> inOrder = new ArrayList<>();
        for (String raw : lines("index.txt")) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] part = line.split("\\|", 4);
            if (part.length < 3) throw new IllegalStateException("a line of the payload list index is not id|group|name|description: " + line);
            Entry e = new Entry(part[0].strip(), part[2].strip(), part.length > 3 ? part[3].strip() : "", payloads(part[0].strip()));
            byGroup.computeIfAbsent(part[1].strip(), g -> new ArrayList<>()).add(e);
            inOrder.add(e);
        }
        List<Group> out = new ArrayList<>();
        byGroup.forEach((name, entries) -> out.add(new Group(name, entries)));
        return new PredefinedLists(out, inOrder);
    }

    /** The payloads of a list: each line but a blank one, each once, as written. */
    private static List<String> payloads(String id) {
        LinkedHashSet<String> once = new LinkedHashSet<>();
        for (String line : lines(id + ".txt")) if (!line.isBlank()) once.add(line);
        return new ArrayList<>(once);
    }

    private static List<String> lines(String resource) {
        try (InputStream in = PredefinedLists.class.getResourceAsStream(resource)) {
            if (in == null) throw new IllegalStateException("the payload list file " + resource + " is missing");
            return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)).lines().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
