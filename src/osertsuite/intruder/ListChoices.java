package osertsuite.intruder;

import osertsuite.intruder.lists.PredefinedLists;
import osertsuite.intruder.sqli.SqlCatalogue;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntFunction;

/**
 * What the "Add from list" chooser offers: the built-in lists in one run, or the text files of the user's folder, then the
 * SQL injection lists. It builds rows and knows nothing of Swing, so the panel only shows them.
 */
final class ListChoices {
    private ListChoices() { }

    /**
     * One row of the chooser. {@code items} gives the first n payloads of the list; a row that adds nothing
     * (the first, a header) has none. {@code warns} asks the panel to show the detection note, and {@code note}, when there is one, says what to do before the payloads are used.
     */
    record Choice(String name, IntFunction<String[]> items, boolean warns, String note) {
        Choice(String name, IntFunction<String[]> items, boolean warns) { this(name, items, warns, null); }

        static Choice row(String name) { return new Choice(name, null, false); }

        boolean adds() { return items != null; }
    }

    /** The row the chooser rests on. */
    static final String FIRST_ROW = "Add from list...";

    /** The header row above the SQL injection lists. */
    static final String SQL_HEADER = "SQL injection detection";

    /**
     * The rows: the first row, then the built-in lists or the text files of {@code customDir} when there is one,
     * then the header and the SQL injection lists of {@code sql}.
     */
    static List<Choice> offered(File customDir, SqlCatalogue sql) { return offered(customDir, sql, PredefinedLists.standard()); }

    static List<Choice> offered(File customDir, SqlCatalogue sql, PredefinedLists lists) {
        List<Choice> out = new ArrayList<>();
        out.add(Choice.row(FIRST_ROW));
        if (customDir != null && customDir.isDirectory()) {
            File[] found = customDir.listFiles(f -> f.isFile() && !f.isHidden());
            if (found != null) {
                Arrays.sort(found);
                for (File f : found)
                    out.add(new Choice(f.getName().replaceFirst("\\.(txt|lst|list)$", ""), n -> first(read(f), n), false));
            }
        } else {
            for (PredefinedLists.Entry e : lists.entries()) {
                String[] items = e.items().toArray(new String[0]);
                out.add(new Choice(e.name(), n -> first(items, n), false, placeholderNote(e.items())));
            }
        }
        out.add(Choice.row(SQL_HEADER));
        for (SqlCatalogue.NamedList l : sql.lists())
            out.add(new Choice(l.name(), n -> l.items(n).toArray(new String[0]), true));
        return out;
    }

    /** What to do about the placeholders a list holds ({base} and {domain}), or null when it holds none. */
    static String placeholderNote(List<String> items) {
        boolean base = items.stream().anyMatch(i -> i.contains("{base}")), domain = items.stream().anyMatch(i -> i.contains("{domain}"));
        if (!base && !domain) return null;
        if (base && domain)
            return osertsuite.i18n.I18n.t("Holds {base} and {domain}: under Payload processing, add the rule \"Replace placeholder with base value\" and the rule \"Replace placeholder with collaborator payload\".");
        if (base)
            return osertsuite.i18n.I18n.t("Holds {base}: under Payload processing, add the rule \"Replace placeholder with base value\".");
        return osertsuite.i18n.I18n.t("Holds {domain}: under Payload processing, add the rule \"Replace placeholder with collaborator payload\".");
    }

    private static String[] read(File f) {
        try { return Files.readAllLines(f.toPath()).toArray(new String[0]); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
    }

    private static String[] first(String[] items, int n) {
        return n >= items.length ? items : Arrays.copyOf(items, n);
    }
}
