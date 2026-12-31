package osertsuite.race;

import osertsuite.core.HttpClient;

/**
 * What became of one request in one round. {@code result} is null when nothing came back, and then
 * {@code error} says why. {@code order} is the rank in which answers arrived (1 is first), 0 for none.
 */
public record Outcome(int round, int index, String label, HttpClient.Result result, String error, int order, long millis) {
    public boolean answered() { return result != null && result.ok(); }
}
