package osertsuite.core;

/** Writing JSON text; reading it is {@link JsonValue}. */
public final class Json {

    private Json() {}

    /** Escapes a string for inclusion in a JSON string literal (without surrounding quotes). */
    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /** {@code s} as a JSON string literal, quotes included; null is the empty string. */
    public static String quote(String s) {
        return "\"" + escape(s) + "\"";
    }
}
