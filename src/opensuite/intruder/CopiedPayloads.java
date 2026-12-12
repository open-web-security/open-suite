package opensuite.intruder;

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
            String name = "Payload set " + (k + 1) + " (copy other payload)";
            if (anyChain) return name + " cannot be used in the same attack as a payload set whose payloads come from the responses.";
            if (type == AttackType.SNIPER || type == AttackType.BATTERING_RAM)
                return name + " needs a pitchfork or cluster bomb attack, which has a payload set for each position.";
            if (from >= sets.size() || from == k)
                return name + (from == k ? " copies itself." : " copies a payload set that is not in this attack.");
            if (sets.get(from).copiesFrom() >= 0) return name + " copies payload set " + (from + 1) + ", which copies another set itself.";
            if (sets.get(from).isChain()) return name + " copies payload set " + (from + 1) + ", whose payloads come from the responses.";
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
