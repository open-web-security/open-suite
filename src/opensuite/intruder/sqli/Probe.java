package opensuite.intruder.sqli;

/**
 * One detection payload and what it is meant to show.
 *
 * @param text         the value sent in place of the marked position
 * @param technique    how it shows anything
 * @param context      what surrounds the value in the query: number, single (a single-quoted string) or double
 * @param pair         links the two variants of one boolean test; empty for other probes
 * @param role         which variant of the pair this is; null for other probes
 * @param delaySeconds the wait a TIME probe asks for; 0 for other probes
 * @param priority     1 (the most likely to show something) to 9; lists run from 1 up
 * @param note         what it tests, in plain words
 */
public record Probe(String text, Technique technique, String context, String pair, Role role, int delaySeconds, int priority, String note) {

    /** Which variant of a boolean pair a probe is. */
    public enum Role { TRUE, FALSE }

    /** The longest wait any probe may ask for. */
    public static final int MAX_DELAY_SECONDS = 5;

    /** The priorities a probe may have. */
    public static final int MOST_LIKELY = 1, LEAST_LIKELY = 9;
}
