package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** A user's expression on text from a target: it finds what it should, and gives up when it must. */
public final class GuardedPatternTest {

    /** Takes exponential time on a run of a's that ends in anything but b. */
    static final String HUNGRY = "(.*a){20}b";
    static final String RUN = "a".repeat(40) + "!";
    /** The same expression on a run short enough to finish at once. */
    static final String SHORT_RUN = "a".repeat(12) + "!";

    private static long ms(Runnable r) {
        long t0 = System.nanoTime();
        r.run();
        return (System.nanoTime() - t0) / 1_000_000;
    }

    /** An expression no other test has made, so what is shared between tests does not decide the outcome. */
    private static String unique(String regex) { return "(?:" + regex + ")|nope" + System.nanoTime(); }

    /** Make the pattern use up its strikes on {@code text}. */
    private static void exhaust(GuardedPattern p, String text) { for (int i = 0; i < GuardedPattern.STRIKES; i++) p.find(text); }

    public void run() {
        Harness.suite("guarded patterns");

        Harness.test("an expression that behaves finds, matches, extracts, replaces and lists spans as a pattern does", () -> {
            GuardedPattern p = GuardedPattern.compile("b(\\d+)", Pattern.CASE_INSENSITIVE);
            Expect.isTrue(p.find("xx B42 yy"), "found, in any case");
            Expect.isTrue(!p.find("none"), "not found");
            Expect.isTrue(!p.matches("xx B42 yy") && p.matches("b7"), "matches is the whole text");
            Expect.equal(p.first("a b15 b16").group(1), "15", "the group of the first match");
            Expect.isTrue(p.first("none") == null, "no first match");
            Expect.equal(p.replaceAll("a b1 b2", "$1"), "a $1 $1", "the replacement is as written, not a group reference");
            Expect.equal(p.replaceAll("none", "x"), "none", "nothing to replace");
            List<int[]> spans = p.spans("b1 xx b22");
            Expect.equal(spans.size(), 2, "two spans");
            Expect.equal(spans.get(0)[0] + "-" + spans.get(0)[1] + " " + spans.get(1)[0] + "-" + spans.get(1)[1], "0-2 6-9", "where");
            Expect.isTrue(!p.gaveUp(), "never gave up");
            Expect.equal(p.regex(), "b(\\d+)", "the expression");
        });

        Harness.test("spans leaves out an empty match and goes on past it, as the editor's search always did", () -> {
            GuardedPattern p = GuardedPattern.compile("x*", 0);
            List<int[]> spans = p.spans("axxb");
            Expect.equal(spans.size(), 1, "one span");
            Expect.equal(spans.get(0)[0] + "-" + spans.get(0)[1], "1-3", "the run of x");
            Expect.isTrue(GuardedPattern.compile("x*", 0).spans("").isEmpty(), "nothing in nothing");
            Expect.isTrue(GuardedPattern.compile("^", 0).spans("abc").isEmpty(), "an expression that only matches nothing finds nothing");
        });

        Harness.test("an expression that does not compile is refused when made, and a term that does not compile gives none", () -> {
            try { GuardedPattern.compile("(", 0); Expect.isTrue(false, "should not compile"); }
            catch (java.util.regex.PatternSyntaxException expected) { /* refused */ }
            try { GuardedPattern.shared("(", 0, 500); Expect.isTrue(false, "should not compile"); }
            catch (java.util.regex.PatternSyntaxException expected) { /* refused, and not kept */ }
            Expect.isTrue(GuardedPattern.forTerm("(", false) == null, "no pattern for a term that is not one");
            Expect.isTrue(GuardedPattern.forTerm("ok", false).find("OK"), "a good term, in any case");
            Expect.isTrue(!GuardedPattern.forTerm("ok", true).find("OK"), "a good term, in the case given");
        });

        Harness.test("an expression is given up on only after its strikes in a row, and then costs nothing", () -> {
            GuardedPattern p = GuardedPattern.compile(HUNGRY, 0, 150);
            for (int i = 1; i < GuardedPattern.STRIKES; i++) {
                Expect.isTrue(!p.find(RUN), "no match");
                Expect.isTrue(!p.gaveUp(), "still in use after " + i + " strikes");
            }
            long last = ms(() -> p.find(RUN));
            Expect.isTrue(last < 5_000, "a call gave up on its text within seconds: " + last + " ms");
            Expect.isTrue(p.gaveUp(), "given up on after " + GuardedPattern.STRIKES);
            long rest = ms(() -> { for (int i = 0; i < 1000; i++) { p.find(RUN); p.matches(RUN); p.first(RUN); p.replaceAll(RUN, "x"); p.spans(RUN); } });
            Expect.isTrue(rest < 3_000, "five thousand more calls took " + rest + " ms, not five thousand waits");
            Expect.equal(p.replaceAll(RUN, "x"), RUN, "text is left as it was");
            Expect.isTrue(p.first(RUN) == null && !p.matches(RUN) && p.spans(RUN).isEmpty(), "and nothing is found");
        });

        Harness.test("every way in strikes the same: find, matches, first, replaceAll and spans", () -> {
            for (int way = 0; way < 5; way++) {
                GuardedPattern p = GuardedPattern.compile(HUNGRY, 0, 100);
                for (int i = 0; i < GuardedPattern.STRIKES; i++) {
                    switch (way) {
                        case 0 -> Expect.isTrue(!p.find(RUN), "find");
                        case 1 -> Expect.isTrue(!p.matches(RUN), "matches");
                        case 2 -> Expect.isTrue(p.first(RUN) == null, "first");
                        case 3 -> Expect.equal(p.replaceAll(RUN, "x"), RUN, "replaceAll");
                        default -> Expect.isTrue(p.spans(RUN).isEmpty(), "spans");
                    }
                }
                Expect.isTrue(p.gaveUp(), "given up on by way " + way);
            }
        });

        Harness.test("a text the pattern cannot get through now and then does not end it, but texts it cannot get through in a run do", () -> {
            GuardedPattern p = GuardedPattern.compile(HUNGRY, 0, 150);
            for (int round = 0; round < GuardedPattern.STRIKES - 1; round++) {
                p.find(RUN);
                Expect.isTrue(!p.find(SHORT_RUN), "the short text has no match");
            }
            Expect.isTrue(!p.gaveUp(), "still in use with one strike short, whatever it got through between");
            Expect.isTrue(GuardedPattern.compile("(.*a){3}!", 0, 150).find(SHORT_RUN), "and a pattern of this kind still matches what it should");
            GuardedPattern alternating = GuardedPattern.compile(HUNGRY, 0, 100);
            for (int i = 0; i < GuardedPattern.STRIKES; i++) { alternating.find(RUN); alternating.find(SHORT_RUN); }
            Expect.isTrue(alternating.gaveUp(), "a pattern that takes too long on every other text is given up on: texts it gets through do not forgive");
        });

        Harness.test("an expression that overflows the stack is a strike, not an error", () -> {
            GuardedPattern p = GuardedPattern.compile("(.|\\n)*x", 0);
            String big = "a".repeat(400_000);
            for (int i = 0; i < GuardedPattern.STRIKES; i++) Expect.isTrue(!p.find(big), "no match and no error");
            Expect.isTrue(p.gaveUp(), "and given up on after its strikes");
            Expect.isTrue(GuardedPattern.compile("(.|\\n)*z", 0).find("aaz"), "a short text it can handle still matches");
        });

        Harness.test("spans keeps what it found before the pattern ran out of time", () -> {
            GuardedPattern p = GuardedPattern.compile("aaa|(.*a){20}b", 0, 300);
            List<int[]> found = p.spans("aaa " + "a".repeat(40) + "!");
            Expect.isTrue(found.size() >= 1 && found.get(0)[0] == 0 && found.get(0)[1] == 3, "the first span was kept: " + found.size());
        });

        Harness.test("an expression given up on is tried again after the time set, and given up on again if it still takes too long", () -> {
            GuardedPattern p = GuardedPattern.compile(HUNGRY, 0, 100, 1000);
            exhaust(p, RUN);
            Expect.isTrue(p.gaveUp(), "given up");
            try { Thread.sleep(1200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            Expect.isTrue(!p.gaveUp(), "free to be tried again");
            Expect.isTrue(!p.find(SHORT_RUN), "and it works on a text it can handle");
            exhaust(p, RUN);
            Expect.isTrue(p.gaveUp(), "given up on again when it still takes too long");
        });

        Harness.test("giving up is told once to whoever listens, with the expression and the time it is left alone", () -> {
            List<String> told = new ArrayList<>();
            GuardedPattern.setNotice(told::add);
            try {
                GuardedPattern p = GuardedPattern.compile(HUNGRY, 0, 100, 60_000);
                exhaust(p, RUN);
                p.find(RUN); p.find(RUN);
                Expect.equal(told.size(), 1, "told once: " + told);
                Expect.isTrue(told.get(0).contains(HUNGRY) && told.get(0).contains("60 seconds") && told.get(0).contains("finds and changes nothing"), told.get(0));
                GuardedPattern.setNotice(m -> { throw new IllegalStateException("a listener that fails"); });
                exhaust(GuardedPattern.compile(HUNGRY, 0, 100), RUN);
            } finally { GuardedPattern.setNotice(null); }
        });

        Harness.test("the suite shows an expression it gave up on among its alerts", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                exhaust(GuardedPattern.compile(HUNGRY, 0, 100), RUN);
                boolean shown = ctx.alerts().stream().anyMatch(a -> a.tool.equals("expressions") && a.message.contains(HUNGRY) && a.message.contains("left alone"));
                Expect.isTrue(shown, "an alert from the expressions: " + ctx.alerts().size());
            } finally { GuardedPattern.setNotice(null); }
        });

        Harness.test("a steady pattern is never given up on: each text gets its time, and one it can get through is still found after many it could not", () -> {
            // The second way in is one a text can meet at once, so what is found afterwards does not hang on the machine's speed.
            String tag = "ok" + System.nanoTime();
            GuardedPattern p = GuardedPattern.steady("(?:" + HUNGRY + ")|" + tag, 0, 60);
            long took = ms(() -> { for (int i = 0; i < GuardedPattern.STRIKES * 2; i++) Expect.isFalse(p.find(RUN), "text " + i + " is not found"); });
            Expect.isTrue(took >= 60L * GuardedPattern.STRIKES * 2 - 60, "every text was given its time: " + took + " ms");
            Expect.isFalse(p.gaveUp(), "it is not given up on");
            Expect.isTrue(p.find("say " + tag), "a text that holds it is found");
            Expect.equal(p.replaceAll("say " + tag, "-"), "say -", "and replaced");
            Expect.isTrue(p.matchesOrUnsure(RUN), "where not knowing must not pass, a text it cannot get through still counts as met");
            Expect.isFalse(GuardedPattern.steady("zzz", 0, 60).matchesOrUnsure("abc"), "and a text it can judge is judged");
        });

        Harness.test("a steady pattern tells of a text it could not get through, once and not for every text", () -> {
            List<String> told = new ArrayList<>();
            GuardedPattern.setNotice(told::add);
            try {
                GuardedPattern p = GuardedPattern.steady(HUNGRY, 0, 60);
                for (int i = 0; i < 5; i++) p.find(RUN);
                Expect.equal(told.size(), 1, "told once: " + told);
                Expect.isTrue(told.get(0).contains(HUNGRY) && told.get(0).contains("was not applied to it") && told.get(0).contains("still tried on every other text"), told.get(0));
            } finally { GuardedPattern.setNotice(null); }
        });

        Harness.test("a shared steady pattern is made once, and is not the one a filter shares", () -> {
            String regex = unique("steady");
            GuardedPattern a = GuardedPattern.sharedSteady(regex, 0, 500), b = GuardedPattern.sharedSteady(regex, 0, 500);
            Expect.isTrue(a == b, "one pattern for one expression");
            Expect.isTrue(a != GuardedPattern.shared(regex, 0, 500), "a filter's pattern of the same expression is another: it may be given up on");
        });

        Harness.test("a shared pattern is made once per expression, flags and limit, and remembers it was given up on", () -> {
            String x = unique("x+y");
            GuardedPattern a = GuardedPattern.shared(x, 0, 500), b = GuardedPattern.shared(x, 0, 500);
            Expect.isTrue(a == b, "the same");
            Expect.isTrue(a != GuardedPattern.shared(x, Pattern.CASE_INSENSITIVE, 500), "another flag, another pattern");
            Expect.isTrue(a != GuardedPattern.shared(x, 0, 600), "another limit, another pattern");
            String slow = unique(HUNGRY);
            exhaust(GuardedPattern.shared(slow, 0, 150), RUN);
            Expect.isTrue(GuardedPattern.shared(slow, 0, 150).gaveUp(), "a second asker finds it given up on");
            GuardedPattern t1 = GuardedPattern.forTerm(unique(HUNGRY), false);
            exhaust(t1, RUN);
            Expect.isTrue(GuardedPattern.forTerm(t1.regex(), false).gaveUp(), "a term typed again, or a copy of a filter, finds it given up on");
            Expect.isTrue(GuardedPattern.forTerm(t1.regex(), true) != t1, "the other case rule is another pattern");
        });

        Harness.test("the shared patterns are bounded, and a pattern pushed out is made again and works", () -> {
            String first = unique("first-one");
            GuardedPattern held = GuardedPattern.shared(first, 0, 500);
            for (int i = 0; i < GuardedPattern.SHARED_MOST + 20; i++) GuardedPattern.shared(unique("p" + i), 0, 500);
            GuardedPattern again = GuardedPattern.shared(first, 0, 500);
            Expect.isTrue(again != held, "the oldest was let go");
            Expect.isTrue(again.find("a first-one b"), "and the new one works");
        });

        Harness.test("patterns are safe to use from many threads, one of which is given up on", () -> {
            GuardedPattern bad = GuardedPattern.compile(HUNGRY, 0, 100);
            GuardedPattern fine = GuardedPattern.compile("a+", 0);
            java.util.concurrent.atomic.AtomicInteger wrong = new java.util.concurrent.atomic.AtomicInteger();
            Thread[] ts = new Thread[8];
            for (int i = 0; i < ts.length; i++) {
                ts[i] = new Thread(() -> {
                    for (int k = 0; k < 20; k++) { bad.find(RUN); if (!fine.find("baab")) wrong.incrementAndGet(); }
                });
                ts[i].start();
            }
            try { for (Thread t : ts) t.join(30_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            Expect.equal(wrong.get(), 0, "a good pattern failed beside a bad one");
            Expect.isTrue(bad.gaveUp(), "the bad one was given up on");
        });
    }
}
