package opensuite.script;

import java.util.List;

import opensuite.script.api.Http;
import opensuite.script.api.HttpRequestResponse;
import opensuite.script.api.Issue;
import opensuite.script.api.Utilities;

/** A scan check: looks at one request and response, may send requests of its own during a scan, and returns what it found. */
public interface CheckFn {
    List<Issue> check(HttpRequestResponse base, Utilities utilities, Http http) throws Exception;
}
