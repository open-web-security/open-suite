package osertsuite.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * The scan policy of one scan: the audit checks the scan was told to run, as a policy of its own in the engine, so that the
 * engine's own choice of checks, and any other scan's, is not touched.
 *
 * <p>The engine has one policy that every audit runs under unless it is given another. A scan that is to run other checks than the
 * engine has chosen is given one made for it, which starts as the engine's own, has the checks it chose turned on and off, and is
 * taken away when the scan is over.
 */
final class ScanPolicy {

    private ScanPolicy() {}

    /** A rule of the engine's, as far as the plan needs it: its number and whether the engine has it on. */
    record Rule(String id, boolean enabled) {}

    /**
     * The rules of a scan's policy that are on, given the engine's rules as they are and the scan's choice: those the choice turns off
     * are out, those it turns on are in, and the rest are as the engine has them. A number the choice names that is not a rule of the
     * engine is not in the answer (it cannot be turned on).
     */
    static List<String> wanted(List<Rule> engine, ScanConfig.CheckChoice choice) {
        List<String> on = new ArrayList<>();
        for (Rule r : engine) {
            boolean wanted = choice.disable().contains(r.id()) ? false : choice.enable().contains(r.id()) ? true : r.enabled();
            if (wanted) on.add(r.id());
        }
        return on;
    }

    /** A policy made for a scan: its name, and how many checks it runs. */
    record Made(String name, int rules) {}

    /** The name of the policy made for a task. */
    static String nameFor(int task) { return "OSERT Suite scan " + task; }

    /**
     * Make the scan's policy: every rule at the strength and threshold the configuration gives, those the choice names on or off, and the
     * rest as the engine has them. Returns its name, or null when the configuration makes no choice and the scan runs under the engine's own.
     * A policy that cannot be made is taken away again and the failure is thrown: a scan told to leave a check out is not to run it.
     */
    static Made create(ZapApi api, int task, ScanConfig cfg) throws Exception {
        ScanConfig.CheckChoice choice = cfg.more().checks();
        if (!choice.any()) return null;
        String name = nameFor(task);
        try { api.removeScanPolicy(name); } catch (Exception ignore) { /* none was left from before */ }
        List<Rule> rules = new ArrayList<>();
        for (var s : api.activeScanners()) {
            String id = ZapApi.str(s, "id");
            if (id != null) rules.add(new Rule(id, "true".equalsIgnoreCase(ZapApi.str(s, "enabled"))));
        }
        List<String> on = wanted(rules, choice);
        List<String> off = new ArrayList<>();
        for (Rule r : rules) if (!on.contains(r.id())) off.add(r.id());
        api.addScanPolicy(name, cfg.attackStrength(), cfg.alertThreshold());
        try {
            // A new policy starts with the rules on at the engine's defaults, but is not trusted to: every rule the scan runs is turned on, and
            // every rule it is not to run is turned off. Setting the strength and the threshold of a rule is best effort, as it is for the
            // engine's own policy: a rule the engine will not set runs at the policy's.
            api.setPolicyEnabled(name, on, true);
            api.setPolicyEnabled(name, off, false);
            for (String id : on) {
                try {
                    api.setPolicyStrength(name, id, cfg.attackStrength());
                    api.setPolicyThreshold(name, id, cfg.alertThreshold());
                } catch (Exception e) {
                    osertsuite.core.Debug.log("strength or threshold for rule " + id + " of " + name + ": " + e);
                }
            }
        } catch (Exception e) {
            try { api.removeScanPolicy(name); } catch (Exception ignore) { /* it is not run under */ }
            throw e;
        }
        return new Made(name, on.size());
    }

    /** Take the scan's policy away once the scan is over; one the engine will not take away is left in it. */
    static void end(ZapApi api, Made made) {
        if (made == null) return;
        try { api.removeScanPolicy(made.name()); } catch (Exception e) { osertsuite.core.Debug.log("scan policy " + made.name() + " not removed: " + e); }
    }
}
