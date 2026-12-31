package osertsuite.script;

import java.util.List;

import osertsuite.script.api.Http;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Issue;
import osertsuite.script.api.Utilities;

/** A scan check: looks at one request and response, may send requests of its own during a scan, and returns what it found. */
public interface CheckFn {
    List<Issue> check(HttpRequestResponse base, Utilities utilities, Http http) throws Exception;
}
