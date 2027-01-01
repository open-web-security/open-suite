package osertsuite.ui;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * How the user has arranged the main tool tabs: their order, which are pinned
 * (kept first), and which are hidden. A pure model with no Swing in it, so the
 * rules can be tested without a window; {@link TabArranger} applies it to the
 * tab strip.
 *
 * <p>The order lists every tool the layout has met, hidden ones too, so a tool
 * comes back where it was, and also tools not loaded this session (an extension
 * that is switched off for now) so their place is still there when they return.
 * Pinned tools always come before the others in that order. Not thread-safe:
 * use it on the event thread.
 */
public final class TabLayout {
    /** The setting the layout is saved under; empty means the default layout. */
    public static final String KEY = "ui.tabLayout";

    /** The tools loaded now, in the order they were registered. */
    private final List<String> present = new ArrayList<>();
    /** Every tool known to the layout, pinned first. */
    private final List<String> order = new ArrayList<>();
    private final Set<String> pinned = new LinkedHashSet<>();
    private final Set<String> hidden = new HashSet<>();

    private TabLayout() {}

    /**
     * The layout for these tools, from the text {@link #serialize} gave, or the
     * default arrangement when the text is empty or cannot be read.
     */
    public static TabLayout of(List<String> tools, String saved) {
        TabLayout l = new TabLayout();
        l.present.addAll(tools);
        if (saved != null && !saved.isEmpty()) l.read(saved);
        // A tool that came after the layout was saved takes its place after the one before it.
        List<String> late = new ArrayList<>();
        for (String t : tools) if (!l.order.contains(t)) late.add(t);
        if (l.order.isEmpty()) l.order.addAll(late);
        else for (String t : late) l.place(t);
        l.settle();
        return l;
    }

    private void read(String text) {
        List<String> o = new ArrayList<>(), p = new ArrayList<>(), h = new ArrayList<>();
        for (String part : text.split(";")) {
            int eq = part.indexOf('=');
            if (eq < 0) return;   // not ours: the default layout
            List<String> into = switch (part.substring(0, eq)) { case "order" -> o; case "pinned" -> p; case "hidden" -> h; default -> null; };
            if (into == null) continue;   // a part a newer version wrote: the rest is still read
            for (String name : part.substring(eq + 1).split(",")) {
                if (name.isEmpty()) continue;
                String decoded = unescape(name);
                if (decoded == null) return;
                into.add(decoded);
            }
        }
        for (String n : o) if (!order.contains(n)) order.add(n);
        for (String n : p) if (order.contains(n)) pinned.add(n);
        hidden.addAll(h);
    }

    /** Pinned names first in the order, and never every tool hidden. */
    private void settle() {
        List<String> head = new ArrayList<>(), rest = new ArrayList<>();
        for (String n : order) (pinned.contains(n) ? head : rest).add(n);
        order.clear();
        order.addAll(head);
        order.addAll(rest);
        if (visible().isEmpty()) hidden.removeAll(present);
    }

    /** Put a tool the layout has not met after the tool before it in the default order, but never among the pinned. */
    private void place(String name) {
        int at = pinnedCount();
        for (int i = present.indexOf(name) - 1; i >= 0; i--) {
            int j = order.indexOf(present.get(i));
            if (j >= 0) { at = Math.max(at, j + 1); break; }
        }
        order.add(Math.min(at, order.size()), name);
    }

    private int pinnedCount() {
        int n = 0;
        for (String s : order) if (pinned.contains(s)) n++;
        return n;
    }

    /** The tools on the strip, left to right. */
    public List<String> visible() {
        List<String> out = new ArrayList<>();
        for (String n : order) if (present.contains(n) && !hidden.contains(n)) out.add(n);
        return out;
    }

    /** The loaded tools that are hidden, in tab order. */
    public List<String> hiddenTools() {
        List<String> out = new ArrayList<>();
        for (String n : order) if (present.contains(n) && hidden.contains(n)) out.add(n);
        return out;
    }

    public boolean isPinned(String name) { return pinned.contains(name); }
    public boolean isHidden(String name) { return hidden.contains(name); }

    /** Whether anything differs from the default arrangement. */
    public boolean isCustomised() { return !serialize().isEmpty(); }

