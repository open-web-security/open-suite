package opensuite.intruder;

import opensuite.intruder.sqli.SqlCatalogue;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntFunction;

/**
 * What the "Add from list" chooser offers: the built-in lists, or the text files of the user's folder, then the
 * SQL injection lists. It builds rows and knows nothing of Swing, so the panel only shows them.
 */
final class ListChoices {
    private ListChoices() { }

    /**
     * One row of the chooser. {@code items} gives the first n payloads of the list; a row that adds nothing
     * (the first, a header) has none. {@code warns} asks the panel to show the detection note.
     */
    record Choice(String name, IntFunction<String[]> items, boolean warns) {
        static Choice row(String name) { return new Choice(name, null, false); }

        boolean adds() { return items != null; }
    }

    /** The row the chooser rests on. */
    static final String FIRST_ROW = "Add from list...";

    /** The header row above the SQL injection lists. */
    static final String SQL_HEADER = "SQL injection detection";

    /** How many payloads of a list may be added: all, or the first so many. */
    static final int[] LIMITS = {Integer.MAX_VALUE, 10, 25, 50, 100, 500, 1000};

    static String[] limitNames() {
        String[] names = new String[LIMITS.length];
        for (int i = 0; i < LIMITS.length; i++) names[i] = LIMITS[i] == Integer.MAX_VALUE ? "All payloads" : "First " + LIMITS[i];
        return names;
    }

    private static final String[] BUILT_IN_NAMES = {
            "Short words", "Common directories", "Common filenames",
            "HTTP methods", "Fuzzing - quick", "Numbers 0-99", "User agents" };

    private static final String[][] BUILT_IN = {
        {"a", "b", "c", "d", "e", "f", "g", "test", "foo", "bar"},
        {"admin", "api", "assets", "backup", "cgi-bin", "config", "css", "images", "js", "logs",
         "private", "public", "static", "tmp", "uploads"},
        {"index.html", "index.php", "login.php", "admin.php", "config.php", "web.config",
         ".env", ".git/HEAD", "robots.txt", "sitemap.xml", "backup.zip"},
        {"GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS", "TRACE", "CONNECT"},
        {"'", "\"", "<script>", "../", "..\\", "%00", "${7*7}", "{{7*7}}", "|id", ";id", "`id`"},
        numbers(),
        {"Mozilla/5.0", "curl/8.5.0", "python-requests/2.31.0", "Googlebot/2.1", "Wget/1.21"},
    };

    private static String[] numbers() {
        String[] nums = new String[100];
        for (int i = 0; i < 100; i++) nums[i] = String.valueOf(i);
        return nums;
    }

    /**
     * The rows: the first row, then the built-in lists or the text files of {@code customDir} when there is one,
     * then the header and the SQL injection lists of {@code sql}.
     */
    static List<Choice> offered(File customDir, SqlCatalogue sql) {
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
            for (int i = 0; i < BUILT_IN_NAMES.length; i++) {
                String[] items = BUILT_IN[i];
                out.add(new Choice(BUILT_IN_NAMES[i], n -> first(items, n), false));
            }
        }
        out.add(Choice.row(SQL_HEADER));
        for (SqlCatalogue.NamedList l : sql.lists())
            out.add(new Choice(l.name(), n -> l.items(n).toArray(new String[0]), true));
        return out;
    }

    private static String[] read(File f) {
        try { return Files.readAllLines(f.toPath()).toArray(new String[0]); }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
    }

    private static String[] first(String[] items, int n) {
        return n >= items.length ? items : Arrays.copyOf(items, n);
    }
}
