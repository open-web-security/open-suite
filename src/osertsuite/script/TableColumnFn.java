package osertsuite.script;

import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Utilities;

/** A custom column's body: the value to show for one request and response. */
@FunctionalInterface
public interface TableColumnFn {
    Object column(HttpRequestResponse requestResponse, Utilities utilities) throws Exception;
}
