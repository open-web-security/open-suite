package osertsuite.engine;

import java.util.function.LongSupplier;

/**
 * The life of the bearer token a scan sends: fetched once at the start,
 * renewed shortly before it ends, and counted as lost once a renewal has
 * failed and the token in hand has run out. It knows nothing of the engine: the scan's session
 * handling asks it for the header and for when to renew.
 */
public final class TokenSession {

    static final long RENEW_BEFORE_MS = 30_000;
    static final long RETRY_AFTER_MS = 5_000;

    private final TokenSource source;
    private final LongSupplier clock;
    private volatile TokenSource.Token token;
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
            error = "";
            return true;
        } catch (Exception e) {
            nextTry = clock.getAsLong() + RETRY_AFTER_MS;
            error = String.valueOf(e.getMessage());
            return false;
        }
    }

    /** A renewal has failed and the token in hand has run out: nothing authorised can be sent now. */
    public boolean exhausted() { return !error.isEmpty() && clock.getAsLong() >= token.expiresAtMillis(); }
    public String error() { return error; }
}
