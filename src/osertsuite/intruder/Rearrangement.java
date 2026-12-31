package osertsuite.intruder;

/** One way of rearranging the blocks of a {@link BlockValue}, chosen in the ECB block shuffler. A new way is a new implementation, listed there. */
interface Rearrangement {

    /** The choice's text. */
    String label();

    /** What stops this being used on the value, or null. Cheap: it does not look at the blocks beyond how many there are. */
    String problem(BlockValue value);

    /** How many different values {@link #make} offers for the value; never the value itself. */
    long count(BlockValue value);

    /** Offer each different value to {@code out}, one by one, until there are no more or it says to stop. */
    void make(BlockValue value, PayloadCollector out);
}
