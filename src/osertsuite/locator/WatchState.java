package osertsuite.locator;

import java.io.Serializable;

/**
 * What is saved of a {@link Watch} in a project: the search, not what it found. A field added later reads as null or false in a
 * project saved before it, so {@link #toWatch} must keep treating a missing value as the way it was.
 */
public record WatchState(String name, String type, String text, boolean regex, boolean matchCase, boolean invert,
                         boolean requestHeaders, boolean requestBody, boolean responseHeaders, boolean responseBody,
                         boolean suiteScope, boolean enabled) implements Serializable {

    private static final long serialVersionUID = 1L;

    static WatchState of(Watch w) {
        LocatorSearch.Options o = w.options();
        return new WatchState(w.name(), o.type().name(), o.text(), o.regex(), o.matchCase(), o.invert(),
                o.parts().requestHeaders(), o.parts().requestBody(), o.parts().responseHeaders(), o.parts().responseBody(),
                w.suiteScope(), w.enabled());
    }

    /** The watch this describes, or null when it names a kind of search this version does not have or is not a search that can run. */
    Watch toWatch() {
        LocatorSearch.Type kind;
        try { kind = LocatorSearch.Type.valueOf(type == null ? "" : type); } catch (IllegalArgumentException unknown) { return null; }
        LocatorSearch.Options o = new LocatorSearch.Options(kind, text == null ? "" : text, regex, matchCase, invert,
                new LocatorSearch.Parts(requestHeaders, requestBody, responseHeaders, responseBody));
        if (LocatorSearch.problem(o) != null) return null;
        Watch w = new Watch(name == null ? "" : name, o, suiteScope);
        w.setEnabled(enabled);
        return w;
    }
}
