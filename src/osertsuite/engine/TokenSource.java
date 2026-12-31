package osertsuite.engine;

/**
 * Where a scan gets the bearer token it sends. One job: obtain a token. How
 * one is asked for (client credentials today, another grant tomorrow) is the
 * implementation's business, so the scan's session handling never changes.
 */
public interface TokenSource {

    /** A token and the moment, in epoch milliseconds, it stops being accepted. */
    record Token(String value, long expiresAtMillis) { }

    /** Ask for a fresh token. Throws with a message fit for the task log, never with a secret in it. */
    Token fetch() throws Exception;

    /** A few words for the task log: who the token is for. */
    String describe();
}
