package opensuite.repeater;

import opensuite.core.Debug;
import opensuite.core.SuiteContext;
import opensuite.race.Outcome;
import opensuite.race.RaceReport;
import opensuite.race.RaceRequest;
import opensuite.race.RaceRunner;
import opensuite.race.Round;
import opensuite.race.Sender;

import javax.swing.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Sends a set of Repeater tabs together. This is the only place that knows both the tabs and the race
 * engine: it reads the tabs, asks the question, runs the engine off the event thread and puts what comes
 * back into the tabs and the results window. Everything here runs on the event thread except the run.
 */
final class GroupSend {

    /** How long the requests wait for each other, and then for their answers, in milliseconds. */
    static final long MEET_MILLIS = 10_000;
    static final long ANSWER_MILLIS = 60_000;

    /** One run: the tabs, what was read from each, and what the user chose. */
    record Job(List<RepeaterTool.RepeaterTab> tabs, List<RepeaterTool.RepeaterTab.Prepared> prepared,
               GroupSendDialog.Choice choice, int skippedWebSockets, int skippedOther) { }

    private final RepeaterTool tool;
    private final SuiteContext ctx;
    private final Sender sender;
    private RaceRunner runner;
    private RaceResultsWindow window;
    private Job current;
    private boolean busy;

    GroupSend(RepeaterTool tool, SuiteContext ctx, Sender sender) {
        this.tool = tool;
        this.ctx = ctx;
        this.sender = sender;
    }

    boolean busy() { return busy; }

    /** Read the tabs, ask, and send. {@code group} names the group the tabs came from, or is null for all tabs. */
    void begin(List<RepeaterTool.RepeaterTab> candidates, String group, int skippedWebSockets) {
        java.awt.Frame owner = ctx == null ? null : ctx.frame();
        if (busy) {
            JOptionPane.showMessageDialog(owner, "A group is already being sent. Cancel it or wait for it to finish.", "Send group together", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        List<RepeaterTool.RepeaterTab> tabs = new ArrayList<>();
        List<RepeaterTool.RepeaterTab.Prepared> prepared = new ArrayList<>();
        int noTarget = 0;
        for (RepeaterTool.RepeaterTab t : candidates) {
            RepeaterTool.RepeaterTab.Prepared p = t.prepare(false);
            if (p == null) { noTarget++; continue; }
            tabs.add(t);
            prepared.add(p);
        }
        if (tabs.size() < 2) {
            JOptionPane.showMessageDialog(owner, "A group is sent together from two or more request tabs that have a target. "
                    + "Use \"Duplicate tab N times\" on a tab to build one.", "Send group together", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        List<String> hosts = new ArrayList<>();
        int h2 = 0;
        for (RepeaterTool.RepeaterTab.Prepared p : prepared) {
            hosts.add(p.svc().host() + ":" + p.svc().port());
            if (p.opt().mode != opensuite.core.HttpMode.HTTP_1) h2++;
        }
        String scope = group != null ? "Sends " + tabs.size() + " tabs from group \"" + group + "\"" : "Sends all " + tabs.size() + " tabs";
        GroupSendDialog.Plan plan = new GroupSendDialog.Plan(scope, tabs.size(), h2, skippedWebSockets, noTarget, hosts);
        GroupSendDialog.Choice choice = GroupSendDialog.ask(owner, ctx, plan);
        if (choice == null) return;
        run(new Job(tabs, prepared, choice, skippedWebSockets, noTarget));
    }

    /** Start a run of an already chosen job and open its results window. */
    void run(Job job) {
        busy = true;
        current = job;
        window = new RaceResultsWindow(ctx == null ? null : ctx.frame(), job.tabs().size(), job.choice().rounds(),
                this::select, this::cancel, this::again);
        window.footnote(footnote(job));
        window.setVisible(true);
        start(job);
    }

    private static String footnote(Job job) {
        StringBuilder s = new StringBuilder();
        if (job.skippedWebSockets() > 0) s.append(job.skippedWebSockets()).append(" WebSocket tab(s) skipped. ");
        if (job.skippedOther() > 0) s.append(job.skippedOther()).append(" tab(s) without a target skipped. ");
        return s.toString().trim();
    }

    private void start(Job job) {
        List<RaceRequest> requests = new ArrayList<>();
        for (int i = 0; i < job.tabs().size(); i++) {
            RepeaterTool.RepeaterTab.Prepared p = job.prepared().get(i);
            job.tabs().get(i).markSending();
            requests.add(new RaceRequest(tool.labelOf(job.tabs().get(i)), p.svc(), p.req(), p.opt()));
        }
        RaceRunner r = new RaceRunner(sender, job.choice().strategy(), MEET_MILLIS, ANSWER_MILLIS);
        runner = r;
        window.progress("Round 1 of " + job.choice().rounds() + ", sending " + requests.size() + " requests...");
        Thread t = new Thread(() -> {
            RaceReport report = null;
            try {
                report = r.run(requests, job.choice().rounds(), round -> SwingUtilities.invokeLater(() -> onRound(job, round)));
            } catch (RuntimeException e) {
                Debug.error("group send failed", e);
            }
            RaceReport done = report;
            SwingUtilities.invokeLater(() -> finish(job, done));
        }, "repeater-race");
        t.setDaemon(true);
        t.start();
    }

    private void onRound(Job job, Round round) {
        window.addRound(round);
        for (Outcome o : round.outcomes()) {
            RepeaterTool.RepeaterTab tab = job.tabs().get(o.index());
            if (o.result() != null) tab.show(job.prepared().get(o.index()), o.result(), o.millis());
            else tab.showFailure(o.error() == null ? "no answer" : o.error());
        }
        int rounds = job.choice().rounds();
        if (round.number() < rounds) window.progress("Round " + (round.number() + 1) + " of " + rounds + ", sending...");
    }

    private void finish(Job job, RaceReport report) {
        busy = false;
        runner = null;
        for (RepeaterTool.RepeaterTab t : job.tabs()) t.stopWaiting();
        int sent = 0, failed = 0, rounds = 0;
        if (report != null) {
            rounds = report.rounds().size();
            for (Round r : report.rounds()) for (Outcome o : r.outcomes()) { sent++; if (!o.answered()) failed++; }
        }
        String text;
        if (report == null) text = "The group could not be sent.";
        else if (report.cancelled()) text = "Cancelled after " + rounds + " of " + job.choice().rounds() + " rounds.";
        else text = "Done: " + (sent - failed) + " of " + sent + " requests answered"
                + (failed > 0 ? "; " + failed + " failed and the rest were released" : "") + ".";
        window.finished(text);
    }

    private void cancel() {
        RaceRunner r = runner;
        if (r != null) {
            window.progress("Cancelling...");
            r.cancel();
        }
    }

    private void again() {
        if (busy || current == null) return;
        busy = true;
        window.restart("Round 1 of " + current.choice().rounds() + ", sending...");
        start(current);
    }

    private void select(Outcome o) {
        Job job = current;
        if (job != null && o.index() < job.tabs().size()) tool.showTab(job.tabs().get(o.index()));
    }

    /** For tests: the window of the latest run. */
    RaceResultsWindow window() { return window; }
}
