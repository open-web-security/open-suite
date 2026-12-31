package osertsuite.intruder;

import java.util.List;

/** The rules for payload sets that copy another set: which attacks allow it, what may be copied, and how many requests it makes. */
final class CopiedPayloads {

    private CopiedPayloads() { }

    /**
     * What is wrong with the sets that copy another, to be said before the attack starts; null when nothing is. A set
     * can only copy a different set that has payloads of its own, and only in an attack that has a set for each position.
     */
    static String problem(List<PayloadSet> sets, AttackType type) {
        boolean anyChain = false;
        for (PayloadSet s : sets) anyChain |= s.isChain();
        for (int k = 0; k < sets.size(); k++) {
            int from = sets.get(k).copiesFrom();
            if (from < 0) continue;
            int number = k + 1;
            if (anyChain) return osertsuite.i18n.I18n.t("Payload set {0} (copy other payload) cannot be used in the same attack as a payload set whose payloads come from the responses.", number);
            if (type == AttackType.SNIPER || type == AttackType.BATTERING_RAM)
                return osertsuite.i18n.I18n.t("Payload set {0} (copy other payload) needs a pitchfork or cluster bomb attack, which has a payload set for each position.", number);
            if (from == k) return osertsuite.i18n.I18n.t("Payload set {0} (copy other payload) copies itself.", number);
            if (from >= sets.size()) return osertsuite.i18n.I18n.t("Payload set {0} (copy other payload) copies a payload set that is not in this attack.", number);
            if (sets.get(from).copiesFrom() >= 0) return osertsuite.i18n.I18n.t("Payload set {0} (copy other payload) copies payload set {1}, which copies another set itself.", number, from + 1);
            if (sets.get(from).isChain()) return osertsuite.i18n.I18n.t("Payload set {0} (copy other payload) copies payload set {1}, whose payloads come from the responses.", number, from + 1);
        }
        return null;
    }

    /** The payload count of set {@code k} as the attack sees it: its own, or for a copy the number of the set it copies. */
    static int size(List<PayloadSet> sets, int k, int[] ownSizes) {
        int from = sets.get(k).copiesFrom();
        return from < 0 ? ownSizes[k] : from < sets.size() && from != k && sets.get(from).copiesFrom() < 0 ? ownSizes[from] : 0;
    }

    /** The request count's size for set {@code k}: a copy adds no combinations to a cluster bomb, whose requests are the product of the sets' sizes. */
    static int sizeForRequests(List<PayloadSet> sets, int k, int[] ownSizes, AttackType type) {
        return sets.get(k).copiesFrom() >= 0 && type == AttackType.CLUSTER_BOMB ? 1 : size(sets, k, ownSizes);
    }

    /** For each set, the number of the set it copies, or -1. */
    static int[] sources(List<PayloadSet> sets) {
        int[] out = new int[sets.size()];
        for (int k = 0; k < out.length; k++) out[k] = sets.get(k).copiesFrom();
        return out;
    }
}
