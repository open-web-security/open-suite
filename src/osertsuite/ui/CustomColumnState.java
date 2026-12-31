package osertsuite.ui;

import osertsuite.core.Settings;
import osertsuite.script.EnabledScripts;
import osertsuite.script.ScriptCompiler;
import osertsuite.script.ScriptKind;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * The custom-column definitions that travel with a saved project. Only the
 * name and the script source are stored; a compiled function is made again on
 * restore, and only when this installation is allowed to run that script.
 *
 * <p>{@link #pin(Settings)} records that a script was saved here, so it may run
 * when the project is reopened here. A column from a project saved elsewhere
 * is kept in the file but will not be run: the same trust rule the history
 * filter uses, so opening a project cannot execute someone else's code.
 */
public final class CustomColumnState implements Serializable {
    private static final long serialVersionUID = 1L;

    /** One column: its header and the body of its column script. */
    public record Def(String name, String source) implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    private final List<Def> columns;

    public CustomColumnState(List<Def> columns) {
        this.columns = new ArrayList<>(columns);
    }

    /** The saved columns, in the order they were added. */
    public List<Def> columns() { return List.copyOf(columns); }

    public boolean isEmpty() { return columns.isEmpty(); }

    /** The settings key that holds the pin for one column's script. */
    private static String pinName(String source) {
        return "Applied column " + ScriptCompiler.sha256(source).substring(0, 16);
    }

    private static EnabledScripts pins(Settings settings) {
        return new EnabledScripts(settings, ScriptKind.TABLE_COLUMN);
    }

    /** Record that these scripts were saved by this installation, so they may run on restore. */
    public void pin(Settings settings) {
        EnabledScripts p = pins(settings);
        for (Def d : columns) {
            if (d.source() != null && !p.isEnabled(pinName(d.source()), d.source()))
                p.enable(pinName(d.source()), d.source());
        }
    }

    /** Whether this installation saved the script, and so may run it on restore. */
    public boolean mayRun(String source, Settings settings) {
        return source != null && pins(settings).isEnabled(pinName(source), source);
    }
}
