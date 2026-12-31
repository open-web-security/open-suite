package osertsuite.intruder;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * Tests the Intruder response analysis: grep-match, grep-extract and
 * grep-payloads, and the result columns they produce.
 */
public final class ResponseGrepTest {

    private static final HttpMessage RESP = new HttpMessage(Bytes.bytes(
            "HTTP/1.1 200 OK\r\nServer: Demo\r\nSet-Cookie: sid=abc123; Path=/\r\n\r\n"
            + "<html><input name=\"csrf\" value=\"TOK99\"> Welcome admin, SQL Error near admin\nnext</html>"));

    private static ResponseGrep.Extract delim(String start, String end, boolean cs, boolean noHeaders, int max) {
        return new ResponseGrep.Extract("", start, end, "", cs, noHeaders, max);
    }

    public void run() {
        Harness.suite("intruder response grep");

        Harness.test("a pattern that backtracks without end gives up on a response instead of holding the attack", () -> {
            HttpMessage hostile = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\n" + "a".repeat(40) + "!"));
            ResponseGrep g = new ResponseGrep(new ResponseGrep.Match(List.of("(.*a){20}b"), true, true, true),
                    List.of(new ResponseGrep.Extract("", "", "", "(.*a){20}b", true, true, 100)), null);
            long t0 = System.nanoTime();
            Object[] v = g.evaluate(hostile, null);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Expect.equal(v[0], false, "no match");
            Expect.equal(v[1], "", "nothing extracted");
            Expect.isTrue(ms < 10_000, "gave up within seconds, took " + ms + " ms");
        });

        Harness.test("a pattern that backtracks without end costs its time for each response it cannot get through, the other columns are filled in, and a later response is still matched", () -> {
            HttpMessage hostile = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\n" + "a".repeat(40) + "!"));
            ResponseGrep g = new ResponseGrep(new ResponseGrep.Match(List.of("(.*a){20}b", "a{3}"), true, true, true),
                    List.of(delim("aaa", "!", true, true, 100)), null);
            long t0 = System.nanoTime();
            for (int i = 0; i <= osertsuite.core.GuardedPattern.STRIKES; i++) {
                Object[] v = g.evaluate(hostile, null);
                Expect.equal(v[0], false, "the endless pattern does not match response " + i);
                Expect.equal(v[1], true, "the other pattern still matches");
                Expect.equal(((String) v[2]).length() > 30, true, "the delimiter extract still works");
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Expect.isTrue(ms < osertsuite.core.GuardedPattern.LIMIT_MS * (osertsuite.core.GuardedPattern.STRIKES + 4), "each response cost its time and no more: " + ms + " ms");
            // A grep is never left alone: the response after them that does hold the pattern is found.
            HttpMessage found = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\n" + "a".repeat(20) + "b"));
            Expect.equal(g.evaluate(found, null)[0], true, "a later response that matches is marked");
        });

        Harness.test("a regular expression with groups extracts group one, or the whole match when it has none", () -> {
            ResponseGrep g = new ResponseGrep(null, List.of(
                    new ResponseGrep.Extract("", "", "", "TOK(\\d+)", false, true, 100),
                    new ResponseGrep.Extract("", "", "", "TOK\\d+", false, true, 100),
                    new ResponseGrep.Extract("", "", "", "TOK(\\d)(\\d)?", false, true, 100),
                    new ResponseGrep.Extract("", "", "", "(", false, true, 100)), null);
            HttpMessage r = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nxx tok99 yy"));
            Object[] v = g.evaluate(r, null);
            Expect.equal(v[0], "99", "group one");
            Expect.equal(v[1], "tok99", "the whole match");
            Expect.equal(v[2], "9", "group one when group two is not set");
            Expect.equal(v[3], "", "a bad expression gives nothing");
        });

        Harness.test("simple grep-match is case insensitive by default and literal", () -> {
            ResponseGrep g = new ResponseGrep(ResponseGrep.Match.simple(List.of("sql error", "missing", "a.c")), null, null);
            Object[] v = g.evaluate(RESP, null);
            Expect.equal(v[0], true, "matches ignoring case");
            Expect.equal(v[1], false, "absent expression");
            Expect.equal(v[2], false, "a dot is literal in a simple match");
        });

        Harness.test("grep-match honours case, regex and header exclusion", () -> {
            ResponseGrep cs = new ResponseGrep(new ResponseGrep.Match(List.of("sql error"), false, true, false), null, null);
            Expect.equal(cs.evaluate(RESP, null)[0], false, "case sensitive miss");
            ResponseGrep re = new ResponseGrep(new ResponseGrep.Match(List.of("sid=[a-z]+\\d+", "("), true, false, false), null, null);
            Expect.equal(re.evaluate(RESP, null)[0], true, "regex match");
            Expect.equal(re.evaluate(RESP, null)[1], false, "a bad regex never matches");
            ResponseGrep body = new ResponseGrep(new ResponseGrep.Match(List.of("Server: Demo"), false, false, true), null, null);
            Expect.equal(body.evaluate(RESP, null)[0], false, "headers excluded");
        });

        Harness.test("grep-extract takes the text between two delimiters", () -> {
            ResponseGrep g = new ResponseGrep(null, List.of(
                    delim("value=\"", "\"", false, false, 100),
                    delim("WELCOME ", "", false, false, 5),
                    delim("WELCOME ", "", true, false, 100),
                    delim("Set-Cookie: ", ";", false, true, 100)), null);
            Object[] v = g.evaluate(RESP, null);
            Expect.equal(v[0], "TOK99", "between start and end");
            Expect.equal(v[1], "admin", "to end of line, capped at the maximum length");
            Expect.equal(v[2], "", "case sensitive start not found");
            Expect.equal(v[3], "", "header value not visible when headers are excluded");
        });

        Harness.test("grep-extract by regex takes the first group", () -> {
            ResponseGrep g = new ResponseGrep(null, List.of(
                    new ResponseGrep.Extract("session", "", "", "sid=(\\w+)", false, false, 0),
                    new ResponseGrep.Extract("", "", "", "TOK\\d+", false, false, 0)), null);
            Object[] v = g.evaluate(RESP, null);
            Expect.equal(v[0], "abc123", "first capture group");
            Expect.equal(v[1], "TOK99", "whole match when the pattern has no group");
            Expect.equal(g.columnNames(), List.of("session", "TOK\\d+"), "captions fall back to the expression");
        });

        Harness.test("grep-payloads counts reflections of the submitted payloads", () -> {
            ResponseGrep g = new ResponseGrep(null, null, new ResponseGrep.Payloads(true, false, false, false));
            Expect.equal(g.evaluate(RESP, new String[]{"ADMIN", null})[0], 2, "counted ignoring case");
            Expect.equal(g.evaluate(RESP, new String[]{"admin", "admin"})[0], 2, "a repeated payload is counted once");
            ResponseGrep cs = new ResponseGrep(null, null, new ResponseGrep.Payloads(true, true, false, false));
            Expect.equal(cs.evaluate(RESP, new String[]{"ADMIN"})[0], 0, "case sensitive");
            // The payload a&b went out as a%26b; the response echoes it once in each form and once more plain.
            HttpMessage r = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nq=a%26b and a&b, a&b"));
            ResponseGrep pre = new ResponseGrep(null, null, new ResponseGrep.Payloads(true, false, false, true));
            pre.setOriginals(java.util.Map.of("a%26b", "a&b"));
            Expect.equal(pre.evaluate(r, new String[]{"a%26b"})[0], 2, "pre-encoded: the payload as it was before encoding");
            ResponseGrep sent = new ResponseGrep(null, null, new ResponseGrep.Payloads(true, false, false, false));
            sent.setOriginals(java.util.Map.of("a%26b", "a&b"));
            Expect.equal(sent.evaluate(r, new String[]{"a%26b"})[0], 1, "otherwise: the payload exactly as sent");
            Expect.equal(pre.evaluate(r, new String[]{"plain"})[0], 0, "a payload that was not encoded is looked for as it is");
        });

        Harness.test("columns line up with the values and survive a missing response", () -> {
            ResponseGrep g = new ResponseGrep(ResponseGrep.Match.simple(List.of("x")),
                    List.of(delim("a", "b", false, false, 10)),
                    new ResponseGrep.Payloads(true, false, false, false));
            Expect.equal(g.columnNames(), List.of("x", "a", ResponseGrep.PAYLOAD_COLUMN), "column order");
            Class<?>[] c = g.columnClasses();
            Expect.isTrue(c[0] == Boolean.class && c[1] == String.class && c[2] == Integer.class, "column types");
            Object[] v = g.evaluate(null, new String[]{"p"});
            Expect.equal(v[0], false, "no response, no match");
            Expect.equal(v[1], "", "no response, nothing extracted");
            Expect.equal(v[2], 0, "no response, no reflections");
            Expect.equal(ResponseGrep.none().columnCount(), 0, "no analysis, no columns");
        });

        Harness.test("a regex that recurses too deep neither matches nor drops the result", () -> {
            // (.|\n)* recurses once per character in java.util.regex; on a big
            // response the StackOverflowError used to escape runOne, so the
            // attack lost the row and never logged the request.
            HttpMessage big = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\n" + "a".repeat(200_000)));
            ResponseGrep g = new ResponseGrep(new ResponseGrep.Match(List.of("(.|\n)*z"), true, false, false),
                    List.of(new ResponseGrep.Extract("", "", "", "((.|\n)*z)", false, false, 0)), null);
            Object[] v = g.evaluate(big, null);
            Expect.equal(v[0], false, "grep-match: no match");
            Expect.equal(v[1], "", "grep-extract: nothing extracted");
        });
    }
}
