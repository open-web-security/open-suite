package opensuite.intruder;

import opensuite.core.HttpMessage;

import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Runs a {@link PayloadChain}: sends each payload and asks the chain for the next from the answer. No Swing, no engine. */
final class ChainRun {

    /** Why a run ended. */
    enum End { NOTHING_FOUND, LIMIT, STOPPED, FAILED }

    record Ran(End end, int sent) {}

    private ChainRun() { }

    /** @param send sends one payload and returns its answer, or null when none came */
    static Ran run(PayloadChain chain, Function<String, HttpMessage> send, BooleanSupplier stopped) {
        String payload = chain.first();
        int sent = 0;
        while (payload != null) {
            if (stopped.getAsBoolean()) return new Ran(End.STOPPED, sent);
            if (sent >= chain.limit()) return new Ran(End.LIMIT, sent);
            HttpMessage answer = send.apply(payload);
            sent++;
            if (answer == null) return new Ran(stopped.getAsBoolean() ? End.STOPPED : End.FAILED, sent);
            payload = chain.next(answer);
            if (payload == null && stopped.getAsBoolean()) return new Ran(End.STOPPED, sent);
        }
        return new Ran(End.NOTHING_FOUND, sent);
    }
}
