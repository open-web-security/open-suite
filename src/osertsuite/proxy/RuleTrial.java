package osertsuite.proxy;

import osertsuite.core.HttpMessage;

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

    /** The trial that last timed out, still spinning: a pattern cannot be stopped from outside, so no second is started on top of it. */
    private static volatile Future<?> stuck;

    /** Wait, up to {@code millis}, for a trial that was given up on to finish by itself; true when none is running. */
    static boolean awaitIdle(long millis) {
        long end = System.currentTimeMillis() + millis;
        Future<?> f = stuck;
        while (f != null && !f.isDone() && System.currentTimeMillis() < end) {
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return f == null || f.isDone();
    }

    /** Run {@code rule} on {@code sample}. Never throws; a sample or rule that is missing changes nothing. */
    public static Outcome run(MatchReplaceRule rule, String sample) {
        boolean ws = rule != null && isWebSocket(rule.type);
        // A WebSocket message is kept as typed; an HTTP message is shown with plain line ends and given a message's on the way through.
        String text = sample == null ? "" : ws ? sample : sample.replace("\r\n", "\n").replace('\r', '\n');
        if (rule == null || text.isEmpty()) return new Outcome(text, false, "Nothing to try: " + (rule == null ? "there is no rule." : "the sample is empty."));
        // A message's head ends in a blank line; a sample typed without one is given it, as every real message has it.
        if (!ws && !text.contains("\n\n")) text = text.stripTrailing() + "\n\n";
        if (!ws) {
            boolean sampleIsResponse = text.regionMatches(true, 0, "HTTP/", 0, 5);
            if (rule.appliesToRequest() && sampleIsResponse)
                return new Outcome(text, false, "No change: this rule works on requests, and the sample looks like a response. The proxy would not apply it.");
            if (!rule.appliesToRequest() && !sampleIsResponse)
                return new Outcome(text, false, "No change: this rule works on responses, and the sample looks like a request. The proxy would not apply it.");
        }
        Future<?> busy = stuck;
        if (busy != null && !busy.isDone())
            return new Outcome(text, false, "An earlier trial is still running: its pattern backtracks without end. Change the Match, then try again in a moment.");
        MatchReplaceRule copy = new MatchReplaceRule(true, rule.type, rule.match, rule.replace, rule.comment);
        copy.literal = rule.literal;
        copy.name = rule.name;
        final String given = text;
        Future<String> work = POOL.submit(() -> apply(copy, given));
        String out;
        try { out = work.get(timeoutMillis, TimeUnit.MILLISECONDS); }
        catch (TimeoutException slow) {
            work.cancel(true);
            stuck = work;
            return new Outcome(text, false, "The rule took too long on this sample and was given up on: its pattern may backtrack without end.");
        }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return new Outcome(text, false, "Interrupted."); }
        catch (ExecutionException e) { return new Outcome(text, false, "The rule could not be tried: " + e.getCause()); }
        boolean changed = !out.equals(text);
        return new Outcome(out, changed, note(rule, text, changed));
    }

    /** The rule run by the proxy's own code. A message's bytes are text of one byte to a character there, as the proxy reads them. */
    private static String apply(MatchReplaceRule rule, String text) {
        if (isWebSocket(rule.type)) {
            return MatchReplaceRule.applyAllWs(List.of(rule), text, !MatchReplaceRule.WS_TO_CLIENT.equals(rule.type));
        }
        int split = text.indexOf("\n\n");   // only the head has line ends turned into a message's; a body is as typed
        String raw = text.substring(0, split).replace("\n", "\r\n") + "\r\n\r\n" + text.substring(split + 2);
        HttpMessage m = new HttpMessage(raw.getBytes(StandardCharsets.UTF_8));
        MatchReplaceRule.applyAll(List.of(rule), m, rule.appliesToRequest());
        String out = new String(m.raw(), StandardCharsets.UTF_8);
        int end = out.indexOf("\r\n\r\n");
        return end < 0 ? out : out.substring(0, end).replace("\r\n", "\n") + "\n\n" + out.substring(end + 4);
    }

    private static boolean isWebSocket(String type) {
        return MatchReplaceRule.WS_BOTH.equals(type) || MatchReplaceRule.WS_TO_SERVER.equals(type) || MatchReplaceRule.WS_TO_CLIENT.equals(type);
    }

    private static String note(MatchReplaceRule rule, String text, boolean changed) {
        StringBuilder n = new StringBuilder();
        boolean ws = isWebSocket(rule.type);
        boolean addsHeader = rule.isHeaderRule() && !ws && (rule.match == null || rule.match.isBlank());
        if (!rule.literal && rule.match != null && !rule.match.isBlank()) {
            try { Pattern.compile(rule.match); }
            catch (PatternSyntaxException bad) {
                n.append("The match is not a valid regular expression (").append(bad.getDescription())
                        .append("), so it is used as plain text, as the proxy does. ");
            }
        }
        if (!ws && rule.match != null && rule.match.chars().anyMatch(c -> c > 0x7F))
            n.append("The proxy reads a message one byte to a character, so a Match with letters outside ASCII is compared with their UTF-8 bytes. ");
        if (changed) {
            if (!ws && !rule.isHeaderRule() && text.toLowerCase(java.util.Locale.ROOT).contains("\ncontent-length:"))
                n.append("Content-Length is not changed by the rule itself. ");
            return n.append("Changed.").toString().strip();
        }
        if (rule.match == null || rule.match.isBlank()) {
            if (addsHeader) n.append("No change: the Replace is empty, so no header is added.");
            else if (ws) n.append("No change: the Match is empty.");
            else n.append("No change: the Match is empty, and only a header rule with an empty Match does anything (it adds the header).");
        } else {
            n.append("No change: the rule did not match this sample.");
        }
        return n.toString().strip();
    }
}
