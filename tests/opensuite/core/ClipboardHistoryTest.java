package opensuite.core;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.List;

/** What the clipboard history keeps, in which order, and how an entry reads in a menu. */
public final class ClipboardHistoryTest {

    public void run() {
        Harness.suite("clipboard history");

        Harness.test("entries come newest first, and a copy made again moves to the front instead of repeating", () -> {
            ClipboardHistory h = new ClipboardHistory();
            h.add("one"); h.add("two"); h.add("three"); h.add("one");
            Expect.equal(h.entries(), List.of("one", "three", "two"), "order");
        });

        Harness.test("only the most recent entries are kept", () -> {
            ClipboardHistory h = new ClipboardHistory();
            for (int i = 0; i < ClipboardHistory.MOST_ENTRIES + 5; i++) h.add("item " + i);
            List<String> got = h.entries();
            Expect.equal(got.size(), ClipboardHistory.MOST_ENTRIES, "size");
            Expect.equal(got.get(0), "item " + (ClipboardHistory.MOST_ENTRIES + 4), "newest kept");
            Expect.isTrue(!got.contains("item 0"), "oldest dropped");
        });

        Harness.test("nothing, only white space, and text too long to be worth keeping are not recorded", () -> {
            ClipboardHistory h = new ClipboardHistory();
            h.add(null); h.add(""); h.add(" \r\n\t ");
            h.add("x".repeat(ClipboardHistory.MOST_CHARS + 1));
            Expect.isTrue(h.entries().isEmpty(), "nothing kept");
            h.add("x".repeat(ClipboardHistory.MOST_CHARS));
            Expect.equal(h.entries().size(), 1, "text at the limit is kept");
        });

        Harness.test("the list handed out is a copy, and clear empties the history", () -> {
            ClipboardHistory h = new ClipboardHistory();
            h.add("a");
            List<String> got = h.entries();
            h.add("b");
            Expect.equal(got, List.of("a"), "an earlier list does not change");
            h.clear();
            Expect.isTrue(h.entries().isEmpty(), "cleared");
        });

        Harness.test("a menu label is one short line: white space is folded and a long entry is cut", () -> {
            Expect.equal(ClipboardHistory.label("GET /a HTTP/1.1\r\nHost:   x\ty"), "GET /a HTTP/1.1 Host: x y", "folded");
            String cut = ClipboardHistory.label("a".repeat(500));
            Expect.equal(cut.length(), ClipboardHistory.LABEL_CHARS + 1, "cut plus an ellipsis");
            Expect.isTrue(cut.endsWith("…"), "ends with an ellipsis");
            Expect.equal(ClipboardHistory.label("short"), "short", "short stays");
        });

        Harness.test("a cut does not split a surrogate pair", () -> {
            String s = "a".repeat(ClipboardHistory.LABEL_CHARS - 1) + "😀😀";
            String cut = ClipboardHistory.label(s);
            Expect.isTrue(!Character.isHighSurrogate(cut.charAt(cut.length() - 2)), "no lone high surrogate before the ellipsis");
        });
    }
}
