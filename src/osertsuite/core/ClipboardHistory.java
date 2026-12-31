package osertsuite.core;

import java.util.ArrayList;
import java.util.List;

/**
 * The text recently copied, cut or pasted in the message editors, newest first,
 * so that an earlier copy can be pasted again after a later one has replaced it
 * on the system clipboard.
 *
 * <p>The suite records its own copies and pastes. The system clipboard is read
 * only when the user pastes or opens the list, so what another program copies is
 * kept only if it is pasted in the suite or is still on the clipboard when the
 * list is opened. The list lives in memory only and is not saved with a project.
 * Safe to use from any thread.
 */
public final class ClipboardHistory {
    /** The most entries kept; older ones are dropped. */
    public static final int MOST_ENTRIES = 50;
    /** The longest text kept, in characters; a longer copy (a whole large body) is not recorded. */
    public static final int MOST_CHARS = 100_000;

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

    /** An entry on one line: its white space, line breaks included, folded to single spaces, and trimmed. */
    public static String folded(String entry) {
        return entry.strip().replaceAll("\\s+", " ");
    }

    /** How many lines an entry has, not counting line breaks at its start or end. */
    public static int lines(String entry) {
        String s = entry.strip();
        if (s.isEmpty()) return 0;
        int n = 1;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\n') n++;
            else if (ch == '\r' && (i + 1 == s.length() || s.charAt(i + 1) != '\n')) n++;
        }
        return n;
    }
}
