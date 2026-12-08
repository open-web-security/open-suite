package opensuite.intruder.sqli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The bundled databases, read once from the files beside this class, and the payload lists made from them.
 * Nothing in it changes after it is built.
 */
public final class SqlCatalogue {

    /** One entry of the "Add from list" chooser: its title, with how many payloads, and the payloads. */
    public record NamedList(String name, List<String> items) { }

    private static final String GENERIC = "generic";

    private final List<Dbms> databases;

    private SqlCatalogue(List<Dbms> databases) { this.databases = List.copyOf(databases); }

    private static final class Holder {
        static final SqlCatalogue STANDARD = load();
    }

    /** The bundled catalogue. */
    public static SqlCatalogue standard() { return Holder.STANDARD; }

    private static SqlCatalogue load() {
        List<Dbms> all = new ArrayList<>();
        for (String id : lines("index.txt")) {
            if (id.isBlank()) continue;
            all.add(ProbeFile.parse(id.strip(), lines(id.strip() + ".txt")));
        }
        return new SqlCatalogue(all);
    }

    private static List<String> lines(String resource) {
        try (InputStream in = SqlCatalogue.class.getResourceAsStream(resource)) {
            if (in == null) throw new IllegalStateException("the SQL injection file " + resource + " is missing");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            return r.lines().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The generic file and each database's own. */
    public List<Dbms> databases() { return databases; }

    /**
     * The lists the chooser offers: any database (generic probes), each database alphabetically (the generic
     * probes, then its own), and all databases (every payload once).
     */
    public List<NamedList> lists() {
        Dbms generic = databases.stream().filter(d -> d.id().equals(GENERIC)).findFirst().orElseThrow();
        List<Dbms> others = databases.stream().filter(d -> d != generic)
                .sorted(Comparator.comparing(d -> d.title().toLowerCase(Locale.ROOT))).toList();
        List<NamedList> out = new ArrayList<>();
        out.add(named("any database", generic.probes()));
        Set<Probe> everything = new LinkedHashSet<>(generic.probes());
        for (Dbms d : others) {
            List<Probe> probes = new ArrayList<>(generic.probes());
            probes.addAll(d.probes());
            out.add(named(d.title(), probes));
            everything.addAll(d.probes());
        }
        out.add(named("all databases", new ArrayList<>(everything)));
        return List.copyOf(out);
    }

    private static NamedList named(String what, List<Probe> probes) {
        List<String> items = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int waits = 0, delay = 0;
        for (Probe p : probes) {
            if (!seen.add(p.text())) continue;
            items.add(p.text());
            if (p.technique() == Technique.TIME) { waits++; delay = Math.max(delay, p.delaySeconds()); }
        }
        String detail = items.size() + " payloads" + (waits > 0 ? ", " + waits + " wait " + delay + " s" : "");
        return new NamedList("SQL injection for " + what + " (" + detail + ")", List.copyOf(items));
    }

    /** Every probe, in any database, whose payload is exactly this text; none when it is not one of ours. */
    public List<Probe> probesFor(String payload) {
        List<Probe> out = new ArrayList<>();
        for (Dbms d : databases)
            for (Probe p : d.probes())
                if (p.text().equals(payload)) out.add(p);
        return out;
    }
}
