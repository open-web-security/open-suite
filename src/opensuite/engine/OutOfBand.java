package opensuite.engine;

/**
 * Gives the engine's out-of-band checks the Collaborator's server.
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
 * <p>The server is given once to an engine and then left alone: the engine's
 * client keeps the first poll request it makes for as long as the engine runs.
 * Given another server later, it registers there and goes on asking the earlier
 * one, and hears nothing. A change of server is therefore applied and said to
 * be in doubt until the engine starts again.
 */
final class OutOfBand {

    /** How often the engine asks the server what has called, in seconds: the engine's own least. */
    static final int POLL_SECS = 10;

    /** What was done, for the task's log, and what the tester should know of it, if anything. */
    record Outcome(String log, String cautionShortly, String caution) {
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
            return new Outcome("Out-of-band checks are off: the Collaborator is turned off under Settings > Project > Collaborator.", null, null);
        }
        String wanted = tidy(server);
        if (wanted.isEmpty()) throw new Exception("no Collaborator server is set");
        String had = tidy(api.outOfBandServer());
        if (!had.equalsIgnoreCase(wanted)) api.setOutOfBandServer(wanted, token, POLL_SECS);
        api.setOutOfBandChecks(true);
        String using = "Out-of-band checks use the Collaborator server " + shown(wanted) + ".";
        if (had.isEmpty() || had.equalsIgnoreCase(wanted)) return new Outcome(using, null, null);
        return new Outcome(using, "out-of-band server changed",
                "The Collaborator server was changed after the scan engine started (from " + shown(had) + " to " + shown(wanted)
                + "). The engine may go on asking the earlier server what has called, and then misses the out-of-band findings of this scan."
                + " Restart Open Suite to be sure they are reported.");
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
