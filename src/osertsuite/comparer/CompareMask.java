package osertsuite.comparer;

import osertsuite.core.Bytes;
import osertsuite.core.DeadlineText;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The parts of an item that are not to count as differences when two items are compared: dates, ids and tokens that
 * differ between any two responses. Each part is found by a pattern and replaced by {@link #PLACEHOLDER} in both items
 * before they are compared, so two responses that differ only in a time stamp show no difference.
 */
final class CompareMask {

    /** What a masked part is shown as. */
    static final String PLACEHOLDER = "[masked]";

    /** How long one pattern may take on one item before it is left out for that item. */
    static final long PATTERN_LIMIT_MS = 500;

    /** A kind of value that is ready to mask. A new one is a line in {@link #PRESETS}. */
    record Preset(String id, String name, String hint, Pattern pattern) {
        String label() { return name + " (" + hint + ")"; }
    }

    /** The ready-made masks, in the order they are offered. */
    static final List<Preset> PRESETS = List.of(
            new Preset("dates", "Dates and times", "2026-12-13T10:20:30Z, Sun, 13 Dec 2026 10:20:30 GMT", Pattern.compile(
                    "\\b\\d{4}-\\d{2}-\\d{2}(?:[T ]\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d+)?)?(?:Z|[+-]\\d{2}:?\\d{2})?)?\\b"
                    + "|\\b(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), \\d{1,2} (?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) \\d{4} \\d{2}:\\d{2}:\\d{2} GMT\\b")),
            new Preset("epoch", "Unix timestamps", "10 digits, or 13 for milliseconds", Pattern.compile("(?<!\\d)1\\d{9}(?:\\d{3})?(?!\\d)")),
            new Preset("uuids", "UUIDs", "123e4567-e89b-12d3-a456-426614174000", Pattern.compile("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b")),
            new Preset("tokens", "Long tokens", "32 or more letters, digits, - _ + /",
                    Pattern.compile("(?<![A-Za-z0-9+/_-])[A-Za-z0-9+/_-]{32,}={0,2}(?![A-Za-z0-9+/_-])")));

    /** Nothing masked. */
    static final CompareMask NONE = new CompareMask(List.of(), List.of());

    /** An item with its masks applied, and how many masks were too slow to apply to it. */
    record Masked(byte[] data, int skipped) {}

    private final List<Pattern> patterns;
    private final List<String> names;

    private CompareMask(List<Pattern> patterns, List<String> names) {
        this.patterns = patterns;
        this.names = names;
    }

    /**
     * The mask of the ready-made kinds with these ids, and the patterns of {@code custom}, one to a line. A blank line, or one
     * that is not a pattern (see {@link #problems}), masks nothing; an id that is not known is ignored.
     */
    static CompareMask of(Set<String> presetIds, String custom) {
        List<Pattern> patterns = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Preset p : PRESETS) if (presetIds.contains(p.id())) { patterns.add(p.pattern()); names.add(p.name()); }
        int own = 0;
        for (String line : lines(custom)) {
            try { patterns.add(Pattern.compile(line)); own++; } catch (PatternSyntaxException notAPattern) { /* reported by problems() */ }
        }
        if (own > 0) names.add(own == 1 ? "1 pattern of your own" : own + " patterns of your own");
        return new CompareMask(List.copyOf(patterns), List.copyOf(names));
    }

    /** What is wrong with the patterns of {@code custom}, one message for each line that is not a pattern; empty when all are. */
    static List<String> problems(String custom) {
        List<String> out = new ArrayList<>();
        int n = 0;
        for (String line : custom.split("\\R", -1)) {
            n++;
            if (line.isBlank()) continue;
            try { Pattern.compile(line.strip()); }
            catch (PatternSyntaxException e) { out.add("Line " + n + ": " + e.getDescription()); }
        }
        return out;
    }

    private static List<String> lines(String custom) {
        List<String> out = new ArrayList<>();
        for (String line : custom.split("\\R")) if (!line.isBlank()) out.add(line.strip());
        return out;
    }

    /** The mask the user chose, kept in the settings; none when there is no setting to read. */
    static CompareMask fromSettings(osertsuite.core.Settings s) {
        if (s == null) return NONE;
        Set<String> ids = new java.util.HashSet<>(List.of(s.get(PRESETS_KEY, "").split(",")));
        return of(ids, s.get(CUSTOM_KEY, ""));
    }

    /** Keep the choice of ready-made masks and the patterns of the user's own. */
    static void save(osertsuite.core.Settings s, Set<String> presetIds, String custom) {
        s.set(PRESETS_KEY, String.join(",", new java.util.TreeSet<>(presetIds)));
        s.set(CUSTOM_KEY, custom);
    }

    static final String PRESETS_KEY = "comparer.mask.presets", CUSTOM_KEY = "comparer.mask.custom";

    boolean isEmpty() { return patterns.isEmpty(); }

    /** What is masked, in words, for the window to say: "Dates and times, 2 patterns of your own". */
    String describe() { return String.join(", ", names); }

    /**
     * The item with every part the masks find replaced by {@link #PLACEHOLDER}, read one byte to a character as everywhere in the
     * suite. A pattern that finds nothing in no time, or that matches the empty text, changes nothing; one that runs
     * past {@link #PATTERN_LIMIT_MS} on this item is left out for it and counted in {@code skipped}.
     */
    Masked apply(byte[] data) {
        if (patterns.isEmpty() || data.length == 0) return new Masked(data, 0);
        String text = Bytes.str(data);
        int skipped = 0;
        for (Pattern p : patterns) {
            try { text = replace(p, text); }
            catch (DeadlineText.TimeUp | StackOverflowError tooSlow) { skipped++; }
        }
        return new Masked(Bytes.bytes(text), skipped);
    }

    private static String replace(Pattern p, String text) {
        Matcher m = p.matcher(DeadlineText.within(text, PATTERN_LIMIT_MS));
        StringBuilder out = null;
        int from = 0;
        while (m.find()) {
            if (m.end() == m.start()) continue;                      // an empty match would put the mark between every two characters
            if (out == null) out = new StringBuilder(text.length());
            out.append(text, from, m.start()).append(PLACEHOLDER);
            from = m.end();
        }
        return out == null ? text : out.append(text, from, text.length()).toString();
    }
}
