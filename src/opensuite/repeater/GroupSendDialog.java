package opensuite.repeater;

import opensuite.core.SuiteContext;
import opensuite.race.RaceRunner;
import opensuite.race.ReleaseStrategy;
import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.Component;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The question asked before a group is sent together: how to release and how many rounds, with what will be sent stated. */
final class GroupSendDialog {
    private GroupSendDialog() { }

    /** What the dialog says about the set about to be sent. */
    record Plan(String scope, int tabs, int http2, int skippedWebSockets, int skippedOther, List<String> hosts) { }

    record Choice(ReleaseStrategy strategy, int rounds) { }

    static final String KEY_ROUNDS = "repeater.race.rounds";
    static final String KEY_METHOD = "repeater.race.method";

    /** Why this many requests cannot be sent, or null when they can. */
    static String problem(int requestsPerRound) {
        if (requestsPerRound > RaceRunner.MAX_REQUESTS) {
            return "Cap is " + RaceRunner.MAX_REQUESTS + " requests a round; this group has " + requestsPerRound + ".";
        }
        return null;
    }

    /** The hosts as one short line: the first two, then how many more. */
    static String hostLine(List<String> hosts) {
        Set<String> unique = new LinkedHashSet<>(hosts);
        List<String> list = List.copyOf(unique);
        if (list.size() <= 2) return String.join(", ", list);
        return list.get(0) + ", " + list.get(1) + " and " + (list.size() - 2) + " more";
    }

    /** Null when the user cancelled. */
    static Choice ask(Component owner, SuiteContext ctx, Plan plan) {
        List<ReleaseStrategy> strategies = ReleaseStrategy.all();
        JComboBox<ReleaseStrategy> method = new JComboBox<>(strategies.toArray(new ReleaseStrategy[0]));
        method.setFont(Ui.PLAIN);
        method.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                return super.getListCellRendererComponent(l, v instanceof ReleaseStrategy r ? r.title() : v, i, s, f);
            }
        });
        String saved = ctx == null ? "" : ctx.settings().get(KEY_METHOD, "");
        for (ReleaseStrategy s : strategies) if (s.id().equals(saved)) method.setSelectedItem(s);
        int rounds0 = ctx == null ? 1 : ctx.settings().getInt(KEY_ROUNDS, 1);
        JSpinner rounds = new JSpinner(new SpinnerNumberModel(Math.max(1, Math.min(RaceRunner.MAX_ROUNDS, rounds0)), 1, RaceRunner.MAX_ROUNDS, 1));

        JLabel hint = Ui.label("<html><body style='width:380px'>Opens every connection first, then sends the last byte of all requests at once. "
                + "Use it to test race conditions, for example redeeming a coupon twice.</body></html>");
        JLabel scope = Ui.bold(plan.scope());
        JLabel help = Ui.label("");
        JLabel perRound = Ui.label("");
        JLabel total = Ui.label("");
        JLabel notes = Ui.label("");
        JLabel warning = Ui.label("");
        warning.setForeground(Ui.ERROR_RED);
        JPanel form = Ui.form("Release:", method, "Rounds:", Ui.natural(rounds));
        JPanel body = Ui.vbox(hint, Box.createVerticalStrut(8), scope, Box.createVerticalStrut(8), form,
                help, Box.createVerticalStrut(6), perRound, total, notes, Box.createVerticalStrut(4), warning);

        JButton cancel = Ui.button("Cancel"), ok = Ui.primaryButton("Send together", null);
        Runnable refresh = () -> {
            ReleaseStrategy s = (ReleaseStrategy) method.getSelectedItem();
            int r = ((Number) rounds.getValue()).intValue();
            help.setText("<html><body style='width:380px'>" + s.help() + "</body></html>");
            perRound.setText("Requests per round: " + plan.tabs() + " to " + hostLine(plan.hosts()));
            total.setText("Total requests: " + plan.tabs() + " x " + r + " = " + (plan.tabs() * r));
            StringBuilder n = new StringBuilder();
            if (plan.skippedWebSockets() > 0) n.append(plan.skippedWebSockets()).append(plan.skippedWebSockets() == 1 ? " WebSocket tab skipped. " : " WebSocket tabs skipped. ");
            if (plan.skippedOther() > 0) n.append(plan.skippedOther()).append(plan.skippedOther() == 1 ? " tab has no target and is skipped. " : " tabs have no target and are skipped. ");
            if (plan.http2() > 0) n.append("HTTP/2 tabs start together but not in one packet.");
            notes.setText(n.toString().isBlank() ? " " : "<html><body style='width:380px'>" + n + "</body></html>");
            String problem = problem(plan.tabs());
            warning.setText(problem == null ? " " : problem);
            ok.setEnabled(problem == null);
        };
        method.addActionListener(e -> refresh.run());
        rounds.addChangeListener(e -> refresh.run());
        refresh.run();

        if (!Ask.confirm(owner, "Send group together", body, cancel, ok, rounds)) return null;
        ReleaseStrategy chosen = (ReleaseStrategy) method.getSelectedItem();
        int r = ((Number) rounds.getValue()).intValue();
        if (ctx != null) {
            ctx.settings().set(KEY_METHOD, chosen.id());
            ctx.settings().setInt(KEY_ROUNDS, r);
        }
        return new Choice(chosen, r);
    }
}
