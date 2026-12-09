package opensuite.engine;

import java.util.function.LongSupplier;

/**
 * The life of the bearer token a scan sends: fetched once at the start,
 * renewed shortly before it ends, and given up on after three failed
 * renewals in a row. It knows nothing of the engine: the scan's session
 * handling asks it for the header and for when to renew.
 */
public final class TokenSession {

    static final long RENEW_BEFORE_MS = 30_000;
    static final long RETRY_AFTER_MS = 5_000;
    static final int MOST_FAILURES = 3;

    private final TokenSource source;
    private final LongSupplier clock;
    private volatile TokenSource.Token token;
    private volatile int failures;
    private volatile long nextTry;
    private volatile String error = "";

    public TokenSession(TokenSource source, LongSupplier clock) {
        this.source = source;
        this.clock = clock;
    }

    public TokenSession(TokenSource source) { this(source, System::currentTimeMillis); }

    /** Fetch the first token. Throws when it cannot be had: a scan that only looks authorised is worse than none. */
    public void start() throws Exception { token = source.fetch(); }

    /** The header carrying the current token, for every site of the scan. */
    public ScanAuth.Header header() { return new ScanAuth.Header("", "Authorization", "Bearer " + token.value()); }

    /** True when the token ends within {@link #RENEW_BEFORE_MS} and a failed try is not too recent to repeat. */
    public boolean due() {
        long now = clock.getAsLong();
        return now >= token.expiresAtMillis() - RENEW_BEFORE_MS && now >= nextTry;
    }

    /** Ask for a new token. On failure the old one is kept and the failure counted. */
    public boolean refresh() {
        try {
            token = source.fetch();
            failures = 0;
            nextTry = 0;
            error = "";
            return true;
        } catch (Exception e) {
            failures++;
            nextTry = clock.getAsLong() + RETRY_AFTER_MS;
            error = String.valueOf(e.getMessage());
            return false;
        }
    }

    /** Three renewals have failed and the token in hand has run out: nothing authorised can be sent now. */
    public boolean exhausted() { return failures >= MOST_FAILURES && clock.getAsLong() >= token.expiresAtMillis(); }
    public int failures() { return failures; }
    public String error() { return error; }
}
