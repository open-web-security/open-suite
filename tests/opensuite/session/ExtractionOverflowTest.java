package opensuite.session;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
    }
}
