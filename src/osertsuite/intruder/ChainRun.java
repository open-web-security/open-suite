package osertsuite.intruder;

import osertsuite.core.HttpMessage;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Runs {@link PayloadChain}s: sends each payload and asks the chain for the next from the answer. Several chains,
 * a list among them, advance together, one payload each per request, the way a Pitchfork attack does. No Swing, no engine.
 */
final class ChainRun {

    /** Why a run ended. */
    enum End { NOTHING_FOUND, LIMIT, STOPPED, FAILED }

    record Ran(End end, int sent) {}

    private ChainRun() { }

    /** What stops this attack type from running this many chains, or null. */
    static String problem(AttackType type, int chains) {
        return type == AttackType.CLUSTER_BOMB && chains > 1
                ? osertsuite.i18n.I18n.t("A Cluster bomb attack can have one payload set that follows the responses; {0} of the sets do.", chains)
                : null;
    }

    /** A list as a chain: each payload in turn, whatever the answer says. */
    static PayloadChain over(List<String> payloads) {
        int[] at = {0};
        return new PayloadChain() {
            @Override public String first() { return payloads.isEmpty() ? null : payloads.get(0); }
            @Override public String next(HttpMessage answer) { return ++at[0] < payloads.size() ? payloads.get(at[0]) : null; }
            @Override public int limit() { return payloads.size(); }
            @Override public PayloadChain again() { return over(payloads); }
        };
    }

    /** @param send sends one payload and returns its answer, or null when none came */
    static Ran run(PayloadChain chain, Function<String, HttpMessage> send, BooleanSupplier stopped) {
        return run(List.of(chain), values -> send.apply(values[0]), stopped);
    }

    /**
     * Sends one payload from each chain per request until one of them has no next payload, or the shortest limit is reached.
     * @param send sends one payload for each chain, in order, and returns the answer, or null when none came
     */
    static Ran run(List<PayloadChain> chains, Function<String[], HttpMessage> send, BooleanSupplier stopped) {
        int limit = Integer.MAX_VALUE;
        String[] payloads = new String[chains.size()];
        for (int i = 0; i < payloads.length; i++) {
            payloads[i] = chains.get(i).first();
            limit = Math.min(limit, chains.get(i).limit());
        }
        int sent = 0;
        while (!java.util.Arrays.asList(payloads).contains(null)) {
            if (stopped.getAsBoolean()) return new Ran(End.STOPPED, sent);
            if (sent >= limit) return new Ran(End.LIMIT, sent);
            HttpMessage answer = send.apply(payloads.clone());
            sent++;
            if (answer == null) return new Ran(stopped.getAsBoolean() ? End.STOPPED : End.FAILED, sent);
            for (int i = 0; i < payloads.length; i++) payloads[i] = chains.get(i).next(answer);
            if (java.util.Arrays.asList(payloads).contains(null) && stopped.getAsBoolean()) return new Ran(End.STOPPED, sent);
        }
        return new Ran(End.NOTHING_FOUND, sent);
    }
}
