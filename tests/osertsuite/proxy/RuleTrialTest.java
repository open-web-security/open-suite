package osertsuite.proxy;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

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
            Expect.isTrue(o.output().contains("User-Agent: test\n\nbody=1") || o.output().contains("User-Agent: test\nAccept") || o.output().contains("User-Agent: test"), "the header is replaced: " + o.output());
            Expect.isTrue(o.output().contains("Host: example.test") && o.output().endsWith("body=1"), "the rest is as it was");
            Expect.equal(o.note(), "Changed.", "the note");
        });

        Harness.test("the stock browser rules are Edge, iOS and Android of today, all off, and each rewrites the User-Agent", () -> {
            List<MatchReplaceRule> stock = MatchReplaceRule.defaults();
            Expect.equal(stock.get(0).comment + "|" + stock.get(1).comment + "|" + stock.get(2).comment, "Emulate Edge|Emulate iOS|Emulate Android", "names");
            Expect.isTrue(stock.get(0).replace.endsWith("Chrome/145.0.0.0 Safari/537.36 Edg/145.0.0.0"), "Edge: " + stock.get(0).replace);
            Expect.isTrue(stock.get(1).replace.contains("iPhone OS 18_6") && stock.get(1).replace.contains("Version/26.0"), "iOS: " + stock.get(1).replace);
            Expect.isTrue(stock.get(2).replace.endsWith("Chrome/145.0.0.0 Mobile Safari/537.36"), "Android: " + stock.get(2).replace);
            for (MatchReplaceRule r : stock) Expect.isFalse(r.enabled, "off until wanted: " + r.comment);
            for (int i = 0; i < 3; i++) {
                RuleTrial.Outcome o = RuleTrial.run(stock.get(i), REQ);
                Expect.isTrue(o.output().contains(stock.get(i).replace + "\n"), "rewrites the header: " + o.output());
            }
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

        Harness.test("a header added by a rule with an empty Match stands on its own line, in the proxy's own code", () -> {
            osertsuite.core.HttpMessage m = new osertsuite.core.HttpMessage("GET / HTTP/1.1\r\nHost: x\r\n\r\nbody".getBytes());
            MatchReplaceRule.applyAll(List.of(rule(MatchReplaceRule.REQ_HEADER, "", "Origin: o")), m, true);
            Expect.equal(new String(m.raw()), "GET / HTTP/1.1\r\nHost: x\r\nOrigin: o\r\n\r\nbody", "after the last header, before the blank line");
            osertsuite.core.HttpMessage r = new osertsuite.core.HttpMessage("HTTP/1.1 200 OK\r\nA: b\r\n\r\n".getBytes());
            MatchReplaceRule.applyAll(List.of(rule(MatchReplaceRule.RESP_HEADER, "", "X-XSS-Protection: 0\r\n")), r, false);
            Expect.equal(new String(r.raw()), "HTTP/1.1 200 OK\r\nA: b\r\nX-XSS-Protection: 0\r\n\r\n", "a replacement that ends in a line end is not given a second");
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
            RuleTrial.Outcome a = RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "hello", "x"), RESP);
            Expect.isTrue(a.note().contains("looks like a response") && !a.changed(), "request rule, response sample: not applied, as in the proxy");
            RuleTrial.Outcome b = RuleTrial.run(rule(MatchReplaceRule.RESP_BODY, "body", "x"), REQ);
            Expect.isTrue(b.note().contains("looks like a request") && !b.changed(), "response rule, request sample: not applied");
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.RESP_BODY, "hello", "x"), RESP.replace("HTTP/", "http/")).changed(), "the start of a response is read in any case");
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
                // The short limit was for the spinner; a loaded machine could time this trial out too.
                RuleTrial.timeoutMillis = was;
                RuleTrial.Outcome again = RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "a", "b"), REQ);
                Expect.isTrue(again.note().contains("still running") || again.changed() || again.note().startsWith("No change"), "another trial while the first spins is refused or answered, never stacked: " + again.note());
            } finally {
                RuleTrial.timeoutMillis = was;
                Expect.isTrue(RuleTrial.awaitIdle(20_000), "the given-up trial ended by itself");
            }
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "body", "x"), REQ).changed(), "trials work again once it has");
        });

        Harness.test("letters outside ASCII are kept, and a Match with them is compared with their UTF-8 bytes, as the proxy does", () -> {
            RuleTrial.Outcome kept = RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "zzz", "x"), "POST / HTTP/1.1\n\nq=\u05e9\u05dc\u05d5\u05dd");
            Expect.isFalse(kept.changed(), "a rule that does not match leaves Hebrew as it was");
            Expect.equal(kept.output(), "POST / HTTP/1.1\n\nq=\u05e9\u05dc\u05d5\u05dd", "same text");
            RuleTrial.Outcome acc = RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "\u00e9", "e"), "POST / HTTP/1.1\n\ncaf\u00e9");
            Expect.isFalse(acc.changed(), "a one-character match does not find a two-byte letter");
            Expect.isTrue(acc.note().contains("UTF-8 bytes"), acc.note());
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "caf", "tea"), "POST / HTTP/1.1\n\ncaf\u00e9").output().endsWith("tea\u00e9"), "the rest of the text is whole");
        });

        Harness.test("a sample with no blank line is given one; a body keeps its own line ends; a head's are made a message's", () -> {
            RuleTrial.Outcome o = RuleTrial.run(rule(MatchReplaceRule.REQ_HEADER, "^X-Nope.*$", ""), "GET / HTTP/1.1\nHost: x");
            Expect.isFalse(o.changed(), "nothing matched, nothing changed: " + o.output());
            Expect.equal(o.output(), "GET / HTTP/1.1\nHost: x\n\n", "the head ends in its blank line");
            RuleTrial.Outcome add = RuleTrial.run(rule(MatchReplaceRule.REQ_HEADER, "", "Origin: x.test"), "GET / HTTP/1.1\nHost: x\n");
            Expect.isTrue(add.output().contains("Host: x\nOrigin: x.test\n\n"), "the header is added on a line of its own: " + add.output());
            RuleTrial.Outcome body = RuleTrial.run(rule(MatchReplaceRule.REQ_BODY, "}\n", "};"), "POST / HTTP/1.1\n\n{a}\n{b}\n");
            Expect.isTrue(body.changed() && body.output().endsWith("{a};{b};"), "a newline in a body match is found in a body typed with newlines: " + body.output());
        });

        Harness.test("a WebSocket message is kept as typed, line ends included", () -> {
            RuleTrial.Outcome o = RuleTrial.run(rule(MatchReplaceRule.WS_BOTH, "a\r\nb", "c"), "a\r\nb");
            Expect.equal(o.output(), "c", "the carriage return is part of the message");
            Expect.equal(RuleTrial.run(rule(MatchReplaceRule.WS_TO_SERVER, "ping", "pong"), "ping").output(), "pong", "to server");
            Expect.isTrue(RuleTrial.run(rule(MatchReplaceRule.WS_BOTH, "", "x"), "ping").note().equals("No change: the Match is empty."), "the note for an empty match is its own");
        });

        Harness.test("a body rule says that Content-Length is left as it was", () -> {
            RuleTrial.Outcome o = RuleTrial.run(rule(MatchReplaceRule.RESP_BODY, "hello", "goodbye"), RESP);
            Expect.isTrue(o.changed() && o.output().contains("Content-Length: 5") && o.note().contains("Content-Length is not changed"), o.note());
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
