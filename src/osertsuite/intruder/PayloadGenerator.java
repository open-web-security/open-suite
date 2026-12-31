package osertsuite.intruder;

import javax.swing.JComponent;
import java.util.List;

/**
 * A source of payload strings for one payload set.
 *
 * Each generator owns a small configuration panel and can both report its
 * payload count (cheaply, for the live labels on the payloads tab) and
 * materialise the payloads when an attack runs.
 */
public interface PayloadGenerator {

    /** Hard limit on how many payloads a single set will materialise. */
    int CAP = 100_000;

    /** User-visible type name, exactly as it appears in the combo. */
    String label();

    /** One sentence on what this type makes, shown under Payload configuration while it is the type chosen. */
    String description();

    /** The configuration panel shown when this type is selected. */
    JComponent config();

    /** Materialised payloads, capped at {@link #CAP}. */
    List<String> generate();

    /** Payload count, or -1 when the count is unknown or unbounded. */
    int count();

    /**
     * A chain when this type takes each payload from the answer to the one
     * before; null for the usual kind, whose payloads are known before the
     * attack starts. {@code base} is the value of the position it is for.
     */
    default PayloadChain chain(String base) { return null; }

    /**
     * The payload set whose payloads this type copies, counted from 0, or -1 for the usual kind, which makes its own.
     * Such a type is given the payloads of the set it copies, and adds nothing to how many requests the attack makes.
     */
    default int copiesFrom() { return -1; }

    /** What stops this type being used with {@code type}, or is wrong with its settings, to be said before the attack starts; else null. */
    default String problem(AttackType type) { return null; }

    /** Register a callback fired whenever the configuration changes. */
    default void onChange(Runnable r) {}

    /**
     * Supply the base items that transforming generators (character and case
     * substitution) work from. Ignored by generators that produce their own
     * payloads.
     */
    default void setBase(List<String> base) {}
}
