package osertsuite.race;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure reading of a round: which answers were the same. */
public final class RaceAnalysis {
    private RaceAnalysis() { }

    /** Outcomes with the same signature; the largest group first, ties in the order first seen. */
    public record Group(String key, String label, List<Outcome> outcomes) {
        public int count() { return outcomes.size(); }
    }

    public static List<Group> groups(Round round, Signature signature) {
        Map<String, Group> byKey = new LinkedHashMap<>();
        for (Outcome o : round.outcomes()) {
            String key = signature.key(o.result() != null ? o.result() : failed(o));
            Group g = byKey.get(key);
            if (g == null) {
                g = new Group(key, signature.label(o.result() != null ? o.result() : failed(o)), new ArrayList<>());
                byKey.put(key, g);
            }
            g.outcomes().add(o);
        }
        List<Group> out = new ArrayList<>(byKey.values());
        out.sort((a, b) -> Integer.compare(b.count(), a.count()));   // stable: ties keep the order first seen
        return out;
    }

    private static osertsuite.core.HttpClient.Result failed(Outcome o) {
        osertsuite.core.HttpClient.Result r = new osertsuite.core.HttpClient.Result();
        r.error = o.error() == null ? "" : o.error();
        return r;
    }
}
