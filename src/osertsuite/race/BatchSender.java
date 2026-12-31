package osertsuite.race;

import java.util.List;

/**
 * A way of sending a whole group at once, on one connection, instead of giving every request its
 * own hold. {@link RaceRunner} tries it before the per-request {@link ReleaseStrategy}; when it
 * declines before writing anything, the group is sent the ordinary way instead.
 */
public interface BatchSender {

    /**
     * Send every request in one batch. Returns null when this group cannot be sent this way and
     * nothing was written, so the runner may fall back. Once any request has been written a
     * result is returned, never null.
     */
    Round send(int number, List<RaceRequest> requests, long answerMillis);

    /** End a batch still in progress, as {@link RaceRunner#cancel} asks. */
    default void cancel() {}

    /** Why the last {@link #send} declined, for the note a fallback leaves; empty when it did not. */
    default String refusal() { return ""; }
}
