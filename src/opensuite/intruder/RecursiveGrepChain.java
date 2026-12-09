package opensuite.intruder;

import opensuite.core.HttpMessage;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The payloads of a Recursive grep: the first one is given, and each next one
 * is taken out of the answer to the one before, by the rule the user set. The
 * chain ends when nothing is found there, or the payload is the one just sent.
 * No Swing: the panel only builds the {@link Settings}.
 */
final class RecursiveGrepChain implements PayloadChain {

    static final int DEFAULT_LIMIT = 100;

    /** What the user set. With a regular expression the first group is taken; otherwise the text between start after and end at. */
    record Settings(String initial, String startAfter, String endAt, String regex, int maxRequests,
                    boolean stopOnDuplicate, boolean excludeHeaders) {

        int limit() { return maxRequests <= 0 ? DEFAULT_LIMIT : Math.min(maxRequests, AttackEngine.MAX_REQUESTS); }

        /** What to put right before the attack starts, or null when the settings can be run. */
        String problem() {
            if (initial.isEmpty()) return "Recursive grep: enter the initial payload.";
            if (regex.isEmpty() && startAfter.isEmpty() && endAt.isEmpty())
                return "Recursive grep: say where the next payload is in a response (the text before it, or a regular expression).";
            try { if (!regex.isEmpty()) Pattern.compile(regex); }
            catch (java.util.regex.PatternSyntaxException e) { return "Recursive grep: the regular expression is not valid."; }
            return null;
        }
    }

    /** Why this kind of payload cannot be used with an attack type, or null. */
    static String refusal(AttackType type) {
        return type == AttackType.SNIPER || type == AttackType.BATTERING_RAM ? null
                : "Recursive grep needs a Sniper or Battering ram attack: the next payload depends on the previous response.";
    }

    private final Settings settings;
    private final ResponseGrep rule;
    private String current;

    RecursiveGrepChain(Settings s) {
        this.settings = s;
        this.rule = new ResponseGrep(null, List.of(new ResponseGrep.Extract("", s.startAfter(), s.endAt(), s.regex(),
                true, s.excludeHeaders(), 0)), null);
    }

    @Override public String first() {
        current = settings.initial().isEmpty() ? null : settings.initial();
        return current;
    }

    @Override public String next(HttpMessage answer) {
        String found = String.valueOf(rule.evaluate(answer, null)[0]);
        if (found.isEmpty() || settings.stopOnDuplicate() && found.equals(current)) return null;
        current = found;
        return found;
    }

    @Override public int limit() { return settings.limit(); }
}
