package opensuite.proxy;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/** Trying a match and replace rule on a sample: the result is what the proxy would make of it, and the note says why when nothing changed. */
public final class RuleTrialTest {

    private static MatchReplaceRule rule(String type, String match, String replace) {
        return new MatchReplaceRule(true, type, match, replace, "");
    }

    private static final String REQ = "GET /a?x=1 HTTP/1.1\nHost: example.test\nUser-Agent: curl\n\nbody=1";
    private static final String RESP = "HTTP/1.1 200 OK\nSet-Cookie: sid=1\nContent-Length: 5\n\nhello";

    public void run() {
        Harness.suite("match and replace rule trial");

        Harness.test("a request header rule changes the sample as the proxy would, and says so", () -> {
            RuleTrial.Outcome o = RuleTrial.run(rule(MatchReplaceRule.REQ_HEADER, "^User-Agent.*$", "User-Agent: test"), REQ);
            Expect.isTrue(o.changed(), "changed");
            Expect.isTrue(o.output().contains("User-Agent: test\nHost") || o.output().contains("User-Agent: test"), "the header is replaced: " + o.output());
            Expect.isTrue(o.output().contains("Host: example.test") && o.output().endsWith("body=1"), "the rest is as it was");
            Expect.equal(o.note(), "Changed.", "the note");
        });

        Harness.test("a rule that does not match says so, and leaves the sample as typed", () -> {
            RuleTrial.Outcome o = RuleTrial.run(rule(MatchReplaceRule.REQ_HEADER, "^X-Nope.*$", ""), REQ);
            Expect.isFalse(o.changed(), "unchanged");
            Expect.equal(o.output(), REQ, "same text");
            Expect.isTrue(o.note().startsWith("No change"), o.note());
        });

        Harness.test("a disabled rule is still tried", () -> {
            MatchReplaceRule r = rule(MatchReplaceRule.REQ_BODY, "body", "form");
            r.enabled = false;
            Expect.isTrue(RuleTrial.run(r, REQ).output().endsWith("form=1"), "applied");
            Expect.isFalse(r.enabled, "and the rule itself is left as it was");
        });

        Harness.test("the rule given is not changed by trying it", () -> {
            MatchReplaceRule r = rule(MatchReplaceRule.REQ_BODY, "body", "form");
            RuleTrial.run(r, REQ);
            Expect.equal(r.match + "/" + r.replace + "/" + r.type, "body/form/" + MatchReplaceRule.REQ_BODY, "same fields");
        });

        Harness.test("literal rules match the characters as typed; regex rules read them as a pattern", () -> {
            MatchReplaceRule lit = rule(MatchReplaceRule.REQ_BODY, "b.dy", "X");
            lit.literal = true;
            Expect.isFalse(RuleTrial.run(lit, REQ).changed(), "'.' is a dot when literal");
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "b.dy", "X"), REQ).changed(), "'.' is any character as a pattern");
        });

        Harness.test("a replacement is text: a dollar sign is not a group reference, as in the proxy", () -> {
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "(body)", "$1!"), REQ).output().endsWith("$1!=1"), "kept as typed");
        });

        Harness.test("an empty match adds a header for a header rule, and does nothing for the others, with a note", () -> {
            RuleTrial.Outcome add = RuleTrial.run(rule(MatchReplaceRule.REQ_HEADER, "", "Origin: x.test"), REQ);
            Expect.isTrue(add.changed() && add.output().contains("Origin: x.test"), "header added: " + add.output());
            RuleTrial.Outcome none = RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "", "x"), REQ);
            Expect.isFalse(none.changed(), "unchanged");
            Expect.isTrue(none.note().contains("Match is empty"), none.note());
        });

        Harness.test("response header, response body and request first line rules", () -> {
            Expect.isFalse(RuleTrial.run(rule(MatchReplaceRule.RESP_HEADER, "^Set-Cookie.*$", ""), RESP).output().contains("Set-Cookie"), "cookie header removed");
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.RESP_BODY, "hello", "bye"), RESP).output().endsWith("bye"), "body");
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.REQ_FIRST_LINE, "GET", "POST"), REQ).output().startsWith("POST /a?x=1 HTTP/1.1\n"), "first line");
        });

        Harness.test("WebSocket rules go by direction", () -> {
            RuleTrial.Outcome both = RuleTrial.run(rule(MatchReplaceRule.WS_BOTH, "role=user", "role=admin"), "{role=user}");
            Expect.equal(both.output(), "{role=admin}", "both directions");
            RuleTrial.Outcome toClient = RuleTrial.run(rule(MatchReplaceRule.WS_TO_CLIENT, "ping", "pong"), "ping");
            Expect.equal(toClient.output(), "pong", "a to-client rule is tried on a message to the client");
        });

        Harness.test("a pattern that is not valid is used as plain text, and the note says so", () -> {
            RuleTrial.Outcome o = RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "(body", "x"), "GET / HTTP/1.1\n\n(body=1");
            Expect.equal(o.output().endsWith("x=1"), true, "found as text: " + o.output());
            Expect.isTrue(o.note().contains("not a valid regular expression") && o.note().contains("plain text"), o.note());
        });

        Harness.test("a request rule tried on a response sample, and the reverse, is flagged", () -> {
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "hello", "x"), RESP).note().contains("looks like a response"), "request rule, response sample");
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.RESP_BODY, "body", "x"), REQ).note().contains("looks like a request"), "response rule, request sample");
        });

        Harness.test("line endings of the sample are made what a message has, and shown as lines", () -> {
            RuleTrial.Outcome o = RuleTrial.run(rule(MatchReplaceRule.REQ_HEADER, "^Host.*$", "Host: other.test"), REQ.replace("\n", "\r\n"));
            Expect.isTrue(o.output().contains("Host: other.test\nUser-Agent: curl\n\n"), "no stray carriage returns: " + o.output().replace("\r", "<CR>"));
        });

        Harness.test("an empty or missing sample is not an error", () -> {
            Expect.isFalse(RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "a", "b"), "").changed(), "empty");
            Expect.isFalse(RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "a", "b"), null).changed(), "null");
            Expect.isFalse(RuleTrial.run(null, REQ).changed(), "no rule");
        });

        Harness.test("a pattern that never ends is given up on, with a note, and the dialog gets its answer", () -> {
            long was = RuleTrial.timeoutMillis;
            RuleTrial.timeoutMillis = 30;
            try {
                long t0 = System.currentTimeMillis();
                RuleTrial.Outcome o = RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "(.*a){20}b", "x"), "GET / HTTP/1.1\n\n" + "a".repeat(22) + "!");
                Expect.isTrue(o.note().contains("too long"), o.note());
                Expect.isFalse(o.changed(), "unchanged");
                Expect.isTrue(System.currentTimeMillis() - t0 < 2000, "answered at once");
            } finally { RuleTrial.timeoutMillis = was; }
        });

        Harness.test("each type has a sample of its own kind", () -> {
            for (String t : MatchReplaceRule.TYPES) {
                String s = RuleTrial.sampleFor(t);
                Expect.equal(s.startsWith("HTTP/"), t.startsWith("response"), t);
            }
            Expect.isFalse(RuleTrial.sampleFor(MatchReplaceRule.WS_BOTH).startsWith("HTTP/"), "a WebSocket sample is a message");
        });
    }
}
