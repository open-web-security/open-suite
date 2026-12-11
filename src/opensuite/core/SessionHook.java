package opensuite.core;

/**
 * An optional hook the {@link HttpClient} consults around each send, so session
 * handling can run for any tool without the client knowing what a session is.
 *
 * <p>Defined in core and implemented in the session package, mirroring how the
 * context already reaches the out-of-band collaborator: core owns the contract,
 * the feature owns the logic.
 */
public interface SessionHook {

    /** The names of headers a rule puts credentials in, which must not follow a redirect to another origin. */
    default String[] credentialHeaders() { return new String[0]; }

    /**
     * Whether {@link #afterResponse} might ask for this tool's request to this service to be sent again. A client that has begun to hand
     * a response on cannot take it back, so it only does that when this is false. The safe answer is true.
     */
    default boolean mayRetry(String tool, HttpService svc) { return true; }

    /** Mutate the outgoing request before it goes on the wire (e.g. add cookies). */
    void beforeSend(String tool, HttpService svc, HttpMessage req);

    /**
     * Learn from the response (e.g. store Set-Cookie), and decide whether the
     * request should be sent again once. Returning true asks the client to
     * re-run {@link #beforeSend} and resend, which is how a rule re-authenticates
     * after detecting an expired session.
     */
    boolean afterResponse(String tool, HttpService svc, HttpMessage req, HttpMessage resp);
}
