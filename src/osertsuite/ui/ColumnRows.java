package osertsuite.ui;

import osertsuite.script.ColumnRun;
import osertsuite.script.ScriptKind;
import osertsuite.script.TableColumnFn;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Utilities;

/**
 * Where a table gets the message behind each row, for script-backed custom
 * columns. A table that can supply one passes this to
 * {@link TableLayoutMenu#build(JTable, ColumnRows)}; the identity of a row is
 * used to cache a column's computed value until that row changes.
 *
 * <p>A table of HTTP messages answers {@link #message}; a table of other
 * messages (WebSockets history) names its own script kind and runs the
 * compiled script on a row itself.
 */
public interface ColumnRows {
    /** A stable identity for this model row, used to cache the computed value. */
    Object key(int row);

    /** The message for this model row, or null before a request has arrived. */
    HttpRequestResponse message(int row);

    /** The kind of script this table's custom columns are. */
    default ScriptKind kind() { return ScriptKind.TABLE_COLUMN; }

    /** Run a compiled column script of {@link #kind()} on one row, or null when the row has no message yet. */
    default ColumnRun.Result run(Object fn, int row, Utilities utilities) {
        HttpRequestResponse rr = message(row);
        return rr == null ? null : ColumnRun.value((TableColumnFn) fn, rr, utilities);
    }
}
