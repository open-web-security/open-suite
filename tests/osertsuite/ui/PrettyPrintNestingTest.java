package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * Deeply nested bodies must not make the Pretty view's output grow with the
 * square of the input: indentation is two spaces a level, so a 400 KB response
 * of unclosed tags (or balanced brackets) would otherwise become gigabytes of
 * spaces and exhaust the heap on the EDT (OutOfMemoryError is not caught there).
 */
public final class PrettyPrintNestingTest {

    public void run() {
        Harness.suite("pretty print nesting");

        Harness.test("deeply nested unclosed tags do not blow up the Pretty view", () -> {
            String body = "<a>".repeat(5_000);                      // 15 KB, well under MAX_CHARS
            String out = PrettyPrint.message("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n" + body, "text/html");
            Expect.isTrue(out.length() < body.length() * 50L,
                    "output stays proportional to input (got " + out.length() + " chars from " + body.length() + ")");
        });

        Harness.test("deeply nested JSON does not blow up the Pretty view", () -> {
            String body = "[".repeat(5_000) + "]".repeat(5_000);    // 10 KB
            String out = PrettyPrint.message("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n" + body, "application/json");
            Expect.isTrue(out.length() < body.length() * 50L,
                    "output stays proportional to input (got " + out.length() + " chars from " + body.length() + ")");
        });
    }
}
