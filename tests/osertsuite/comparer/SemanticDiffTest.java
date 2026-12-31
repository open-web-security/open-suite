package osertsuite.comparer;

import osertsuite.core.Bytes;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** The semantic comparison of two requests or two responses. */
public final class SemanticDiffTest {

    private static byte[] b(String s) { return Bytes.bytes(s.replace("\n", "\r\n")); }

    private static boolean has(List<SemanticDiff.Row> rows, String part, String name, String left, String right) {
        return rows.contains(new SemanticDiff.Row(part, name, left, right));
    }

    public void run() {
        Harness.suite("comparer semantic");

        Harness.test("two requests differ by method, path, a header, a cookie and a parameter, not by order or by what is the same", () -> {
            List<SemanticDiff.Row> r = SemanticDiff.compare(
                    b("GET /a?x=1&y=2 HTTP/1.1\nHost: h\nAccept: */*\nCookie: s=1; t=2\n\n"),
                    b("POST /b?y=2&x=9 HTTP/1.1\nHost: h\naccept: text/html\nX-New: 1\nCookie: t=2; s=1\n\n"));
            Expect.isTrue(has(r, "Method", "", "GET", "POST"), "method: " + r);
            Expect.isTrue(has(r, "Path", "", "/a", "/b"), "path");
            Expect.isTrue(has(r, "Header", "Accept", "*/*", "text/html"), "a header, whatever its spelling");
            Expect.isTrue(has(r, "Header", "X-New", "", "1"), "a header only one has");
            Expect.isTrue(has(r, "URL param", "x", "1", "9"), "a parameter");
            Expect.isFalse(r.stream().anyMatch(x -> x.name().equals("y") || x.name().equals("s") || x.name().equals("Host")), "what is the same is not listed: " + r);
        });

        Harness.test("two responses differ by status, a header, a set cookie and the body length", () -> {
            List<SemanticDiff.Row> r = SemanticDiff.compare(
                    b("HTTP/1.1 200 OK\nServer: a\nSet-Cookie: sid=1; Path=/\n\nhello"),
                    b("HTTP/1.1 403 Forbidden\nServer: b\nSet-Cookie: sid=2; Path=/\n\nhi"));
            Expect.isTrue(has(r, "Status", "", "200 OK", "403 Forbidden"), "status: " + r);
            Expect.isTrue(has(r, "Header", "Server", "a", "b"), "header");
            Expect.isTrue(has(r, "Set-Cookie", "sid", "1; Path=/", "2; Path=/"), "set-cookie: " + r);
            Expect.isTrue(has(r, "Body", "", "5 bytes", "2 bytes"), "body");
        });

        Harness.test("identical messages give no rows, and a request against a response gives none to compare", () -> {
            byte[] m = b("GET / HTTP/1.1\nHost: h\n\n");
            Expect.equal(SemanticDiff.compare(m, m).size(), 0, "identical");
            Expect.isNull(SemanticDiff.compare(m, b("HTTP/1.1 200 OK\n\n")), "request against response");
            Expect.isNull(SemanticDiff.compare(new byte[0], m), "not a message");
        });
    }
}
