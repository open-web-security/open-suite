package osertsuite.race;

import java.util.List;

/** One round: every request's outcome, whether the meeting timed out, and the spread of the release (-1 if not measured). */
public record Round(int number, List<Outcome> outcomes, boolean timedOut, long spreadNanos) {
}
