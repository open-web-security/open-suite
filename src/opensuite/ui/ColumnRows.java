package opensuite.ui;

import opensuite.script.api.HttpRequestResponse;

/**
 * Where a table gets the message behind each row, for script-backed custom
 * columns. A table that can supply one passes this to
 * {@link TableLayoutMenu#build(JTable, ColumnRows)}; the identity of a row is
 * used to cache a column's computed value until that row changes.
 */
public interface ColumnRows {
    /** A stable identity for this model row, used to cache the computed value. */
    Object key(int row);

    /** The message for this model row, or null before a request has arrived. */
    HttpRequestResponse message(int row);
}
