package osertsuite.gate;

import java.util.ArrayList;
import java.util.List;

/**
 * The walk along the engine's record of requests that gives a caller the records after the one it has, by number.
 *
 * <p>The engine numbers its records as it writes them, one after the other, and can read one by its number at once. Its own
 * listing of "the numbers from this one on" names every record that is left, each time it is asked: a caller that takes five
 * hundred at a time from a record of several hundred thousand asked for the whole of it again and again, and the scan that was
 * writing the record waited for each answer. Here each number is tried in turn, so an answer costs what it gives.
 */
public final class RecordWalk {

    private RecordWalk() {}

    /** Reads the record of one number. */
    public interface Reader<R> {
        /**
         * The record of that number, or null when there is none to give: none was written under it, it has been taken out
         * since, or it is not this session's. Throws when the record is there and cannot be read back.
         */
        R read(int id) throws Exception;
    }

    /**
     * What a walk gave: the records, oldest first; the number of the last one looked at; how many were there and could not be
     * read; and whether there are more to ask for.
     */
    public record Walk<R>(List<R> found, int next, int skipped, boolean more) {}

    /**
     * The most numbers tried for each record asked for. The engine takes records out again (the ones it wrote only for a
     * moment), so a run of numbers can hold none: a walk does not try every number of a long run in one answer.
     */
    public static final int NUMBERS_PER_RECORD = 20;

    /**
     * The records numbered after {@code after}, up to {@code last}, the highest number written: at most {@code most} of
     * them, and a record that cannot be read counts as one. A number with no record is passed over and is not counted.
     */
    public static <R> Walk<R> after(int after, int last, int most, Reader<R> reader) {
        List<R> found = new ArrayList<>();
        int skipped = 0, looked = 0;
        long tried = 0, mostTried = (long) Math.max(1, most) * NUMBERS_PER_RECORD;
        boolean more = false;
        int id = Math.max(0, after) + 1;
        for (; id <= last; id++) {
            if (looked >= most || tried >= mostTried) { more = true; break; }
            tried++;
            try {
                R r = reader.read(id);
                if (r == null) continue;
                looked++;
                found.add(r);
            } catch (Exception | LinkageError e) {
                looked++;
                skipped++;   // a record the engine cannot read back: it is passed over, and the rest are still given
            }
        }
        return new Walk<>(found, Math.max(after, id - 1), skipped, more);
    }
}
