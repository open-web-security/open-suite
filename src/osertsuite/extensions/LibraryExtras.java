package osertsuite.extensions;

import javax.swing.JComponent;
import java.awt.Component;
import java.util.List;
import java.util.Set;

/**
 * What a kind of script adds to the script library panel beyond listing and
 * editing: a tick on each row, something under the editor, buttons in the empty
 * state, a starting text. The panel knows nothing of any kind in particular; a
 * kind that needs more than the plain library (scan checks do) is one more
 * implementation of this, and the panel does not change.
 */
interface LibraryExtras {

    /** What the panel offers its extras: the script open in the editor and the library's own state. */
    interface Host {
        /** The script open in the editor, or null when none is (or the script is a new one). */
        ScriptLibraryPanel.Script editing();
        /** The editor's text now, saved or not. */
        String editorText();
        /** The text of the script as it was last read from its file, without reading the file again. */
        String savedText(ScriptLibraryPanel.Script script);
        /** The panel, for dialogs and for asking whether it is showing. */
        Component component();
        /** List the library again. */
        void reload();
        /** Read the ticks and names of the rows again. */
        void refreshRows();
    }

    LibraryExtras NONE = new LibraryExtras() { };

    /** Called once, before anything is shown. */
    default void attach(Host host) { }

    /** True when each row starts with a tick. */
    default boolean ticks() { return false; }

    /** What a hover over the ticks' column heading says. */
    default String tickTip() { return null; }

    /** Whether the script, with this text, is ticked. */
    default boolean isOn(String name, String text) { return false; }

    /** The user ticked or unticked the script, with this text. */
    default void setOn(String name, String text, boolean on) { }

    /** The name as the table shows it. */
    default String label(String name, String text) { return name; }

    /** What goes under the editor, or null. */
    default JComponent footer() { return null; }

    /** The text a new script starts from, or null for the panel's own. */
    default String starter() { return null; }

    /** Buttons for the empty state, after the panel's own. */
    default List<JComponent> emptyButtons() { return List.of(); }

    /** The editor was opened on a script, or on a new one. */
    default void opened() { }

    /** The text in the editor changed. */
    default void editorChanged() { }

    /** A script was saved from the editor: one that was there under this name, or, when it is not {@code known}, new to it. */
    default void saved(String name, String text, boolean known) { }

    /** The library was listed: these are the scripts in it. */
    default void listed(Set<String> names) { }

    /** The panel became visible or hidden: a kind that keeps something up to date starts and stops here. */
    default void showing(boolean on) { }
}
