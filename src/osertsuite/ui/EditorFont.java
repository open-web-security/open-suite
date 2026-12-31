package osertsuite.ui;

import osertsuite.core.Settings;

import java.awt.Font;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The font the message editors show their text in, as Settings > Interface > Message editor font keeps it: a family and a size in
 * points, written {@code Family Name 12pt}. Without one, or with one that cannot be read, it is the monospaced font of the rest of the
 * interface.
 */
public final class EditorFont {

    private EditorFont() {}

    /** The settings key. */
    public static final String KEY = "editor.font";
    /** The smallest and the largest size taken, in points: a size outside them is brought into them, so a typed or damaged value cannot make the editor unreadable. */
    public static final int MIN_SIZE = 6, MAX_SIZE = 40;

    private static final Pattern SPEC = Pattern.compile("^(.+?)\\s+(\\d{1,4})pt$");

    /** The text a family and a size are kept as. */
    public static String format(String family, int size) { return family + " " + clamp(size) + "pt"; }

    /** The font a saved text names, or {@code fallback} when the text names none. A size outside {@link #MIN_SIZE} to {@link #MAX_SIZE} is brought into it. */
    public static Font parse(String spec, Font fallback) {
        if (spec == null) return fallback;
        Matcher m = SPEC.matcher(spec.strip());
        if (!m.matches()) return fallback;
        String family = m.group(1).strip();
        if (family.isEmpty() || family.length() > 200) return fallback;
        return new Font(family, Font.PLAIN, clamp(Integer.parseInt(m.group(2))));
    }

    /** The font of the message editors under these settings. */
    public static Font of(Settings settings) {
        return settings == null ? Ui.MONO : parse(settings.get(KEY, ""), Ui.MONO);
    }

    private static int clamp(int size) { return Math.min(MAX_SIZE, Math.max(MIN_SIZE, size)); }
}
