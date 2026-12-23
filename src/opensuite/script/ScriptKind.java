package opensuite.script;

import java.nio.file.Path;

/**
 * What a library script does. Everything that differs from one kind to
 * another is here: the signature a script is the body of, the interface the
 * compiler makes of it, its folder, and the letter that keeps one kind's
 * compiled classes apart from another's. Making a new kind runnable is one
 * more line, with the interface its scripts implement.
 */
public enum ScriptKind {
    FILTER("Filter", "boolean matches(HttpRequestResponse requestResponse, Utilities utilities)", FilterFn.class, "F"),
    CUSTOM_ACTION("Custom action", "void action(HttpRequestResponse requestResponse, Utilities utilities)", CustomActionFn.class, "S"),
    SCAN_CHECK("Custom scan check", "List<Issue> check(HttpRequestResponse base, Utilities utilities, Http http)", CheckFn.class, "K"),
    TABLE_COLUMN("Custom column", "Object column(HttpRequestResponse requestResponse, Utilities utilities)", TableColumnFn.class, "T"),
    WS_COLUMN("WebSocket custom column", "Object column(WebSocketMessage message, Utilities utilities)", WsColumnFn.class, "W");

    public final String label, signature;
    /** The interface a script of this kind is compiled to implement. */
    final Class<?> function;
    /** Starts the name of every class compiled for this kind, and so also its cache key. */
    final String prefix;

    ScriptKind(String label, String signature, Class<?> function, String prefix) {
        this.label = label;
        this.signature = signature;
        this.function = function;
        this.prefix = prefix;
    }

    /** True when scripts of this kind can be compiled and run. */
    public boolean runnable() { return function != null; }

    /** The name of the method a script of this kind is the body of ("check"). */
    String entry() {
        String head = signature.substring(0, signature.indexOf('('));
        return head.substring(head.lastIndexOf(' ') + 1);
    }

    /** The kind with this label or name, or FILTER when there is none. */
    public static ScriptKind of(String label) {
        for (ScriptKind k : values()) if (k.label.equalsIgnoreCase(label) || k.name().equalsIgnoreCase(label)) return k;
        return FILTER;
    }

    /** The folder name of this kind under the library root. */
    public String dir() { return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'); }

    /** The folder of this kind under {@code root}. */
    public Path dir(Path root) { return root.resolve(dir()); }

    /** The script library: one folder for each kind, in the user's home. */
    public static Path root() { return Path.of(System.getProperty("user.home", "."), ".opensuite", "scripts"); }
}
