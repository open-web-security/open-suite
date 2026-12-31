package osertsuite.repeater;

import osertsuite.core.Debug;
import osertsuite.race.BatchSender;
import osertsuite.race.LastByteRelease;
import osertsuite.race.Outcome;
import osertsuite.race.RaceReport;
import osertsuite.race.RaceRequest;
import osertsuite.race.RaceRunner;
import osertsuite.race.Round;
import osertsuite.race.Sender;
import osertsuite.race.SinglePacketH2;

import javax.swing.*;
import java.util.ArrayList;
import java.util.List;

/**
 * "Send group in parallel": the group's tabs are sent so that they arrive together, and each answer goes
 * into its own tab, as a normal send does. The race engine runs off the event thread; everything else
 * here runs on it.
 */
final class GroupSend {

    /** How long the requests wait for each other, and then for their answers, in milliseconds. */
    static final long MEET_MILLIS = 10_000;
    static final long ANSWER_MILLIS = 60_000;

    private final Sender sender;
    private final java.util.function.Supplier<BatchSender> batches;
    private volatile RaceRunner runner;
    private boolean busy;

    GroupSend(Sender sender) {
        this(sender, SinglePacketH2::new);
    }

    /** A test gives its own batch; the real one opens one HTTP/2 connection for the whole group. */
    GroupSend(Sender sender, BatchSender batch) {
        this(sender, () -> batch);
    }

    /**
     * A new batch for every send: a cancelled one is not reused, so a cancel cannot leak into the
     * next group.
     */
    GroupSend(Sender sender, java.util.function.Supplier<BatchSender> batches) {
        this.sender = sender;
        this.batches = batches;
    }

    boolean busy() { return busy; }

    /**
     * Send the tabs together. A tab with no target says so in its status and is left out; with fewer
     * than two left the rest are sent as usual, together. Returns false when a send is still running.
     */
    boolean send(List<RepeaterTool.RepeaterTab> candidates) {
        if (busy) return false;
        List<RepeaterTool.RepeaterTab> tabs = new ArrayList<>();
        List<RepeaterTool.RepeaterTab.Prepared> prepared = new ArrayList<>();
        for (RepeaterTool.RepeaterTab t : candidates) {
            if (t.sending()) continue;   // a tab already out is not sent a second time beside itself
            RepeaterTool.RepeaterTab.Prepared p = t.prepare(false);
            if (p == null) continue;
            tabs.add(t);
            prepared.add(p);
        }
        if (tabs.isEmpty()) return true;
        if (tabs.size() > RaceRunner.MAX_REQUESTS) {
            tabs = tabs.subList(0, RaceRunner.MAX_REQUESTS);
            prepared = prepared.subList(0, RaceRunner.MAX_REQUESTS);
        }
        busy = true;
        List<RaceRequest> requests = new ArrayList<>();
        for (int i = 0; i < tabs.size(); i++) {
            RepeaterTool.RepeaterTab.Prepared p = prepared.get(i);
            tabs.get(i).markSending();
            requests.add(new RaceRequest("tab " + (i + 1), p.svc(), p.req(), p.opt()));
        }
        // HTTP/2 groups get one connection and one release write; HTTP/1 and mixed groups keep
        // last-byte sync. Anything the batch cannot take falls through to the per-request strategy.
        RaceRunner r = new RaceRunner(sender, batches.get(), new LastByteRelease(), MEET_MILLIS, ANSWER_MILLIS);
        runner = r;
        List<RepeaterTool.RepeaterTab> sent = tabs;
        List<RepeaterTool.RepeaterTab.Prepared> read = prepared;
        Thread t = new Thread(() -> {
            RaceReport report = null;
            try { report = r.run(requests, 1, round -> SwingUtilities.invokeLater(() -> show(sent, read, round))); }
            catch (RuntimeException e) { Debug.error("group send failed", e); }
            SwingUtilities.invokeLater(() -> finish(sent));
        }, "repeater-parallel");
        t.setDaemon(true);
        t.start();
        return true;
    }

    /** Stop a send still in progress; requests still held back are not sent. */
    void cancel() {
        RaceRunner r = runner;
        if (r != null) r.cancel();
    }

    private static void show(List<RepeaterTool.RepeaterTab> tabs, List<RepeaterTool.RepeaterTab.Prepared> prepared, Round round) {
        for (Outcome o : round.outcomes()) {
            RepeaterTool.RepeaterTab tab = tabs.get(o.index());
            if (o.result() != null && o.result().ok()) tab.show(prepared.get(o.index()), o.result(), o.millis());
            else tab.showFailure(o.error() == null ? "no answer" : o.error());
        }
    }

    private void finish(List<RepeaterTool.RepeaterTab> tabs) {
        busy = false;
        runner = null;
        for (RepeaterTool.RepeaterTab t : tabs) t.stopWaiting();
    }
}