    /**
     * Move a tool to a place on the strip (counted among the visible tabs, after
     * it has left its old place). A pinned tool stays among the pinned ones and
     * an unpinned one among the others; a place out of range is the nearest end.
     */
    public void move(String name, int index) {
        List<String> v = visible();
        if (!v.remove(name)) return;
        v.add(landing(name, index), name);
        // A hidden tool stays after the visible tool it followed, so it comes back beside the same neighbour.
        java.util.Map<String, List<String>> follow = new java.util.HashMap<>();
        List<String> lead = new ArrayList<>();
        String last = null;
        for (String n : order) {
            if (present.contains(n) && !hidden.contains(n)) { last = n; follow.put(n, new ArrayList<>(List.of(n))); }
            else if (last == null) lead.add(n);
            else follow.get(last).add(n);
        }
        order.clear();
        order.addAll(lead);
        for (String n : v) order.addAll(follow.get(n));
        settle();   // a hidden tool that followed a pinned one must not end up among the pins
    }

    /**
     * Where a tool dropped at this place on the strip would land: the place counts
     * the other visible tabs, and is kept within the tool's own group, the pinned
     * tabs or the others. -1 for a tool that is not on the strip.
     */
    public int landing(String name, int index) {
        List<String> v = visible();
        if (!v.remove(name)) return -1;
        int pins = 0;
        for (String s : v) if (pinned.contains(s)) pins++;
        boolean pin = pinned.contains(name);
        int lo = pin ? 0 : pins, hi = pin ? pins : v.size();
        return Math.max(lo, Math.min(hi, index));
    }

    /** Move a tool this many places along the strip. */
    public void moveBy(String name, int places) {
        int i = visible().indexOf(name);
        if (i >= 0) move(name, i + places);
    }

    /** Keep a tool first on the strip, after the others pinned. */
    public void pin(String name) {
        if (!present.contains(name) || !pinned.add(name)) return;
        order.remove(name);
        order.add(Math.min(pinnedCount(), order.size()), name);
    }

    /** Let a pinned tool take its place among the others, at their head. */
    public void unpin(String name) {
        if (!pinned.remove(name)) return;
        order.remove(name);
        order.add(Math.min(pinnedCount(), order.size()), name);
    }

    /** Take a tool off the strip. The last tab on the strip cannot be hidden: false then. */
    public boolean hide(String name) {
        List<String> v = visible();
        if (!v.contains(name)) return hidden.contains(name);
        if (v.size() <= 1) return false;
        hidden.add(name);
        return true;
    }

    /** Put a hidden tool back on the strip. */
    public void show(String name) { hidden.remove(name); }

    /** A tool that arrives while the window is open. */
    public void add(String name) {
        add(name, null);
    }

    /** A tool that arrives and asks for the place after another: taken when the layout has not met the tool before. */
    public void add(String name, String after) {
        if (present.contains(name)) return;
        int at = after == null ? -1 : present.indexOf(after);
        if (at >= 0) present.add(at + 1, name); else present.add(name);
        if (!order.contains(name)) place(name);
    }

    /** A tool that leaves; its place is kept for when it returns. */
    public void remove(String name) { present.remove(name); }

    /** The registration order, everything shown, nothing pinned. */
    public void reset() {
        order.clear();
        order.addAll(present);
        pinned.clear();
        hidden.clear();
    }

    /** The text to save: empty for the default arrangement. */
    public String serialize() {
        if (pinned.isEmpty() && hidden.isEmpty() && order.equals(present)) return "";
        StringBuilder b = new StringBuilder("order=");
        for (String n : order) b.append(b.length() > 6 ? "," : "").append(escape(n));
        b.append(";pinned=").append(joined(pinned, order));
        b.append(";hidden=").append(joined(hidden, order));
        return b.toString();
    }

    private static String joined(Set<String> names, List<String> inOrder) {
        StringBuilder b = new StringBuilder();
        for (String n : inOrder) if (names.contains(n)) { if (b.length() > 0) b.append(','); b.append(escape(n)); }
        return b.toString();
    }

    private static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '%' || c == ',' || c == ';' || c == '=' || c < 0x20) b.append('%').append(String.format("%02X", (int) c));
            else b.append(c);
        }
        return b.toString();
    }

    /** The name with its %XX escapes undone, or null when one is not valid. */
    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '%') { b.append(c); continue; }
            if (i + 3 > s.length()) return null;
            try { b.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16)); }
            catch (NumberFormatException e) { return null; }
            i += 2;
        }
        return b.toString();
    }
}
