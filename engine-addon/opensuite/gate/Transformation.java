package opensuite.gate;

import java.util.ArrayList;
import java.util.List;

/**
 * Suspicious input transformation: input an application takes in, changes in some way, and then goes on to use. A
 * value that comes back as another one, where nothing the page was asked to do explains it, has been decoded again or
 * had its escapes read before it was used, and what is decoded late is often decoded after it was checked.
 *
 * <p>A probe is a random word, one character written as an escape, and another random word. The words are the only
 * thing in the page that could have come from the probe, so a page that gives back the words with the <em>character</em>
 * between them has read the escape, and nothing else can have put it there. No class of the engine is used here, so the
 * judgement can be tried without one.
 */
public final class Transformation {

    private Transformation() {}

    /** The ways a character may be written, each of which one reader or another takes for the character. */
    public enum Kind {
        HEX_ESCAPE("a hex escape (\\x41)"),
        UNICODE_ESCAPE("a unicode escape (\\u0042)"),
        URL_TWICE("a second URL decoding (%43)"),
        HTML_ENTITY("an HTML entity (&#68;)");

        private final String words;
        Kind(String words) { this.words = words; }
        public String words() { return words; }
    }

    /** Where the value was found, which decides what its own format already reads and so what is no surprise. */
    public enum Where { FORM, HEADER, JSON, OTHER }

    /** A value to send, and what it would come back as if its escape were read. */
    public record Probe(Kind kind, String sent, String expected) {}

    /** What was found. */
    public record Finding(Kind kind, String detail) {}

    /**
     * The probes that are fair to send to a value found here. A JSON body reads {@code \u0042} itself and a cookie is
     * URL-decoded once by many frameworks; a value that came back changed for that reason would be no finding.
     */
    public static List<Probe> probes(String before, String after, Where where) {
        List<Probe> out = new ArrayList<>();
        out.add(new Probe(Kind.HEX_ESCAPE, before + "\\x41" + after, before + "A" + after));
        if (where == Where.FORM || where == Where.HEADER)
            out.add(new Probe(Kind.UNICODE_ESCAPE, before + "\\u0042" + after, before + "B" + after));
        if (where != Where.HEADER)
            out.add(new Probe(Kind.URL_TWICE, before + "%43" + after, before + "C" + after));
        if (where != Where.OTHER)
            out.add(new Probe(Kind.HTML_ENTITY, before + "&#68;" + after, before + "D" + after));
        return out;
    }

    /** Whether the page gave back the word at all. A value that is not reflected cannot be seen to be changed. */
    public static boolean reflects(String body, String word) {
        return body != null && body.contains(word);
    }

    /** A finding when the page gave back the probe as the character, or null. */
    public static Finding judge(Probe probe, String body) {
        if (body == null || !body.contains(probe.expected())) return null;
        return new Finding(probe.kind(), "the value " + probe.sent() + " came back as " + probe.expected() + ": "
                + probe.kind().words() + " was read before the value was used");
    }
}
