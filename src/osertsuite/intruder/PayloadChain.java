package osertsuite.intruder;

import osertsuite.core.HttpMessage;

/**
 * A payload set whose next payload comes from the answer to the request that
 * carried the last one, so it can only be run one request at a time. One
 * chain serves one run of the attack: it holds what it needs to know of the
 * run so far, and a new run takes a new chain.
 */
public interface PayloadChain {

    /** The payload for the first request, or null when there is none. */
    String first();

    /** The payload after the one just sent, from the answer to it, or null when the chain ends. */
    String next(HttpMessage answer);

    /** The most requests the chain may make. */
    int limit();

    /** A new chain with the same settings, for another run of the attack. Reads no panel, so any thread may call it. */
    PayloadChain again();
}
