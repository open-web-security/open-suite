package osertsuite.engine;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Gives the engine's out-of-band checks the Collaborator's server, and sees that they are heard.
 *
 * <p>Some of the engine's active rules find a weakness only by having the target
 * call an address of ours: a blind request forgery, an external entity that is
 * read but never shown, a logging library that resolves a name. The engine has
 * its own client for servers of the Interactsh kind, the kind the Collaborator
 * uses, but it comes with no server and with no service chosen for the active
 * scan. Left so, those rules send no out-of-band payload or do not run at all,
 * and say only in the engine's log that no service is selected.
 *
 * <p>The engine registers with the server as a client of its own, so what calls
 * back for a scan is reported as that scan's findings and does not appear among
 * the Collaborator tab's interactions.
 *
 * <p>Nothing here is taken on trust. The checks are said to be in use only once
 * the engine's client is registered with the server; where it is not, they are
 * turned off and the task says why. The engine asks its server what has called
 * on a timer of its own, first up to a minute after it starts, so when an audit
 * ends the server is asked at once, and again a little later for the calls still
 * on their way; if the server did not answer, the task says its out-of-band
 * findings may be missing.
 */
final class OutOfBand {

    /** How often the engine asks the server what has called, in seconds: the engine's own least. */
    static final int POLL_SECS = 10;

    /** How long an audit that has ended waits for the calls its last probes set off, before the server is asked a last time. */
    static final long SETTLE_MS = 5_000;

    /** What was done, for the task's log, whether the checks are now in use, and what the tester should know of it, if anything. */
    record Outcome(boolean inUse, String log, String cautionShortly, String caution) {
        boolean hasCaution() { return caution != null; }
    }

    private OutOfBand() {}

    /**
     * Sets the engine's out-of-band service for the scan that is about to audit.
     *
     * @param off    the Collaborator is turned off in the settings: the engine's out-of-band checks are too
     * @param server the Collaborator's server
     * @param token  that server's token, empty where it has none
     */
    static Outcome apply(ZapApi api, boolean off, String server, String token) throws Exception {
        if (off) {
            api.setOutOfBandChecks(false);
            return new Outcome(false, "Out-of-band checks are off: the Collaborator is turned off under Settings > Project > Collaborator.", null, null);
        }
        String wanted = tidy(server);
        if (wanted.isEmpty()) throw new Exception("no Collaborator server is set");
        if (api.gateVersion() < ZapApi.OUT_OF_BAND_NEEDS_GATE) {
            api.setOutOfBandChecks(false);
            return notInUse("the engine's OSERT Suite add-on is older than version " + ZapApi.OUT_OF_BAND_NEEDS_GATE);
        }
        String had = tidy(api.outOfBandServer());
        boolean changed = !had.isEmpty() && !had.equalsIgnoreCase(wanted);
        if (!had.equalsIgnoreCase(wanted)) api.setOutOfBandServer(wanted, token, POLL_SECS);
        String failed = api.outOfBandRegister(changed);
        if (!failed.isEmpty()) {
            api.setOutOfBandChecks(false);
            return notInUse("the scan engine could not register with the Collaborator server " + shown(wanted) + " (" + failed + ")");
        }
        api.setOutOfBandChecks(true);
        return new Outcome(true, "Out-of-band checks use the Collaborator server " + shown(wanted) + ".", null, null);
    }

    private static Outcome notInUse(String why) {
        String what = "Out-of-band checks are not in use: " + why + ". The audit will not find what only shows by a call back.";
        return new Outcome(false, what, "no out-of-band checks", what);
    }

    /**
     * An audit has ended: have the engine ask its server what called, wait for the calls still on their way, and ask again.
     * Null when the server was asked and answered; or else what the tester should know, since findings may be missing.
     *
     * @param answers   how many of the engine's requests to its out-of-band server have been answered well so far
     * @param fault     why the last of them came to nothing, or empty
     * @param cancelled the scan was stopped: there is no more waiting
     */
    static String settle(ZapApi api, LongSupplier answers, Supplier<String> fault, BooleanSupplier cancelled, long settleMs) throws Exception {
        long before = answers.getAsLong();
        String failed = api.outOfBandPoll();
        for (long waited = 0; failed.isEmpty() && waited < settleMs && !cancelled.getAsBoolean(); waited += 100) Thread.sleep(Math.min(100, settleMs));
        if (failed.isEmpty() && !cancelled.getAsBoolean()) failed = api.outOfBandPoll();
        if (failed.isEmpty() && answers.getAsLong() == before) {
            String why = fault.get();
            failed = why == null || why.isBlank() ? "the server did not answer" : why;
        }
        return failed.isEmpty() ? null
                : "The Collaborator server could not be asked what called back (" + failed + "). Out-of-band findings of this scan may be missing.";
    }

    /**
     * What the tester should know of the times the server stopped answering while the audit ran and came back before its end,
     * or null when there were none. A call back that came meanwhile was not heard, so findings may be missing.
     */
    static String gaps(java.util.List<osertsuite.proxy.EngineRelay.Outage> outages) {
        if (outages == null || outages.isEmpty()) return null;
        java.time.format.DateTimeFormatter clock = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").withZone(java.time.ZoneId.systemDefault());
        StringBuilder b = new StringBuilder("The Collaborator server did not answer ");
        for (int i = 0; i < outages.size(); i++) {
            osertsuite.proxy.EngineRelay.Outage o = outages.get(i);
            if (i > 0) b.append(i == outages.size() - 1 ? " and " : ", ");
            b.append("from ").append(clock.format(java.time.Instant.ofEpochMilli(o.from())))
             .append(" until ").append(clock.format(java.time.Instant.ofEpochMilli(o.to())));
        }
        return b.append(", when it answered again. A call back in that time was not heard: out-of-band findings of this scan may be missing.").toString();
    }

    private static String tidy(String server) {
        String s = server == null ? "" : server.strip();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String shown(String server) {
        return server.replaceFirst("(?i)^https?://", "");
    }
}
