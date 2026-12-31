package osertsuite.comparer;

import osertsuite.core.HttpMessage;
import osertsuite.core.Param;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What differs between two requests or two responses, read as HTTP rather than as text: the method, the
 * path, the status, the headers, the cookies and the parameters. Order and spacing do not count; a part
 * that one has and the other has not does.
 */
final class SemanticDiff {
    private SemanticDiff() {}

    /** One part that differs; an empty side means the message does not have it. */
    record Row(String part, String name, String left, String right) {}

    /** The differences between the two, or null when they are not both requests or both responses. */
    static List<Row> compare(byte[] one, byte[] two) {
        HttpMessage a = new HttpMessage(one), b = new HttpMessage(two);
        if (a.startLine().isBlank() || b.startLine().isBlank() || a.isRequest() != b.isRequest()) return null;
        List<Row> rows = new ArrayList<>();
        if (a.isRequest()) {
            same(rows, "Method", "", a.method(), b.method());
            same(rows, "Path", "", a.path(), b.path());
            diff(rows, null, params(a), params(b));
        } else {
            same(rows, "Status", "", a.startLine().replaceFirst("^\\S+\\s+", ""), b.startLine().replaceFirst("^\\S+\\s+", ""));
        }
        diff(rows, "Header", headerMap(a), headerMap(b));
        if (!java.util.Arrays.equals(a.body(), b.body())) {
            // Parameters said what they could; the body itself differs, so say by how much.
            rows.add(new Row("Body", "", a.body().length + " bytes", b.body().length + " bytes"));
        }
        return rows;
    }

    private static void same(List<Row> rows, String part, String name, String left, String right) {
        if (!left.equals(right)) rows.add(new Row(part, name, left, right));
    }

    /** The parameters, cookies included, by kind and name; one that occurs more than once shows all its values. */
    private static Map<String, String> params(HttpMessage m) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Param p : m.parameters()) out.merge(p.typeLabel() + "\0" + p.name(), p.value(), (x, y) -> x + ", " + y);
        return out;
    }

    /** The headers by lowercase name (a cookie header is read as cookies, and Set-Cookie by the cookie's name). */
    private static Map<String, String> headerMap(HttpMessage m) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : m.headerLines()) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).strip(), value = line.substring(colon + 1).strip();
            if (name.equalsIgnoreCase("Cookie")) continue;   // the cookies are among the parameters
            if (name.equalsIgnoreCase("Set-Cookie")) {
                int eq = value.indexOf('=');
                out.put("Set-Cookie\0" + (eq < 0 ? value : value.substring(0, eq).strip()), eq < 0 ? "" : value.substring(eq + 1).strip());
            } else {
                out.merge(name.toLowerCase(Locale.ROOT), value, (x, y) -> x + ", " + y);
            }
        }
        return out;
    }

    /**
     * A row for each key whose value differs or that only one side has. A key is "kind\0name" (a parameter or
     * a cookie that is set), or a header's lowercase name, which is shown capitalised.
     */
    private static void diff(List<Row> rows, String part, Map<String, String> left, Map<String, String> right) {
        List<String> keys = new ArrayList<>(left.keySet());
        for (String k : right.keySet()) if (!left.containsKey(k)) keys.add(k);
        for (String k : keys) {
            String l = left.getOrDefault(k, ""), r = right.getOrDefault(k, "");
            if (l.equals(r) && left.containsKey(k) == right.containsKey(k)) continue;
            String[] kn = k.split("\0", 2);
            rows.add(kn.length == 2 ? new Row(kn[0], kn[1], l, r) : new Row(part, title(k), l, r));
        }
    }

    private static String title(String header) {
        StringBuilder out = new StringBuilder();
        for (String piece : header.split("-", -1)) {
            if (out.length() > 0) out.append('-');
            out.append(piece.isEmpty() ? piece : Character.toUpperCase(piece.charAt(0)) + piece.substring(1));
        }
        return out.toString();
    }
}
