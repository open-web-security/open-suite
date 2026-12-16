package opensuite.proxy;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.List;

/**
 * A rule's pattern is the user's and the message a target's: a pattern that backtracks without end
 * on a message must give up, and leave the message as it was, not hold the connection for good.
 */
public final class RuleBacktrackingTest {

    /** Takes exponential time on a run of a's that ends in anything but b. */
    private static final String HUNGRY = "(.*a){20}b";
    private static final String RUN = "a".repeat(40) + "!";

    public void run() {
        Harness.suite("proxy rules on hostile messages");

        Harness.test("a match and replace rule that backtracks without end leaves the message alone", () -> {
            HttpMessage response = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + RUN.length() + "\r\n\r\n" + RUN));
            MatchReplaceRule rule = new MatchReplaceRule(true, MatchReplaceRule.RESP_BODY, HUNGRY, "X", "");
            long t0 = System.nanoTime();
            MatchReplaceRule.applyAll(List.of(rule), response, false);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Expect.equal(response.bodyText(), RUN, "the body is as it was");
            Expect.isTrue(ms < 20_000, "gave up within seconds, took " + ms + " ms");
        });

        Harness.test("an intercept condition that backtracks without end does not match instead of holding the message", () -> {
            HttpMessage request = new HttpMessage(Bytes.bytes("GET /" + RUN + " HTTP/1.1\r\nHost: t.test\r\n\r\n"));
            ProxyRule rule = new ProxyRule(true, "or", "URL", "matches", HUNGRY);
            long t0 = System.nanoTime();
            boolean hit = rule.test(new HttpService("t.test", 80, false), request, null, "", false, false, null);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Expect.isTrue(!hit, "no match");
            Expect.isTrue(ms < 20_000, "gave up within seconds, took " + ms + " ms");
        });
    }
}
