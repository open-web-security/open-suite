package opensuite.core;

import java.util.ArrayList;
import java.util.List;

/**
 * The text recently copied inside the suite, newest first, so that an earlier
 * copy can be pasted again after a later one has replaced it on the system
 * clipboard.
 *
 * <p>Only copies made in the suite are recorded: nothing is read from the system
 * clipboard, so what another application copied (a password, say) never enters
 * the list. The list lives in memory only and is not saved with a project.
 * Safe to use from any thread.
 */
public final class ClipboardHistory {
    /** The most entries kept; older ones are dropped. */
    public static final int MOST_ENTRIES = 20;
    /** The longest text kept, in characters; a longer copy (a whole large body) is not recorded. */
    public static final int MOST_CHARS = 100_000;
    /** How many characters of an entry a menu label shows before the ellipsis. */
    public static final int LABEL_CHARS = 60;

    private static final ClipboardHistory SHARED = new ClipboardHistory();

    /** The history every part of the suite records into. */
    public static ClipboardHistory shared() { return SHARED; }

    private final List<String> items = new ArrayList<>();

    /** Record a copy: a repeat moves to the front; empty, blank and over-long text is ignored. */
    public synchronized void add(String text) {
        if (text == null || text.isBlank() || text.length() > MOST_CHARS) return;
        items.remove(text);
        items.add(0, text);
        if (items.size() > MOST_ENTRIES) items.remove(items.size() - 1);
    }

    /** A copy of the entries, newest first. */
    public synchronized List<String> entries() { return new ArrayList<>(items); }

    public synchronized void clear() { items.clear(); }

    /** An entry as one short line for a menu: white space folded to single spaces, long text cut with an ellipsis. */
    public static String label(String entry) {
        return shorten(entry.strip().replaceAll("\\s+", " "), LABEL_CHARS);
    }

    /** {@code text} cut to at most {@code most} characters, without splitting a surrogate pair, and an ellipsis after a cut. */
    public static String shorten(String text, int most) {
        if (text.length() <= most) return text;
        int end = most;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }
}
