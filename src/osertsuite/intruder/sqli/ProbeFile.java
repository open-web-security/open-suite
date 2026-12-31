package osertsuite.intruder.sqli;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Reads a database's file: tab-separated lines, {@code title}, {@code error} and {@code probe}.
 * A {@code #} in the first column starts a comment. The payload is the rest of the line, so it may hold bars and spaces.
 */
final class ProbeFile {
    private ProbeFile() { }

    private static final int PROBE_FIELDS = 9;   // probe, technique, context, pair, role, delay, priority, note, payload

    /** @throws IllegalArgumentException with the file, the line and the reason when a line is not acceptable */
    static Dbms parse(String id, List<String> lines) {
        String title = null;
        List<Probe> probes = new ArrayList<>();
        List<ErrorSignature> signatures = new ArrayList<>();
        Set<String> payloads = new HashSet<>();
        Map<String, List<Probe>> pairs = new HashMap<>();
        for (int n = 1; n <= lines.size(); n++) {
            String line = lines.get(n - 1);
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\t", PROBE_FIELDS);
            try {
                switch (f[0]) {
                    case "title" -> {
                        need(f.length == 2, "a title line is: title, a tab, the title");
                        title = f[1];
                    }
                    case "error" -> {
                        need(f.length == 3, "an error line is: error, a label, a regular expression");
                        try { signatures.add(new ErrorSignature(f[1], Pattern.compile(f[2], Pattern.CASE_INSENSITIVE))); }
                        catch (PatternSyntaxException e) { throw new IllegalArgumentException("the expression does not compile: " + e.getDescription()); }
                    }
                    case "probe" -> {
                        need(f.length == PROBE_FIELDS, "a probe line has " + PROBE_FIELDS + " fields");
                        Probe p = probe(f);
                        need(payloads.add(p.text()), "the payload is already in this file");
                        if (p.role() != null) {
                            List<Probe> variants = pairs.computeIfAbsent(p.pair(), k -> new ArrayList<>());
                            need(variants.stream().noneMatch(v -> v.role() == p.role()), "the pair has this variant already");
                            need(variants.stream().allMatch(v -> v.priority() == p.priority()), "both variants of a pair share a priority");
                            variants.add(p);
                        }
                        probes.add(p);
                    }
                    default -> throw new IllegalArgumentException("unknown line type '" + f[0] + "'");
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(id + " line " + n + ": " + e.getMessage());
            }
        }
        if (title == null) throw new IllegalArgumentException(id + ": the file has no title line");
        for (Map.Entry<String, List<Probe>> e : pairs.entrySet())
            if (e.getValue().size() != 2) throw new IllegalArgumentException(id + ": the pair '" + e.getKey() + "' needs a true and a false variant");
        return new Dbms(id, title, probes, signatures);
    }

    private static Probe probe(String[] f) {
        Technique technique = enumOf(Technique.class, f[1], "unknown technique '" + f[1] + "'");
        int delay = 0;
        if (technique == Technique.TIME) {
            delay = integer(f[5], "a time probe needs a delay in seconds");
            need(delay >= 1 && delay <= Probe.MAX_DELAY_SECONDS, "the delay must be 1 to " + Probe.MAX_DELAY_SECONDS + " seconds");
        } else {
            need(f[5].isEmpty(), "only a time probe has a delay");
        }
        int priority = integer(f[6], "a probe needs a priority, 1 to 9");
        need(priority >= Probe.MOST_LIKELY && priority <= Probe.LEAST_LIKELY, "the priority must be " + Probe.MOST_LIKELY + " to " + Probe.LEAST_LIKELY);
        Probe.Role role = null;
        if (technique == Technique.BOOLEAN) {
            need(!f[3].isEmpty(), "a boolean probe needs a pair name");
            role = enumOf(Probe.Role.class, f[4], "a boolean probe's role is TRUE or FALSE");
        } else {
            need(f[3].isEmpty() && f[4].isEmpty(), "only a boolean probe has a pair and a role");
        }
        need(!f[8].isEmpty(), "the payload is empty");
        return new Probe(f[8], technique, f[2], f[3], role, delay, priority, f[7]);
    }

    private static int integer(String text, String reason) {
        try { return Integer.parseInt(text); } catch (NumberFormatException e) { throw new IllegalArgumentException(reason); }
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String text, String reason) {
        try { return Enum.valueOf(type, text); } catch (IllegalArgumentException e) { throw new IllegalArgumentException(reason); }
    }

    private static void need(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
}
