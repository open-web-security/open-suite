package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * A rule's pattern is the user's and the message a target's: a pattern that backtracks without end
 * on a message must give up, and leave the message as it was, not hold the connection for good.
 */
public final class RuleBacktrackingTest {

    /** Takes exponential time on a run of a's that ends in anything but b. */
    private static final String HUNGRY = "(.*a){20}b";
    /** An expression no other test has used, so what is shared between tests does not decide the outcome. */
    private static String unique(String regex) { return "(?:" + regex + ")|nope" + System.nanoTime(); }
    private static final String RUN = "a".repeat(40) + "!";

    private static long ms(Runnable r) {
        long t0 = System.nanoTime();
        r.run();
        return (System.nanoTime() - t0) / 1_000_000;
    }

    private static osertsuite.core.LogEntry entry(String body) {
        HttpService svc = new HttpService("t.test", 80, false);
        osertsuite.core.LogEntry e = new osertsuite.core.LogEntry("proxy", svc, new HttpMessage(Bytes.bytes("GET /x HTTP/1.1\r\nHost: t.test\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\n\r\n" + body)));
        return e;
    }

    public void run() {
        Harness.suite("proxy rules on hostile messages");

        Harness.test("a rule whose pattern backtracks without end leaves that message as it was within its time, and is applied to the next all the same", () -> {
            String tag = "nope" + System.nanoTime();
            MatchReplaceRule rule = new MatchReplaceRule(true, MatchReplaceRule.RESP_BODY, "(?:" + HUNGRY + "x)|" + tag, "X", "");
            long took = ms(() -> {
                for (int i = 0; i <= osertsuite.core.GuardedPattern.STRIKES; i++) {
                    HttpMessage response = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + RUN.length() + "\r\n\r\n" + RUN));
                    MatchReplaceRule.applyAll(List.of(rule), response, false);
                    Expect.equal(response.bodyText(), RUN, "message " + i + " is as it was");
                }
            });
            Expect.isTrue(took >= MatchReplaceRule.REPLACE_LIMIT_MS * osertsuite.core.GuardedPattern.STRIKES, "each message was given its time: " + took + " ms");
            Expect.isTrue(took < MatchReplaceRule.REPLACE_LIMIT_MS * (osertsuite.core.GuardedPattern.STRIKES + 3), "and no more than its time: " + took + " ms");
            // A rule that rewrites messages is never left alone: a target cannot switch it off with a few slow answers.
            String body = "say " + tag + " here";
            HttpMessage next = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
            MatchReplaceRule.applyAll(List.of(rule), next, false);
            Expect.equal(next.bodyText(), "say X here", "the message after them is rewritten");
        });

        Harness.test("a rule that works goes on working beside one that ran out of time", () -> {
            MatchReplaceRule bad = new MatchReplaceRule(true, MatchReplaceRule.RESP_BODY, unique(HUNGRY + "y"), "X", "");
            MatchReplaceRule good = new MatchReplaceRule(true, MatchReplaceRule.RESP_BODY, "a{3}", "-", "");
            HttpMessage response = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 41\r\n\r\n" + RUN));
            MatchReplaceRule.applyAll(List.of(bad, good), response, false);
            Expect.isTrue(response.bodyText().startsWith("-") && response.bodyText().endsWith("!"), "the good rule applied: " + response.bodyText());
        });

        Harness.test("a header rule and a rule with a replacement that holds a dollar sign or a backslash keep their meaning", () -> {
            HttpMessage m = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: t.test\r\nX-A: one\r\n\r\n"));
            MatchReplaceRule.applyAll(List.of(new MatchReplaceRule(true, MatchReplaceRule.REQ_HEADER, "^X-A: one$", "X-A: $1\\two", "")), m, true);
            Expect.equal(m.header("X-A"), "$1\\two", "the replacement is as written");
        });

        Harness.test("a condition that backtracks without end does not match that message within its time, and judges the next all the same", () -> {
            String tag = "nope" + System.nanoTime();
            ProxyRule rule = new ProxyRule(true, "or", "URL", "matches", "(?:" + HUNGRY + "z)|" + tag);
            HttpMessage request = new HttpMessage(Bytes.bytes("GET /" + RUN + " HTTP/1.1\r\nHost: t.test\r\n\r\n"));
            long took = ms(() -> { for (int i = 0; i <= osertsuite.core.GuardedPattern.STRIKES; i++) Expect.isTrue(!rule.test(new HttpService("t.test", 80, false), request, null, "", false, false, null), "no match " + i); });
            Expect.isTrue(took >= ProxyRule.MATCH_LIMIT_MS * osertsuite.core.GuardedPattern.STRIKES, "each message was given its time: " + took + " ms");
            Expect.isTrue(took < ProxyRule.MATCH_LIMIT_MS * (osertsuite.core.GuardedPattern.STRIKES + 3), "and no more than its time: " + took + " ms");
            // A condition that holds messages is never left alone either.
            HttpMessage wanted = new HttpMessage(Bytes.bytes("GET /" + tag + " HTTP/1.1\r\nHost: t.test\r\n\r\n"));
            Expect.isTrue(rule.test(new HttpService("t.test", 80, false), wanted, null, "", false, false, null), "the message after them is matched");
            ProxyRule fine = new ProxyRule(true, "or", "URL", "matches", "a{5}");
            Expect.isTrue(fine.test(new HttpService("t.test", 80, false), request, null, "", false, false, null), "a condition that works still matches");
            ProxyRule broken = new ProxyRule(true, "or", "URL", "matches", "(");
            Expect.isTrue(!broken.test(new HttpService("t.test", 80, false), request, null, "", false, false, null), "one that does not compile is read as plain text");
        });

        Harness.test("the history search on a hundred rows costs one wait, and rows that do not match stay out", () -> {
            HistoryFilter f = new HistoryFilter();
            f.searchTerm = unique(HUNGRY + "q"); f.searchRegex = true;
            long took = ms(() -> { for (int i = 0; i < 100; i++) Expect.isTrue(!f.test(entry(RUN)), "row " + i + " is out"); });
            Expect.isTrue(took < osertsuite.core.GuardedPattern.LIMIT_MS * (osertsuite.core.GuardedPattern.STRIKES + 2), "a hundred rows took " + took + " ms");
            HistoryFilter ok = new HistoryFilter();
            ok.searchTerm = "a{3}!"; ok.searchRegex = true;
            Expect.isTrue(ok.test(entry(RUN)), "a search that works finds the row");
            ok.searchTerm = "("; 
            Expect.isTrue(!ok.test(entry(RUN)), "a search that does not compile finds nothing");
            ok.searchTerm = "A{3}!"; ok.searchCaseSensitive = true;
            Expect.isTrue(!ok.test(entry(RUN)), "and the case rule is kept");
            Expect.isTrue(!f.copy().test(entry(RUN)) && f.copy().test(entry(RUN)) == false, "a copy of the filter has the same search");
        });

        Harness.test("the WebSocket search on a hundred messages costs one wait", () -> {
            osertsuite.websocket.WsHistoryFilter f = new osertsuite.websocket.WsHistoryFilter();
            f.searchTerm = unique(HUNGRY + "q"); f.searchRegex = true;
            osertsuite.core.WebSocketMessage m = new osertsuite.core.WebSocketMessage(1, "t.test", osertsuite.core.WebSocketMessage.Direction.S2C,
                    osertsuite.core.WebSocketMessage.Op.TEXT, Bytes.bytes(RUN), false);
            long took = ms(() -> { for (int i = 0; i < 100; i++) Expect.isTrue(!f.test(m), "message " + i + " is out"); });
            Expect.isTrue(took < osertsuite.core.GuardedPattern.LIMIT_MS * (osertsuite.core.GuardedPattern.STRIKES + 2), "a hundred messages took " + took + " ms");
            f.searchTerm = "a{3}!";
            Expect.isTrue(f.test(m), "a search that works finds the message");
        });

        Harness.test("a scan refuses an address when its limit cannot be applied, and applies a limit that works", () -> {
            osertsuite.core.ScanTask t = new osertsuite.core.ScanTask(osertsuite.core.ScanTask.Type.AUDIT, "t", "c");
            t.setReach(List.of("http://t\\.test/.*"), List.of(unique(HUNGRY + "z")));
            String trap = "http://t.test/" + RUN;
            long took = ms(() -> { for (int i = 0; i <= osertsuite.core.GuardedPattern.STRIKES; i++) Expect.isTrue(t.refuses(trap), "an address an exclusion cannot be applied to is left alone, request " + i); });
            Expect.isTrue(took < 20_000, "within seconds: " + took + " ms");
            // The exclusion is still applied to every other address: one it does not cover is in reach as before.
            Expect.isTrue(!t.refuses("http://t.test/ok"), "an address the exclusion can be applied to, and does not cover, is not refused after them");
            osertsuite.core.ScanTask works = new osertsuite.core.ScanTask(osertsuite.core.ScanTask.Type.AUDIT, "t", "c");
            works.setReach(List.of("http://t\\.test/.*"), List.of("http://t\\.test/private.*"));
            Expect.isTrue(!works.refuses("http://t.test/public"), "an address in reach");
            Expect.isTrue(!works.refuses("http://t.test/public?q=1"), "and with a query");
            Expect.isTrue(works.refuses("http://t.test/private/x"), "an address barred");
            Expect.isTrue(works.refuses("http://other.test/"), "an address out of reach");
        });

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
