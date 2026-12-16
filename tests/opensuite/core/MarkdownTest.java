package opensuite.core;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/** The small Markdown the Organizer's notes preview shows: what it renders, and that nothing typed can inject markup. */
public final class MarkdownTest {

    private static boolean has(String html, String part) { return html.contains(part); }

    public void run() {
        Harness.suite("markdown");

        Harness.test("headings, emphasis and inline code", () -> {
            String h = Markdown.toHtml("# Title\n## Sub\nsome **bold** and *italic* and `code`");
            Expect.isTrue(has(h, "<h1>Title</h1>") && has(h, "<h2>Sub</h2>"), h);
            Expect.isTrue(has(h, "<b>bold</b>") && has(h, "<i>italic</i>") && has(h, "<code>code</code>"), h);
        });

        Harness.test("bulleted and numbered lists, and a quote", () -> {
            String h = Markdown.toHtml("- one\n- two\n\n1. a\n2. b\n\n> said");
            Expect.isTrue(has(h, "<ul><li>one</li><li>two</li></ul>"), h);
            Expect.isTrue(has(h, "<ol start=\"1\"><li>a</li><li>b</li></ol>"), h);
            Expect.isTrue(has(h, "<blockquote>said</blockquote>"), h);
        });

        Harness.test("a fenced block keeps its text as typed, markup characters included", () -> {
            String h = Markdown.toHtml("```\n<b>x</b> **y**\n  indented\n```\nafter");
            Expect.isTrue(has(h, "<pre>&lt;b&gt;x&lt;/b&gt; **y**\n  indented</pre>"), h);
            Expect.isTrue(has(h, "after"), h);
        });

        Harness.test("typed HTML is shown as text, never as markup", () -> {
            String h = Markdown.toHtml("<script>alert(1)</script> <img src=http://x/> & \"q\"");
            Expect.isTrue(!has(h, "<script") && !has(h, "<img"), h);
            Expect.isTrue(has(h, "&lt;script&gt;") && has(h, "&amp;"), h);
        });

        Harness.test("a link shows its text and address, and only web addresses are links", () -> {
            String h = Markdown.toHtml("[site](https://a.test/p?x=1&y=2) [bad](javascript:alert(1))");
            Expect.isTrue(has(h, "<a href=\"https://a.test/p?x=1&amp;y=2\">site</a>"), h);
            Expect.isTrue(!has(h, "href=\"javascript"), h);
            Expect.isTrue(has(h, "bad"), "the text of a refused link stays: " + h);
        });

        Harness.test("a quote character cannot break out of a link's attribute", () -> {
            String h = Markdown.toHtml("[x](https://a.test/\" onmouseover=\"y)");
            Expect.isTrue(!has(h, "\" onmouseover"), h);
        });

        Harness.test("blank text and unmatched markers do not fail", () -> {
            Expect.equal(Markdown.toHtml(""), "", "empty");
            Expect.equal(Markdown.toHtml(null), "", "null");
            Expect.isTrue(has(Markdown.toHtml("**open and 2 * 3 * 4"), "2 * 3 * 4"), "stray stars stay");
        });

        Harness.test("a very long note is rendered without a stack or time problem", () -> {
            String h = Markdown.toHtml(("*a ".repeat(20000)) + "\n" + "- x\n".repeat(20000));
            Expect.isTrue(h.length() > 0, "rendered");
        });

        Harness.test("a line break inside a paragraph is kept, and a run of quoted lines is one quote", () -> {
            String h = Markdown.toHtml("user: admin\r\npass: x\n\n> a\n> b");
            Expect.isTrue(has(h, "<p>user: admin<br>pass: x</p>"), h);
            Expect.isTrue(has(h, "<blockquote>a<br>b</blockquote>"), h);
        });

        Harness.test("markup inside a link's address is not turned into tags, and its brackets are kept", () -> {
            String h = Markdown.toHtml("[a](http://x/`c`) [b](http://x/**b**) [w](https://en.wikipedia.org/wiki/A_(b))");
            Expect.isTrue(!has(h, "href=\"http://x/<"), h);
            Expect.isTrue(has(h, "href=\"https://en.wikipedia.org/wiki/A_(b)\""), h);
        });

        Harness.test("the address is always shown beside a link, a refused one included", () -> {
            String h = Markdown.toHtml("[bad](javascript:alert(1)) [ok](HTTP://a.test/)");
            Expect.isTrue(has(h, "javascript:alert(1)") && !has(h, "href=\"javascript"), h);
            Expect.isTrue(has(h, "href=\"HTTP://a.test/\""), h);
        });

        Harness.test("a numbered list keeps its first number", () -> {
            Expect.isTrue(has(Markdown.toHtml("5. x\n6. y"), "<ol start=\"5\">"), "start");
        });

        Harness.test("a one-line fence is a code block and does not swallow what follows", () -> {
            String h = Markdown.toHtml("```x```\nafter");
            Expect.isTrue(has(h, "<pre>x</pre>") && has(h, "after"), h);
        });

        Harness.test("many code spans and links render in time, and a huge note is cut", () -> {
            long t = System.nanoTime();
            String h = Markdown.toHtml("`a ".repeat(40000));
            h += Markdown.toHtml("[a](".repeat(40000));
            h += Markdown.toHtml("x".repeat(Markdown.MOST_CHARS + 50));
            Expect.isTrue((System.nanoTime() - t) / 1_000_000 < 3000, "under three seconds");
            Expect.isTrue(has(h, "preview stops here"), "the cut is said");
        });
    }
}
