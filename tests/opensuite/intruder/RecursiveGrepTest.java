package opensuite.intruder;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/** Tests the Recursive grep chain: where the next payload is found, and when the chain ends. */
public final class RecursiveGrepTest {

    private static HttpMessage answer(String body) {
        return new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nX-Next: header-value\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
    }

    private static RecursiveGrepChain.Settings by(String start, String end, String regex) {
        return new RecursiveGrepChain.Settings("first", start, end, regex, 100, true, false);
    }

    public void run() {
        Harness.suite("recursive grep");

        Harness.test("the next payload is the text between start after and end at", () -> {
            RecursiveGrepChain c = new RecursiveGrepChain(by("next=\"", "\"", ""));
            Expect.equal(c.first(), "first", "initial payload");
            Expect.equal(c.next(answer("<a next=\"two\">")), "two", "found");
        });

        Harness.test("with no end at the payload runs to the end of the line", () -> {
            Expect.equal(new RecursiveGrepChain(by("next=", "", "")).next(answer("next=abc\r\nmore")), "abc", "line end");
        });

        Harness.test("a regular expression gives its first group", () -> {
            Expect.equal(new RecursiveGrepChain(by("", "", "id-(\\d+)")).next(answer("see id-42 here")), "42", "group");
        });

        Harness.test("nothing found ends the chain", () -> {
            RecursiveGrepChain c = new RecursiveGrepChain(by("next=", "&", ""));
            Expect.isNull(c.next(answer("no marker here")), "ended");
        });

        Harness.test("the same payload twice in a row ends the chain, unless that is switched off", () -> {
            RecursiveGrepChain on = new RecursiveGrepChain(by("next=", "&", ""));
            on.first();
            Expect.equal(on.next(answer("next=a&")), "a", "new");
            Expect.isNull(on.next(answer("next=a&")), "repeated");
            RecursiveGrepChain.Settings s = by("next=", "&", "");
            RecursiveGrepChain off = new RecursiveGrepChain(new RecursiveGrepChain.Settings(s.initial(), s.startAfter(), s.endAt(), s.regex(), 100, false, false));
            off.first();
            Expect.equal(off.next(answer("next=a&")), "a", "new");
            Expect.equal(off.next(answer("next=a&")), "a", "repeat allowed");
        });

        Harness.test("headers are searched unless excluded", () -> {
            RecursiveGrepChain.Settings s = by("X-Next: ", "", "");
            Expect.equal(new RecursiveGrepChain(s).next(answer("body")), "header-value", "header found");
            RecursiveGrepChain body = new RecursiveGrepChain(new RecursiveGrepChain.Settings("first", "X-Next: ", "", "", 100, true, true));
            Expect.isNull(body.next(answer("body")), "not in the body");
        });

        Harness.test("the limit is the maximum requests, capped, and 100 when blank or zero", () -> {
            Expect.equal(new RecursiveGrepChain.Settings("a", "x", "", "", 7, true, false).limit(), 7, "given");
            Expect.equal(new RecursiveGrepChain.Settings("a", "x", "", "", 0, true, false).limit(), 100, "zero");
            Expect.equal(new RecursiveGrepChain.Settings("a", "x", "", "", Integer.MAX_VALUE, true, false).limit(), AttackEngine.MAX_REQUESTS, "capped");
        });

        Harness.test("the settings say what is wrong before the attack starts", () -> {
            Expect.isNull(by("x", "", "").problem(), "fine");
            Expect.isTrue(by("", "", "").problem().contains("where the next payload is"), "no rule");
            Expect.isTrue(by("", "", "(").problem().contains("regular expression"), "bad regex");
            Expect.isTrue(new RecursiveGrepChain.Settings("", "x", "", "", 100, true, false).problem().contains("initial payload"), "no initial payload");
        });

        Harness.test("only Sniper and Battering ram can run a chain", () -> {
            Expect.isNull(RecursiveGrepChain.refusal(AttackType.SNIPER), "sniper");
            Expect.isNull(RecursiveGrepChain.refusal(AttackType.BATTERING_RAM), "battering ram");
            Expect.equal(RecursiveGrepChain.refusal(AttackType.PITCHFORK),
                    "Recursive grep needs a Sniper or Battering ram attack: the next payload depends on the previous response.", "pitchfork");
            Expect.notNull(RecursiveGrepChain.refusal(AttackType.CLUSTER_BOMB), "cluster bomb");
        });
    }
}
