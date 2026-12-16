package opensuite.proxy;

import opensuite.core.HttpMessage;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Tries a match and replace rule on a sample message and shows what comes out, by running the very code the proxy runs, so that
 * a trial and the traffic cannot disagree. The rule is tried even when it is switched off, and is not changed by the trial.
 */
public final class RuleTrial {
    private RuleTrial() {}

    /** What a trial made of the sample: the text after the rule (with plain line ends), whether it differs, and a note to show. */
    public record Outcome(String output, boolean changed, String note) {}

    /** How long a trial may take before it is given up on; a pattern that backtracks without end would otherwise hold the box. */
    static volatile long timeoutMillis = 3000;

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "rule-trial");
        t.setDaemon(true);
        return t;
    });

    /** A sample of the kind the rule works on, to start the box with. */
    public static String sampleFor(String type) {
        if (MatchReplaceRule.WS_BOTH.equals(type) || MatchReplaceRule.WS_TO_SERVER.equals(type) || MatchReplaceRule.WS_TO_CLIENT.equals(type))
            return "{\"action\":\"ping\",\"role\":\"user\"}";
        if (type != null && type.startsWith("response"))
            return "HTTP/1.1 200 OK\nContent-Type: text/html\nSet-Cookie: sid=abc123; HttpOnly\nStrict-Transport-Security: max-age=31536000\nContent-Length: 18\n\n<p>Hello world</p>";
        return "GET /search?q=test HTTP/1.1\nHost: example.com\nUser-Agent: Mozilla/5.0\nAccept: text/html\nReferer: https://example.com/\n\nname=value";
    }

    /** Run {@code rule} on {@code sample}. Never throws; a sample or rule that is missing changes nothing. */
    public static Outcome run(MatchReplaceRule rule, String sample) {
        String text = sample == null ? "" : sample.replace("\r\n", "\n").replace('\r', '\n');
        if (rule == null || text.isEmpty()) return new Outcome(text, false, "Nothing to try: " + (rule == null ? "there is no rule." : "the sample is empty."));
        MatchReplaceRule copy = new MatchReplaceRule(true, rule.type, rule.match, rule.replace, rule.comment);
        copy.literal = rule.literal;
        copy.name = rule.name;
        Future<String> work = POOL.submit(() -> apply(copy, text));
        String out;
        try { out = work.get(timeoutMillis, TimeUnit.MILLISECONDS); }
        catch (TimeoutException slow) {
            work.cancel(true);
            return new Outcome(text, false, "The rule took too long on this sample and was given up on: its pattern may backtrack without end.");
        }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return new Outcome(text, false, "Interrupted."); }
        catch (ExecutionException e) { return new Outcome(text, false, "The rule could not be tried: " + e.getCause()); }
        boolean changed = !out.equals(text);
        return new Outcome(out, changed, note(rule, text, changed));
    }

    private static String apply(MatchReplaceRule rule, String text) {
        if (isWebSocket(rule.type)) {
            return MatchReplaceRule.applyAllWs(List.of(rule), text, !MatchReplaceRule.WS_TO_CLIENT.equals(rule.type));
        }
        HttpMessage m = new HttpMessage(text.replace("\n", "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        MatchReplaceRule.applyAll(List.of(rule), m, rule.appliesToRequest());
        return new String(m.raw(), StandardCharsets.ISO_8859_1).replace("\r\n", "\n");
    }

    private static boolean isWebSocket(String type) {
        return MatchReplaceRule.WS_BOTH.equals(type) || MatchReplaceRule.WS_TO_SERVER.equals(type) || MatchReplaceRule.WS_TO_CLIENT.equals(type);
    }

    private static String note(MatchReplaceRule rule, String text, boolean changed) {
        StringBuilder n = new StringBuilder();
        boolean addsHeader = rule.isHeaderRule() && !isWebSocket(rule.type) && (rule.match == null || rule.match.isBlank());
        if (!isWebSocket(rule.type)) {
            boolean sampleIsResponse = text.startsWith("HTTP/");
            if (rule.appliesToRequest() && sampleIsResponse) n.append("This rule works on requests, and the sample looks like a response. ");
            if (!rule.appliesToRequest() && !sampleIsResponse) n.append("This rule works on responses, and the sample looks like a request. ");
        }
        if (!rule.literal && rule.match != null && !rule.match.isBlank()) {
            try { Pattern.compile(rule.match); }
            catch (PatternSyntaxException bad) {
                n.append("The match is not a valid regular expression (").append(bad.getDescription())
                        .append("), so it is used as plain text, as the proxy does. ");
            }
        }
        if (changed) return n.append("Changed.").toString().strip();
        if (rule.match == null || rule.match.isBlank()) {
            if (!addsHeader) n.append("No change: the Match is empty, and only a header rule with an empty Match does anything (it adds the header).");
            else n.append("No change: the Replace is empty, so no header is added.");
        } else {
            n.append("No change: the rule did not match this sample.");
        }
        return n.toString().strip();
    }
}
