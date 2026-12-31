package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** What the clipboard history keeps, in which order, and how an entry reads on one line. */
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

        Harness.test("an entry reads on one line: its white space and line breaks are folded to single spaces", () -> {
            Expect.equal(ClipboardHistory.folded("GET /a HTTP/1.1\r\nHost:   x\ty"), "GET /a HTTP/1.1 Host: x y", "folded");
            Expect.equal(ClipboardHistory.folded("  short \n"), "short", "trimmed");
        });

        Harness.test("an entry's lines are counted, not those at its start or end", () -> {
            Expect.equal(ClipboardHistory.lines("one"), 1, "one");
            Expect.equal(ClipboardHistory.lines("a\r\nb\nc\rd"), 4, "every kind of line break");
            Expect.equal(ClipboardHistory.lines("\nGET / HTTP/1.1\nHost: x\n\n"), 2, "breaks around it not counted");
            Expect.equal(ClipboardHistory.lines("a\n\nb"), 3, "an empty line between counts");
        });

        Harness.test("fifty entries are kept", () -> Expect.equal(ClipboardHistory.MOST_ENTRIES, 50, "the most kept"));
    }
}
