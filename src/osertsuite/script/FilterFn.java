package osertsuite.script;

import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Utilities;

/** A compiled filter script: the script's body is the body of {@link #matches}; true keeps the item on show. */
public interface FilterFn {
    boolean matches(HttpRequestResponse requestResponse, Utilities utilities) throws Exception;
}
