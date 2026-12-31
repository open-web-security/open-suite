package osertsuite.engagement;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * Find comments and Find scripts run on the event thread over responses a
 * server chose. A page of many opening tags that never close must not take
 * quadratic time: each "<!--" or "<script>" scanned to the end of the body
 * freezes the window for seconds to minutes.
 */
public final class ContentFinderUnclosedTest {

    private static HttpMessage html(String body) {
        return new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n" + body));
    }

    /** Run {@code r} on a daemon thread and give it {@code ms} to finish. */
    private static boolean finishesWithin(Runnable r, long ms) {
        Thread t = new Thread(r, "content-finder-probe");
        t.setDaemon(true);
        t.start();
        try { t.join(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return !t.isAlive();
    }

    public void run() {
        Harness.suite("engagement: unclosed comments and scripts");

        Harness.test("a page of 40000 unclosed HTML comments (160 KB) is searched quickly", () -> {
            HttpMessage r = html("<!--".repeat(40_000));
            Expect.isTrue(finishesWithin(() -> ContentFinder.comments(r), 3000),
                    "comments() finished within 3 s on 160 KB of \"<!--\"");
        });

        Harness.test("a page of 20000 unclosed script tags (160 KB) is searched quickly", () -> {
            HttpMessage r = html("<script>".repeat(20_000));
            Expect.isTrue(finishesWithin(() -> ContentFinder.scripts(r), 3000),
                    "scripts() finished within 3 s on 160 KB of \"<script>\"");
        });
    }
}
