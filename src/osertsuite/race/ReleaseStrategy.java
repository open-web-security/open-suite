package osertsuite.race;

import osertsuite.core.HttpMode;

import java.util.List;

/**
 * One way of making several requests leave together. A strategy only decides how one request waits at
 * the {@link Rendezvous} and what it does at the release; the runner, the client and the windows do not
 * know which strategy is in use, so a new one is a new class added to {@link #all()}.
 *
 * <p>Contract, checked for every strategy by {@code ReleaseStrategyContractTest}: the whole request is
 * written exactly once and in order; a request waits no longer than the rendezvous allows; a party that
 * withdraws never leaves another waiting; {@link #supports} is honest.
 */
public interface ReleaseStrategy {

    /** A stable name for saving the choice. */
    String id();

    /** The label shown to the user. */
    String title();

    /** One sentence saying what it does and what it cannot do. */
    String help();

    boolean supports(HttpMode mode);

    /** Whether the spread of the release is the spread of the requests reaching the wire; false when it is not (they connect afterwards). */
    default boolean measuresRelease() { return true; }

    /** The hold for request {@code index} of the run that meets at {@code rendezvous}. Used for one send. */
    Hold hold(Rendezvous rendezvous, int index);

    /** Every strategy, in the order the dialog offers them; the first is the default. */
    static List<ReleaseStrategy> all() {
        return List.of(new LastByteRelease(), new StartTogether());
    }
}
