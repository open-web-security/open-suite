package osertsuite.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A regular expression of the user's, run on text from somewhere else: a response, a message, an
 * address. Some patterns backtrack for practically forever on some text, and a filter or a search
 * tries one pattern on thousands of items, so two things are bounded: each match gets
 * {@link #LIMIT_MS} (the text is read through {@link DeadlineText}), and a pattern that has used its
 * time on {@link #STRIKES} texts within {@link #RETRY_AFTER_MS} is given up on and counted as matching
 * nothing, so a table of a thousand rows costs a few waits and not a thousand, however many texts it
 * gets through between the ones it does not. A pattern given up on is tried again after the same
 * time, in case the time it took was the machine's and not the pattern's.
 *
 * <p>A pattern that overflows the stack, as {@code (.|\n)*} does on a long text, counts as a strike
 * the same way. Giving up is told to {@link #setNotice}, because what a filter was to find is not
 * found meanwhile and a user should know it. Safe to share between threads.
 *
 * <p>Giving up is for what only shows: a filter, a search, a find. Where the pattern finds or changes
 * something for the user (a grep of results, a rule that rewrites messages, a condition that holds
 * them, a value taken from a response, the reach of a scan), a pattern left alone for a minute is
 * findings missed and messages sent unchanged, and a target could bring that about with three slow
 * texts. Those are made {@link #steady}: each text still gets no more than its time, the text that
 * uses it up counts as not matched and is told, and the next text is tried like any other.
 */
public final class GuardedPattern {
    /** The longest one match may take, in milliseconds. */
    public static final long LIMIT_MS = 1000;
    /** How long a pattern that took too long is left alone before it is tried again, in milliseconds. */
    public static final long RETRY_AFTER_MS = 60_000;
    /** How many texts a pattern may use all its time on, within {@link #RETRY_AFTER_MS}, before it is given up on. */
    public static final int STRIKES = 3;

    private static volatile Consumer<String> notice = message -> { };

    /** Where giving up on a pattern is told, in words; the suite shows it among its alerts. */
    public static void setNotice(Consumer<String> to) { notice = to == null ? message -> { } : to; }

    private final Pattern pattern;
    private final long limitMs, retryAfterMs;
    /** Whether the pattern is given up on after its strikes; a steady one never is. */
    private final boolean givesUp;
    /** For a steady pattern: whether a text that used up its time has been told, and when, in nanoseconds of {@link System#nanoTime}. */
    private boolean told;
    private long toldAt;
    private int strikes;
    /** When the strikes being counted began, in nanoseconds of {@link System#nanoTime}. */
    private long strikesSince;
    /** When the pattern was given up on, in nanoseconds of {@link System#nanoTime}; meaningful while {@code givenUp}. */
    private volatile long gaveUpAt;
    private volatile boolean givenUp;

    private GuardedPattern(Pattern pattern, long limitMs, long retryAfterMs, boolean givesUp) {
        this.pattern = pattern;
        this.limitMs = limitMs;
        this.retryAfterMs = retryAfterMs;
        this.givesUp = givesUp;
    }

    /** @throws java.util.regex.PatternSyntaxException when the expression does not compile */
    public static GuardedPattern compile(String regex, int flags) { return compile(regex, flags, LIMIT_MS, RETRY_AFTER_MS); }

    /** As {@link #compile(String, int)}, giving a match {@code limitMs} milliseconds. */
    public static GuardedPattern compile(String regex, int flags, long limitMs) { return compile(regex, flags, limitMs, RETRY_AFTER_MS); }

    /** As {@link #compile(String, int, long)}, trying the pattern again {@code retryAfterMs} after it was given up on. */
    public static GuardedPattern compile(String regex, int flags, long limitMs, long retryAfterMs) {
        return new GuardedPattern(Pattern.compile(regex, flags), limitMs, retryAfterMs, true);
    }

    /**
     * A pattern that is never given up on, for what finds or changes something for the user: each text
     * gets {@code limitMs} and no more, a text that uses it up counts as not matched, and the pattern is
     * tried on the next text all the same. A text it could not get through is told, once a minute at most.
     *
     * @throws java.util.regex.PatternSyntaxException when the expression does not compile
     */
    public static GuardedPattern steady(String regex, int flags, long limitMs) {
        return new GuardedPattern(Pattern.compile(regex, flags), limitMs, RETRY_AFTER_MS, false);
    }

    /**
     * {@link #steady} for an expression a rule applies again and again, made once and kept as {@link #shared} keeps its own.
     *
     * @throws java.util.regex.PatternSyntaxException when the expression does not compile
     */
    public static GuardedPattern sharedSteady(String regex, int flags, long limitMs) {
        String key = "steady:" + flags + ":" + limitMs + ":" + regex;
        synchronized (SHARED) {
            GuardedPattern held = SHARED.get(key);
            if (held == null) { held = steady(regex, flags, limitMs); SHARED.put(key, held); }
            return held;
        }
    }

    /** How many patterns {@link #shared} keeps. */
    static final int SHARED_MOST = 256;
    private static final java.util.Map<String, GuardedPattern> SHARED = new java.util.LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, GuardedPattern> e) { return size() > SHARED_MOST; }
    };

    /**
     * The pattern for an expression and flags that a rule or a filter applies again and again, made
     * once so that having given up on it is remembered between messages and between copies of a
     * filter. The most recently used {@link #SHARED_MOST} are kept.
     *
     * @throws java.util.regex.PatternSyntaxException when the expression does not compile
     */
    public static GuardedPattern shared(String regex, int flags, long limitMs) {
        String key = flags + ":" + limitMs + ":" + regex;
        synchronized (SHARED) {
            GuardedPattern held = SHARED.get(key);
            if (held == null) { held = compile(regex, flags, limitMs); SHARED.put(key, held); }
            return held;
        }
    }

    /** {@link #shared} for a term typed into a filter or a search: with the case rule, and null for a term that does not compile. */
    public static GuardedPattern forTerm(String term, boolean caseSensitive) {
        try { return shared(term, caseSensitive ? 0 : Pattern.CASE_INSENSITIVE, LIMIT_MS); }
        catch (RuntimeException notAPattern) { return null; }
    }

    /** Whether the pattern is found in {@code text}; false while the pattern is given up on. */
    public boolean find(CharSequence text) {
        if (gaveUp()) return false;
        try { boolean found = pattern.matcher(DeadlineText.within(text, limitMs)).find(); return found; }
        catch (DeadlineText.TimeUp | StackOverflowError e) { return strike(); }
    }

    /** Whether the pattern matches all of {@code text}; false while the pattern is given up on. */
    public boolean matches(CharSequence text) {
        if (gaveUp()) return false;
        try { boolean whole = pattern.matcher(DeadlineText.within(text, limitMs)).matches(); return whole; }
        catch (DeadlineText.TimeUp | StackOverflowError e) { return strike(); }
    }

    /**
     * As {@link #matches}, but true when the pattern could not be applied to the text, or is given up on:
     * for a limit that must hold, an exclusion, where not knowing is not leave to go ahead.
     */
    public boolean matchesOrUnsure(CharSequence text) {
        if (gaveUp()) return true;
        try { boolean whole = pattern.matcher(DeadlineText.within(text, limitMs)).matches(); return whole; }
        catch (DeadlineText.TimeUp | StackOverflowError e) { strike(); return true; }
    }

    /** The first match in {@code text}, with its groups, or null when there is none or the pattern is given up on. */
    public MatchResult first(CharSequence text) {
        if (gaveUp()) return null;
        try {
            Matcher m = pattern.matcher(DeadlineText.within(text, limitMs));
            MatchResult r = m.find() ? m.toMatchResult() : null;
            return r;
        } catch (DeadlineText.TimeUp | StackOverflowError e) { strike(); return null; }
    }

    /**
     * The text with each match replaced by {@code replacement} as it stands (no group references); the
     * text as it was when the pattern is given up on, or is now.
     */
    public String replaceAll(String text, String replacement) {
        if (gaveUp()) return text;
        try {
            String out = pattern.matcher(DeadlineText.within(text, limitMs)).replaceAll(Matcher.quoteReplacement(replacement));
            return out;
        } catch (DeadlineText.TimeUp | StackOverflowError e) { strike(); return text; }
    }

    /**
     * Where the pattern is found in {@code text}, as start and end offsets, none of them empty; what was
     * found before the pattern ran out of time when it does, and nothing while it is given up on.
     */
    public List<int[]> spans(String text) {
        List<int[]> out = new ArrayList<>();
        if (gaveUp()) return out;
        try {
            Matcher m = pattern.matcher(DeadlineText.within(text, limitMs));
            while (m.find()) {
                if (m.end() > m.start()) out.add(new int[] { m.start(), m.end() });
                else if (m.end() >= text.length()) break;
                else m.region(m.end() + 1, text.length());
            }
        } catch (DeadlineText.TimeUp | StackOverflowError e) { strike(); }
        return out;
    }

    /** Whether the pattern is given up on just now. */
    public boolean gaveUp() {
        if (!givenUp) return false;
        if ((System.nanoTime() - gaveUpAt) / 1_000_000 < retryAfterMs) return true;
        synchronized (this) { givenUp = false; strikes = 0; }
        return false;
    }

    public String regex() { return pattern.pattern(); }


    /** A text the pattern did not get through; false, for what a failed match answers. */
    private boolean strike() {
        if (!givesUp) {
            boolean tell;
            synchronized (this) {
                long now = System.nanoTime();
                tell = !told || (now - toldAt) / 1_000_000 >= retryAfterMs;
                if (tell) { told = true; toldAt = now; }
            }
            if (tell) {
                String said = "The expression " + pattern.pattern() + " took more than " + limitMs
                        + " ms on a text and was not applied to it. It is still tried on every other text.";
                Debug.log(said);
                try { notice.accept(said); } catch (RuntimeException ignored) { }
            }
            return false;
        }
        boolean gave = false;
        synchronized (this) {
            long now = System.nanoTime();
            if (strikes == 0 || (now - strikesSince) / 1_000_000 >= retryAfterMs) { strikes = 0; strikesSince = now; }
            if (!givenUp && ++strikes >= STRIKES) {
                givenUp = true;
                gaveUpAt = System.nanoTime();
                gave = true;
            }
        }
        if (gave) {
            String said = "The expression " + pattern.pattern() + " took more than " + limitMs + " ms on " + STRIKES
                    + " texts in a row and is left alone for " + (retryAfterMs / 1000) + " seconds: until then it finds and changes nothing.";
            Debug.log(said);
            try { notice.accept(said); } catch (RuntimeException ignored) { }
        }
        return false;
    }
}
