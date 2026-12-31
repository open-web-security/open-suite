package osertsuite.intruder;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** The attack's result filter, on a term that is an expression. */
public final class AttackFilterRegexTest {

    private static ResultsWindow.Result result(int n, String body) {
        HttpService svc = new HttpService("t.test", 80, false);
        HttpMessage req = new HttpMessage(Bytes.bytes("GET /" + n + " HTTP/1.1\r\nHost: t.test\r\n\r\n"));
        HttpMessage res = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
        return new ResultsWindow.Result(n, "p" + n, svc, req, res, 200, body.length(), 1, null, new Object[0]);
    }

    public void run() {
        Harness.suite("attack filter on expressions");

        Harness.test("an expression finds what it describes, in any case unless told otherwise, and negated", () -> {
            AttackFilter f = new AttackFilter();
            f.term = "welcome,? \\w+"; f.regex = true;
            Expect.isTrue(f.accepts(result(1, "WELCOME, admin"), "", false), "found in any case");
            Expect.isTrue(!f.accepts(result(2, "goodbye"), "", false), "not found");
            f.caseSensitive = true;
            Expect.isTrue(!f.accepts(result(1, "WELCOME, admin"), "", false), "case sensitive");
            f.caseSensitive = false; f.negative = true;
            Expect.isTrue(!f.accepts(result(1, "WELCOME, admin"), "", false) && f.accepts(result(2, "goodbye"), "", false), "negated");
            f.negative = false; f.term = "("; 
            Expect.isTrue(!f.accepts(result(1, "("), "", false), "an expression that does not compile matches nothing");
            f.term = "payload"; f.regex = false;
            Expect.isTrue(f.accepts(result(1, "x"), "", false) == false, "a plain term still searches the payload and messages");
        });

        Harness.test("an expression that backtracks without end costs one wait over a thousand results", () -> {
            AttackFilter f = new AttackFilter();
            f.term = "(.*a){20}b"; f.regex = true;
            String body = "a".repeat(40) + "!";
            long t0 = System.nanoTime();
            for (int i = 0; i < 1000; i++) Expect.isTrue(!f.accepts(result(i, body), "", false), "result " + i + " is out");
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Expect.isTrue(ms < 5_000, "a thousand results took " + ms + " ms");
            f.term = "a{3}!";
            Expect.isTrue(f.accepts(result(1, body), "", false), "changing the term gives a pattern of its own, not the one given up on");
            Expect.isTrue(f.copy().accepts(result(1, body), "", false), "and a copy of the filter works");
        });
    }
}
