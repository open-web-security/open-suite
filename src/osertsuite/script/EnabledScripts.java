package osertsuite.script;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import osertsuite.core.Settings;

/**
 * Which scripts of one kind are switched on. A script is on only while it is
 * the one the user switched on: what is kept is its name with a hash of its
 * text, so an import, a file dropped into the folder or an edit made outside
 * the editor under the same name leaves it off. The choice is the user's own
 * and is kept under an {@code ext.} setting, which no project file carries, so
 * a project from someone else cannot switch on code here.
 *
 * <p>It is not specific to scan checks: any kind that runs a script on its own
 * (a filter applied to every row, a script run on every request) asks the same
 * question and takes the same answer, under a key of its own.
 */
public final class EnabledScripts {

    /** The setting that holds the choice for a kind. */
    public static String key(ScriptKind kind) { return "ext.scripts." + kind.dir() + ".enabled"; }

    private final Settings settings;
    private final String key;

    public EnabledScripts(Settings settings, ScriptKind kind) {
        this.settings = settings;
        this.key = key(kind);
    }

    /** A number that changes when the choice does, whoever made it (settings can be loaded); cheap to ask. */
    public long stamp() { return settings.get(key, "").hashCode(); }

    /** True when {@code name} was switched on with exactly this text. */
    public synchronized boolean isEnabled(String name, String source) {
        return pin(source).equals(read().get(name));
    }

    /** Switch a script on, as this text. */
    public synchronized void enable(String name, String source) {
        Map<String, String> m = read();
        m.put(name, pin(source));
        write(m);
    }

    public synchronized void disable(String name) {
        Map<String, String> m = read();
        if (m.remove(name) != null) write(m);
    }

    /** The user saved this text from the editor: a script that was on stays on, as this text. Others are left as they are. */
    public synchronized void repin(String name, String source) {
        Map<String, String> m = read();
        if (m.containsKey(name)) { m.put(name, pin(source)); write(m); }
    }

    /** Forget the scripts that are no longer in the library. */
    public synchronized void prune(Set<String> existing) {
        Map<String, String> m = read();
        if (m.keySet().retainAll(existing)) write(m);
    }

    /** Half of the text's SHA-256: far more than enough to tell two scripts apart, and short enough for a setting. */
    private static String pin(String source) { return ScriptCompiler.sha256(source).substring(0, 32); }

    private Map<String, String> read() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : settings.get(key, "").split("\n")) {
            int tab = line.lastIndexOf('\t');
            if (tab > 0) m.put(line.substring(0, tab), line.substring(tab + 1));
        }
        return m;
    }

    private void write(Map<String, String> m) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) b.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        settings.set(key, b.toString());
    }
}
