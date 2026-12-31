package osertsuite.intruder.sqli;

import java.util.List;

/** One database's own probes and the errors that name it. The generic file is one of these too. */
public record Dbms(String id, String title, List<Probe> probes, List<ErrorSignature> signatures) {
    public Dbms {
        probes = List.copyOf(probes);
        signatures = List.copyOf(signatures);
    }
}
