package opensuite.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A tiny immutable JSON value. Supports objects, arrays, strings (with
 * escapes), numbers, booleans and null. Parsed by {@link #parse}; written with {@link Json}.
 */
public final class JsonValue {

    public enum Kind { OBJECT, ARRAY, STRING, NUMBER, BOOLEAN, NULL }

    private final Kind kind;
    private final Object value; // Map<String,JsonValue> | List<JsonValue> | String | Double | Boolean | null
    private final String raw;   // the exact source substring this value spans

    private JsonValue(Kind kind, Object value, String raw) {
        this.kind = kind;
        this.value = value;
        this.raw = raw;
    }

    /** Parses a complete JSON document from {@code text}. */
    public static JsonValue parse(String text) {
        return parse(text, false);
    }

    /** Reject duplicate keys and trailing data when editing an existing document. */
    public static JsonValue parse(String text, boolean rejectAmbiguous) {
        Parser p = new Parser(text);
        p.rejectAmbiguous = rejectAmbiguous;
        p.skipWs();
        JsonValue v = p.parseValue();
        p.skipWs();
        if (rejectAmbiguous && p.i != text.length()) throw new IllegalArgumentException("Trailing JSON data");
        return v;
    }

    public Kind kind() {
        return kind;
    }

    public boolean isObject() {
        return kind == Kind.OBJECT;
    }

    public boolean isArray() {
        return kind == Kind.ARRAY;
    }

    public boolean isString() {
        return kind == Kind.STRING;
    }

    public boolean isNumber() {
        return kind == Kind.NUMBER;
    }

    public boolean isBoolean() {
        return kind == Kind.BOOLEAN;
    }

    public boolean isNull() {
        return kind == Kind.NULL;
    }

    /** Returns the child value for {@code key}, or {@code null} if absent / not an object. */
    @SuppressWarnings("unchecked")
    public JsonValue get(String key) {
        if (kind != Kind.OBJECT) {
            return null;
        }
        return ((Map<String, JsonValue>) value).get(key);
    }

    /** The keys of this object, or an empty set when it is not an object. */
    @SuppressWarnings("unchecked")
    public java.util.Set<String> keys() {
        if (kind != Kind.OBJECT) return java.util.Collections.emptySet();
        return ((Map<String, JsonValue>) value).keySet();
    }

    /** Returns the element at {@code index}, or {@code null} if out of range / not an array. */
    @SuppressWarnings("unchecked")
    public JsonValue at(int index) {
        if (kind != Kind.ARRAY) {
            return null;
        }
        List<JsonValue> list = (List<JsonValue>) value;
        if (index < 0 || index >= list.size()) {
            return null;
        }
        return list.get(index);
    }

    /** Returns the array elements (empty list if this is not an array). */
    @SuppressWarnings("unchecked")
    public List<JsonValue> asArray() {
        if (kind != Kind.ARRAY) {
            return List.of();
        }
        return (List<JsonValue>) value;
    }

    /** Returns the string value (for STRING), or the raw text for other kinds. */
    public String asString() {
        if (kind == Kind.STRING) {
            return (String) value;
        }
        if (kind == Kind.NULL) {
            return null;
        }
        return raw;
    }

    /** Returns an int value (truncated for numbers; 0 otherwise). */
    public int asInt() {
        if (kind == Kind.NUMBER) {
            return (int) (double) (Double) value;
        }
        if (kind == Kind.STRING) {
            try {
                return (int) Double.parseDouble((String) value);
            } catch (NumberFormatException ignore) {
                return 0;
            }
        }
        return 0;
    }

    /** Returns a long value (truncated for numbers; 0 otherwise). */
    public long asLong() {
        if (kind == Kind.NUMBER) {
            return (long) (double) (Double) value;
        }
        return 0L;
    }

    /** Returns a double value (0.0 if not a number). */
    public double asDouble() {
        if (kind == Kind.NUMBER) {
            return (Double) value;
        }
        return 0.0;
    }

    /** Returns the boolean value (false unless this is a true boolean). */
    public boolean asBoolean() {
        return kind == Kind.BOOLEAN && (Boolean) value;
    }

    /** The exact source substring this value was parsed from. */
    public String raw() {
        return raw;
    }

    @Override
    public String toString() {
        return raw;
    }

    // --- recursive-descent parser ---

    private static final class Parser {
        /**
         * Each object or array is one more level of recursion. The text is not always the
         * browser's: a request body being converted in the message editor, an API definition
         * fetched from a server and an OAST server's answer are parsed here too, and a few
         * hundred kilobytes of brackets would otherwise overflow the stack, which no caller
         * catches. Deeper than this is refused as malformed, the way its callers expect.
         */
        private static final int MAX_DEPTH = 512;

        private final String s;
        private int i;
        private int depth;
        private boolean rejectAmbiguous;

        Parser(String s) {
            this.s = s;
        }

        void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    i++;
                } else {
                    break;
                }
            }
        }

        JsonValue parseValue() {
            skipWs();
            if (i >= s.length()) {
                throw new RuntimeException("unexpected end of JSON");
            }
            char c = s.charAt(i);
            if (c == '{' || c == '[') {
                if (++depth > MAX_DEPTH) throw new RuntimeException("JSON nested deeper than " + MAX_DEPTH + " at " + i);
                JsonValue v = c == '{' ? parseObject() : parseArray();
                depth--;
                return v;
            }
            return switch (c) {
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        JsonValue parseObject() {
            int start = i;
            expect('{');
            Map<String, JsonValue> map = new java.util.LinkedHashMap<>();
            skipWs();
            if (peek() == '}') {
                i++;
                return new JsonValue(Kind.OBJECT, map, s.substring(start, i));
            }
            while (true) {
                skipWs();
                JsonValue key = parseString();
                skipWs();
                expect(':');
                JsonValue val = parseValue();
                if (map.put(key.asString(), val) != null && rejectAmbiguous)
                    throw new IllegalArgumentException("Duplicate JSON key");
                skipWs();
                char n = next();
                if (n == ',') {
                    continue;
                }
                if (n == '}') {
                    break;
                }
                throw new RuntimeException("expected ',' or '}' at " + (i - 1));
            }
            return new JsonValue(Kind.OBJECT, map, s.substring(start, i));
        }

        JsonValue parseArray() {
            int start = i;
            expect('[');
            List<JsonValue> list = new ArrayList<>();
            skipWs();
            if (peek() == ']') {
                i++;
                return new JsonValue(Kind.ARRAY, list, s.substring(start, i));
            }
            while (true) {
                JsonValue val = parseValue();
                list.add(val);
                skipWs();
                char n = next();
                if (n == ',') {
                    continue;
                }
                if (n == ']') {
                    break;
                }
                throw new RuntimeException("expected ',' or ']' at " + (i - 1));
            }
            return new JsonValue(Kind.ARRAY, list, s.substring(start, i));
        }

        JsonValue parseString() {
            int start = i;
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (i >= s.length()) {
                    throw new RuntimeException("unterminated string");
                }
                char c = s.charAt(i++);
                if (c == '"') {
                    break;
                }
                if (c == '\\') {
                    if (i >= s.length()) {
                        throw new RuntimeException("bad escape");
                    }
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (i + 4 > s.length()) {
                                throw new RuntimeException("bad unicode escape");
                            }
                            String hex = s.substring(i, i + 4);
                            i += 4;
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException nfe) {
                                // A unicode escape that is not hex is a
                                // parse error like any other, not a crash.
                                throw new RuntimeException("bad unicode escape: " + hex);
                            }
                        }
                        default -> throw new RuntimeException("bad escape char: " + e);
                    }
                } else {
                    sb.append(c);
                }
            }
            return new JsonValue(Kind.STRING, sb.toString(), s.substring(start, i));
        }

        JsonValue parseBoolean() {
            int start = i;
            if (s.startsWith("true", i)) {
                i += 4;
                return new JsonValue(Kind.BOOLEAN, Boolean.TRUE, s.substring(start, i));
            }
            if (s.startsWith("false", i)) {
                i += 5;
                return new JsonValue(Kind.BOOLEAN, Boolean.FALSE, s.substring(start, i));
            }
            throw new RuntimeException("invalid boolean at " + i);
        }

        JsonValue parseNull() {
            int start = i;
            if (s.startsWith("null", i)) {
                i += 4;
                return new JsonValue(Kind.NULL, null, s.substring(start, i));
            }
            throw new RuntimeException("invalid null at " + i);
        }

        JsonValue parseNumber() {
            int start = i;
            if (peek() == '-') {
                i++;
            }
            while (i < s.length()) {
                char c = s.charAt(i);
                if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E'
                        || c == '+' || c == '-') {
                    i++;
                } else {
                    break;
                }
            }
            String num = s.substring(start, i);
            if (num.isEmpty()) {
                throw new RuntimeException("invalid number at " + start);
            }
            try {
                return new JsonValue(Kind.NUMBER, Double.parseDouble(num), num);
            } catch (NumberFormatException nfe) {
                // A number-shaped run the JVM rejects (an exponent cut
                // short, a bare sign) is a parse error like any other.
                throw new RuntimeException("invalid number at " + start + ": " + num);
            }
        }

        char peek() {
            skipWs();
            if (i >= s.length()) {
                throw new RuntimeException("unexpected end of JSON");
            }
            return s.charAt(i);
        }

        char next() {
            if (i >= s.length()) {
                throw new RuntimeException("unexpected end of JSON");
            }
            return s.charAt(i++);
        }

        void expect(char c) {
            skipWs();
            if (i >= s.length() || s.charAt(i) != c) {
                throw new RuntimeException("expected '" + c + "' at " + i);
            }
            i++;
        }
    }
}
