package osertsuite.session;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * A macro's regex extraction runs a user pattern over a response body the
 * target controls. A pattern with a repeated alternation (the usual way to
 * match across lines) recurses once per character in java.util.regex, so a
 * large body throws StackOverflowError. Extraction.extract only catches
 * Exception, and so does HttpClient around the session hook, so the Error
 * escapes into whatever tool thread sent the request.
 */
public final class ExtractionOverflowTest {

    public void run() {
        Harness.suite("session extraction on a large response");

        Harness.test("a backtracking extraction regex on a large body yields no value, not a StackOverflowError", () -> {
            StringBuilder body = new StringBuilder("<input name=\"csrf\" value=\"");
            for (int i = 0; i < 200_000; i++) body.append('a');
            String raw = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: "
                    + body.length() + "\r\n\r\n" + body;
            HttpMessage resp = new HttpMessage(Bytes.bytes(raw));
            Extraction ex = new Extraction("csrf", Extraction.From.REGEX,
                    "name=\"csrf\" value=\"((?:.|\\n)*?)\"");
            String v;
            try {
                v = ex.extract(resp, new CookieJar());
            } catch (StackOverflowError e) {
                throw new AssertionError("extract threw StackOverflowError on a 200 KB body");
            }
            Expect.isNull(v, "no closing quote, so nothing extracted");
        });

        Harness.test("a slow extraction pattern is cut off instead of holding the sender", () -> {
            HttpMessage resp = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\n" + "a".repeat(50_000)));
            Extraction ex = new Extraction("x", Extraction.From.REGEX, "(.*)*b");
            boolean[] finished = new boolean[1];
            Thread t = new Thread(() -> {
                ex.extract(resp, new CookieJar());
                finished[0] = true;
            });
            t.setDaemon(true);
            t.start();
            try { t.join(5000); } catch (InterruptedException e) { throw new RuntimeException(e); }
            Expect.isTrue(finished[0], "extract finished within 5 s on a backtracking pattern");
            Expect.isFalse(t.isAlive(), "the extraction thread is not still running the regex");
        });

        Harness.test("an ordinary extraction still finds its group", () -> {
            HttpMessage resp = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\ntoken=<b>abc123</b>"));
            Extraction ex = new Extraction("t", Extraction.From.REGEX, "token=<b>([^<]+)</b>");
            Expect.equal(ex.extract(resp, new CookieJar()), "abc123", "group 1 extracted");
        });
    }
}
