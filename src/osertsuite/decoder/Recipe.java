package osertsuite.decoder;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A named list of the operations of a Decoder chain, to run again on other data. A recipe has a one-line text form, so that it can
 * be copied into a message and pasted back: {@code osertsuite-recipe/1 name kind:Operation kind:Operation?setting=value&...}, every
 * name and value written with percent escapes so that nothing in it can end a field or a line.
 */
record Recipe(String name, List<Step> steps) {

    /** One operation: its kind ({@link Transforms#DECODE}, ENCODE, HASH or CRYPTO), its name, and for a crypto operation its settings. */
    record Step(String kind, String name, Map<String, String> values) {}

    static final String HEADER = "osertsuite-recipe/1";
    static final int MOST_STEPS = 50;
    static final int MOST_NAME = 80;
    static final int MOST_TEXT = 64_000;
    static final int MOST_SETTINGS = 16;
    static final int MOST_VALUE = 4096;
    private static final Set<String> KINDS = Set.of(Transforms.DECODE, Transforms.ENCODE, Transforms.HASH, Transforms.CRYPTO);
    /** The one setting of a crypto operation that is a secret, and is not kept with a saved recipe. */
    private static final String KEY = "key";

    /** The recipe as one line of text. */
    String text() {
        StringBuilder out = new StringBuilder(HEADER).append(' ').append(escape(name));
        for (Step s : steps) {
            out.append(' ').append(s.kind()).append(':').append(escape(s.name()));
            char sep = '?';
            for (Map.Entry<String, String> e : s.values().entrySet()) {
                out.append(sep).append(escape(e.getKey())).append('=').append(escape(e.getValue()));
                sep = '&';
            }
        }
        return out.toString();
    }

    /** The recipe a line of text says, or a {@link Transforms.Failure} worded for the person who pasted it. */
    static Recipe parse(String text) throws Transforms.Failure {
        if (text != null && text.length() > MOST_TEXT) throw new Transforms.Failure("the recipe is longer than " + MOST_TEXT + " characters");
        String one = text == null ? "" : text.strip();
        if (one.matches("(?s).*[\\r\\n\\t].*")) throw new Transforms.Failure("a recipe is one line of text");
        String[] parts = one.split(" ", -1);
        if (parts.length < 1 || !HEADER.equals(parts[0])) throw new Transforms.Failure("this is not a recipe (it should start with " + HEADER + ")");
        if (parts.length < 2 || parts[1].isEmpty()) throw new Transforms.Failure("the recipe has no name");
        if (parts.length < 3) throw new Transforms.Failure("the recipe has no steps");
        if (parts.length - 2 > MOST_STEPS) throw new Transforms.Failure("the recipe has more than " + MOST_STEPS + " steps");
        String name = unescape(parts[1]);
        if (name.isBlank()) throw new Transforms.Failure("the recipe has no name");
        if (name.length() > MOST_NAME) throw new Transforms.Failure("the recipe's name is longer than " + MOST_NAME + " characters");
        List<Step> steps = new ArrayList<>();
        for (int i = 2; i < parts.length; i++) steps.add(step(parts[i]));
        return new Recipe(name, List.copyOf(steps));
    }

    private static Step step(String token) throws Transforms.Failure {
        int colon = token.indexOf(':');
        String kind = colon < 0 ? token : token.substring(0, colon);
        if (!KINDS.contains(kind)) throw new Transforms.Failure("a step of the recipe has no known kind: " + shown(token));
        String rest = colon < 0 ? "" : token.substring(colon + 1);
        int q = rest.indexOf('?');
        String name = unescape(q < 0 ? rest : rest.substring(0, q));
        if (name.isEmpty()) throw new Transforms.Failure("a step of the recipe has no operation: " + shown(token));
        Map<String, String> values = new LinkedHashMap<>();
        if (q >= 0) {
            for (String pair : rest.substring(q + 1).split("&", -1)) {
                int eq = pair.indexOf('=');
                if (eq <= 0) throw new Transforms.Failure("a setting of the recipe is not written key=value: " + shown(pair));
                String k = unescape(pair.substring(0, eq)), v = unescape(pair.substring(eq + 1));
                if (values.size() >= MOST_SETTINGS) throw new Transforms.Failure("a step of the recipe has more than " + MOST_SETTINGS + " settings");
                if (v.length() > MOST_VALUE) throw new Transforms.Failure("a setting of the recipe is longer than " + MOST_VALUE + " characters");
                if (values.put(k, v) != null) throw new Transforms.Failure("the recipe gives the setting " + shown(k) + " twice");
            }
        }
        return new Step(kind, name, values);
    }

    /** This recipe without the key of any crypto step, which is what is kept when a recipe is saved. */
    Recipe withoutKeys() {
        List<Step> out = new ArrayList<>();
        for (Step s : steps) {
            Map<String, String> v = new LinkedHashMap<>(s.values());
            v.remove(KEY);
            out.add(new Step(s.kind(), s.name(), v));
        }
        return new Recipe(name, List.copyOf(out));
    }

    /** Whether this is a crypto step whose operation has a key and the step has none, so that the key must be asked for. */
    static boolean needsKey(Step s) {
        if (!Transforms.CRYPTO.equals(s.kind())) return false;
        CryptoOp op = CryptoOps.find(s.name());
        if (op == null || op.settings().stream().noneMatch(x -> x.id().equals(KEY))) return false;
        String v = s.values().get(KEY);
        return v == null || v.isEmpty();
    }

    private static String shown(String s) { return s.length() > 40 ? s.substring(0, 40) + "..." : s; }

    private static String escape(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }

    private static String unescape(String s) throws Transforms.Failure {
        try { return URLDecoder.decode(s, StandardCharsets.UTF_8); }
        catch (IllegalArgumentException e) { throw new Transforms.Failure("the recipe has a broken escape in " + shown(s)); }
    }
}
