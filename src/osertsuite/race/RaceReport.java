package osertsuite.race;

import java.util.List;

/** Everything a run produced; {@code cancelled} when it was stopped before every round was done. */
public record RaceReport(List<Round> rounds, boolean cancelled) { }
