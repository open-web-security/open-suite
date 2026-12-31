package osertsuite.race;

import osertsuite.core.HttpClient;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Runs a group of requests in rounds. Each round makes a new {@link Rendezvous}, gives every request a
 * {@link Hold} from the strategy and sends each on its own thread. Every wait is bounded and
 * {@link #cancel} ends the run at once; the runner knows nothing about bytes, windows or tabs.
 */
public final class RaceRunner {

    public static final int MAX_REQUESTS = 100;
    public static final int MAX_ROUNDS = 100;

    private final Sender sender;
    private final BatchSender batch;
    private final ReleaseStrategy strategy;
    private final long meetMillis;
    private final long answerMillis;
    private volatile boolean cancelled;
    private volatile Rendezvous current;
    private volatile List<Thread> threads = List.of();

    /**
     * @param meetMillis   how long the requests wait for each other
     * @param answerMillis how long, after the release, the answers are waited for
     */
    public RaceRunner(Sender sender, ReleaseStrategy strategy, long meetMillis, long answerMillis) {
        this(sender, null, strategy, meetMillis, answerMillis);
    }

    /**
     * @param batch a sender that can take the whole group at once, tried before {@code strategy};
     *              null when there is none
     */
    public RaceRunner(Sender sender, BatchSender batch, ReleaseStrategy strategy, long meetMillis, long answerMillis) {
        this.sender = sender;
        this.batch = batch;
        this.strategy = strategy;
        this.meetMillis = meetMillis;
        this.answerMillis = answerMillis;
    }

    /** Stop now: waiting requests are let go unsent, answers still awaited are given up on, no further round starts. */
    public void cancel() {
        cancelled = true;
        BatchSender b = batch;
        if (b != null) b.cancel();
        Rendezvous r = current;
        if (r != null) r.abort();
        for (Thread t : threads) t.interrupt();
    }

    public RaceReport run(List<RaceRequest> requests, int rounds, Consumer<Round> onRound) {
        if (requests.isEmpty() || requests.size() > MAX_REQUESTS) throw new IllegalArgumentException("1 to " + MAX_REQUESTS + " requests");
        if (rounds < 1 || rounds > MAX_ROUNDS) throw new IllegalArgumentException("1 to " + MAX_ROUNDS + " rounds");
        List<Round> done = new ArrayList<>();
        for (int n = 1; n <= rounds && !cancelled; n++) {
            Round round = oneRound(n, requests);
            done.add(round);
            if (onRound != null) onRound.accept(round);
        }
        return new RaceReport(done, cancelled);
    }

    private Round oneRound(int number, List<RaceRequest> requests) {
        String declined = "";
        if (batch != null) {
            Round atOnce = batch.send(number, requests, answerMillis);
            if (atOnce != null) {
                current = null;
                return atOnce;
            }
            declined = batch.refusal();
        }
        int n = requests.size();
        Rendezvous meeting = new Rendezvous(n, meetMillis);
        current = meeting;
        HttpClient.Result[] results = new HttpClient.Result[n];
        String[] errors = new String[n];
        boolean[] fellBack = new boolean[n];
        long[] ended = new long[n];
        long[] started = new long[n];
        Thread[] ts = new Thread[n];
        for (int i = 0; i < n; i++) {
            final int idx = i;
            RaceRequest rq = requests.get(i);
            // A request this strategy cannot serve still takes part, by starting together with the rest.
            ReleaseStrategy use = strategy.supports(rq.options().mode) ? strategy : new StartTogether();
            fellBack[idx] = use != strategy;
            Hold hold = use.hold(meeting, idx);
            HttpClient.Options opt = rq.options().copy();
            opt.writer = hold.writer();
            opt.gate = hold.gate();
            opt.keepAlive = false;
            opt.followRedirects = false;
            ts[i] = new Thread(() -> {
                started[idx] = System.nanoTime();
                try {
                    results[idx] = sender.send(rq.service(), rq.request(), opt);
                } catch (Throwable e) {
                    errors[idx] = String.valueOf(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                } finally {
                    ended[idx] = System.nanoTime();
                    meeting.withdraw(idx);   // a request that never reached the meeting must not hold the others
                }
            }, "race-" + number + "-" + (idx + 1));
            ts[i].setDaemon(true);
        }
        threads = List.of(ts);
        for (Thread t : ts) t.start();
        long deadline = System.nanoTime() + (meetMillis + answerMillis) * 1_000_000L;
        long grace = 0;   // once cancelled, every thread together gets half a second to end
        for (int i = 0; i < n; i++) {
            if (cancelled && grace == 0) grace = System.nanoTime() + 500_000_000L;
            long left = cancelled ? grace - System.nanoTime() : deadline - System.nanoTime();
            try { if (left > 0) ts[i].join(left / 1_000_000L, (int) (left % 1_000_000L)); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); cancel(); }
            if (ts[i].isAlive()) {
                ts[i].interrupt();
                errors[i] = cancelled ? "cancelled" : "no answer in time";
                ended[i] = 0;
            }
        }
        current = null;
        return build(number, requests, results, errors, fellBack, declined, ended, started, meeting, strategy.measuresRelease());
    }

    private static Round build(int number, List<RaceRequest> requests, HttpClient.Result[] results, String[] errors,
                               boolean[] fellBack, String declined, long[] ended, long[] started,
                               Rendezvous meeting, boolean measured) {
        int n = requests.size();
        Integer[] byEnd = new Integer[n];
        for (int i = 0; i < n; i++) byEnd[i] = i;
        java.util.Arrays.sort(byEnd, (a, b) -> Long.compare(ended[a] == 0 ? Long.MAX_VALUE : ended[a], ended[b] == 0 ? Long.MAX_VALUE : ended[b]));
        int[] order = new int[n];
        int rank = 0;
        for (int i : byEnd) if (ended[i] != 0 && results[i] != null && results[i].ok()) order[i] = ++rank;
        List<Outcome> outcomes = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (fellBack[i] && results[i] != null && results[i].ok()
                    && !results[i].note.startsWith("Sent with start-together")) {
                String why = declined.isEmpty() ? "" : ": " + declined;
                String note = "Sent with start-together, not a single packet" + why + ".";
                results[i].note = results[i].note.isEmpty() ? note : results[i].note + " " + note;
            }
            String err = errors[i] != null ? errors[i] : results[i] != null && !results[i].ok() ? results[i].error : null;
            long ms = ended[i] == 0 ? 0 : (ended[i] - started[i]) / 1_000_000L;
            outcomes.add(new Outcome(number, i, requests.get(i).label(), results[i], err, order[i], ms));
        }
        long min = Long.MAX_VALUE, max = Long.MIN_VALUE;
        int stamped = 0;
        for (long t : meeting.releasedAt()) if (t != 0) { min = Math.min(min, t); max = Math.max(max, t); stamped++; }
        return new Round(number, outcomes, meeting.timedOut(), !measured || stamped < 2 ? -1 : max - min);
    }
}
