package opensuite.script;

import java.util.List;

import opensuite.script.api.HttpRequestResponse;
import opensuite.script.api.Issue;
import opensuite.script.api.Utilities;

/** A scan check: looks at one request and response and returns what it found. */
public interface CheckFn {
    List<Issue> check(HttpRequestResponse base, Utilities utilities) throws Exception;
}
