package osertsuite.core;

/**
 * Text that stops a regular expression once its time is up. A pattern can
 * be written (or arrive in a project file) that backtracks for practically
 * forever on some input, and the input here is often a target's response
 * body; matching reads the text through this sequence, which throws
 * {@link TimeUp} past the deadline, counted as no match by the caller.
 * The regex engine reads a character at a time, so the deadline is
 * checked between reads on the matching thread itself: no extra thread
 * is left running the pattern afterwards.
 */
public final class DeadlineText implements CharSequence {

    /** The deadline passed while matching. */
    public static final class TimeUp extends RuntimeException {
        TimeUp() { super(null, null, false, false); }
    }

    private final CharSequence text;
    private final long until;
    private int reads;

    private DeadlineText(CharSequence text, long until) {
        this.text = text;
        this.until = until;
    }

    /** The text, giving up {@code timeoutMs} from now. */
    public static DeadlineText within(CharSequence text, long timeoutMs) {
        return new DeadlineText(text, System.nanoTime() + timeoutMs * 1_000_000L);
    }

    @Override public char charAt(int i) {
        if ((++reads & 0x3FF) == 0 && System.nanoTime() > until) throw new TimeUp();
        return text.charAt(i);
    }

    @Override public int length() { return text.length(); }

    @Override public CharSequence subSequence(int a, int b) { return new DeadlineText(text.subSequence(a, b), until); }

    @Override public String toString() { return text.toString(); }
}
