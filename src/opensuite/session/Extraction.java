package opensuite.session;

import opensuite.core.HttpMessage;

import java.io.Serializable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A rule that pulls one named value out of a macro's response. */
public final class Extraction implements Serializable {
    private static final long serialVersionUID = 1L;

    public enum From { COOKIE, REGEX, HEADER }

    /** How long one extraction pattern may take on one response body. */
    static final long FIND_LIMIT_MS = 1000;

    public String name = "";        // the name this value is remembered under
    public From from = From.REGEX;
    public String pattern = "";     // COOKIE: cookie name; HEADER: header name; REGEX: group 1 (or whole match)

    public Extraction() {}

    public Extraction(String name, From from, String pattern) {
        this.name = name; this.from = from; this.pattern = pattern;
    }

    public String extract(HttpMessage resp, CookieJar jar) {
        if (resp == null || pattern == null || pattern.isEmpty()) return null;
        try {
            switch (from) {
                case HEADER:
                    return resp.header(pattern);
                case COOKIE:
                    for (Cookie c : jar.all()) if (c.name.equals(pattern)) return c.value;
                    return null;
                case REGEX:
                default:
                    // The pattern may be a user's (or a project file's) and the
                    // body is the target's: a backtracking pattern gets a
                    // bounded time on this sending thread, then no value,
                    // rather than holding the send forever. Scope's matching
                    // is bounded the same way, at a shorter limit for its
                    // much smaller strings.
                    Matcher m = Pattern.compile(pattern).matcher(
                            opensuite.core.DeadlineText.within(resp.bodyText(), FIND_LIMIT_MS));
                    if (!m.find()) return null;
                    return m.groupCount() >= 1 ? m.group(1) : m.group(0);
            }
        } catch (Exception | StackOverflowError e) {   // a deep user regex on a big body must not kill the sender
            return null;
        }
    }

    @Override public String toString() { return name + " (" + from + ": " + pattern + ")"; }
}
