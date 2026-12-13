package opensuite.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads the part of YAML that API definitions are written in and gives it back as JSON, so a definition in
 * either form goes through the one reader.
 *
 * <p>Supported: block mappings and sequences (a sequence may sit at the key's own indent), flow mappings and
 * sequences (over several lines too), plain, single-quoted and double-quoted scalars (a quoted or plain one
 * may continue on the next lines), the block scalars {@code |} and {@code >} with their chomping and
 * indentation marks, comments, and the document markers {@code ---} and {@code ...} (the first document is
 * read). Plain scalars follow the YAML 1.2 core schema: {@code null}, {@code true}, {@code false} and numbers
 * are those, anything else a string; keys are always strings.
 *
 * <p>Refused with a message that names the line, rather than guessed at: anchors, aliases, tags, merge keys,
 * complex keys, a tab in the indentation, a key given twice, and nesting deeper than {@value #MAX_DEPTH}.
 * An alias is refused above all for safety: a small document with aliases can expand to a huge one.
 */
public final class YamlToJson {
    private YamlToJson() {}

    static final int MAX_DEPTH = 64;

    /** What is wrong with a document, and where. */
    public static final class YamlException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        YamlException(int line, String message) { super("line " + line + ": " + message); }
    }

    /** A scalar that is not a string: null, true, false or a number, as the JSON that spells it. */
    private record Literal(String json) {}

    /** The document as JSON. Blank or comment-only text is an empty object. */
    public static String toJson(String yaml) {
        StringBuilder out = new StringBuilder();
        write(out, new Reader(yaml).document());
        return out.toString();
    }

    // ---- reading ----

    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

    private static final class Reader {
        private final String[] lines;
        private int at;

        Reader(String text) {
            String t = text.startsWith("\uFEFF") ? text.substring(1) : text;
            lines = t.split("\r\n|\r|\n", -1);
        }

        Object document() {
            // A leading "---" (which may carry the first content after it) opens the document.
            int first = nextContent(0);
            if (first < 0) return new LinkedHashMap<String, Object>();
            at = first;
            if (isMarker(lines[at], "---")) {
                String rest = lines[at].substring(3).strip();
                at++;
                if (!rest.isEmpty() && !rest.startsWith("#")) throw new YamlException(at, "content on the line of a document marker is not supported");
            }
            int c = nextContent(at);
            if (c < 0) return new LinkedHashMap<String, Object>();
            at = c;
            Object value = block(indent(lines[at]), 0);
            int rest = nextContent(at);
            if (rest >= 0 && !isMarker(lines[rest], "---") && !isMarker(lines[rest], "...")) {
                throw new YamlException(rest + 1, "unexpected text after the document");
            }
            return value;
        }

        // ---- lines ----

        private static boolean isMarker(String line, String marker) {
            return line.startsWith(marker) && (line.length() == 3 || line.charAt(3) == ' ' || line.charAt(3) == '\t');
        }

        private static int indent(String line) {
            int n = 0;
            while (n < line.length() && line.charAt(n) == ' ') n++;
            return n;
        }

        /** The index of the next line from {@code from} that holds something besides blanks and comments, or -1. */
        private int nextContent(int from) {
            for (int i = from; i < lines.length; i++) {
                String s = lines[i].strip();
                if (!s.isEmpty() && s.charAt(0) != '#') return i;
            }
            return -1;
        }

        private void checkIndent(int i) {
            String l = lines[i];
            for (int k = 0; k < l.length() && (l.charAt(k) == ' ' || l.charAt(k) == '\t'); k++) {
                if (l.charAt(k) == '\t') throw new YamlException(i + 1, "a tab in the indentation");
            }
        }

        // ---- blocks ----

        /** The node whose first line is {@code lines[at]}, indented {@code n}. */
        private Object block(int n, int depth) {
            if (depth > MAX_DEPTH) throw new YamlException(at + 1, "nesting deeper than " + MAX_DEPTH);
            checkIndent(at);
            String text = lines[at].substring(n);
            if (text.equals("-") || text.startsWith("- ")) return sequence(n, depth);
            if (keyEnd(text) >= 0) return mapping(n, depth);
            // A scalar or flow collection on its own.
            int line = at;
            at++;
            return value(stripComment(text).strip(), n - 1, line, depth);
        }

        private Object sequence(int n, int depth) {
            List<Object> items = new ArrayList<>();
            while (true) {
                int c = nextContent(at);
                if (c < 0) break;
                String line = lines[c];
                if (indent(line) != n || !(line.substring(n).equals("-") || line.substring(n).startsWith("- "))) break;
                at = c;
                checkIndent(at);
                String rest = line.substring(n + 1);
                int gap = indent(rest);
                String content = stripComment(rest.substring(gap)).strip();
                if (content.isEmpty()) {
                    at++;
                    items.add(nested(n, depth));
                } else if (content.startsWith("- ") || content.equals("-") || keyEnd(rest.substring(gap)) >= 0) {
                    // "- key: v" and "- - x": the rest of the line is the first line of a block indented to where it begins.
                    int inner = n + 1 + gap;
                    lines[at] = " ".repeat(inner) + rest.substring(gap);
                    items.add(block(inner, depth + 1));
                } else {
                    int ln = at;
                    at++;
                    items.add(value(content, n, ln, depth + 1));
                }
            }
            return items;
        }

        private Object mapping(int n, int depth) {
            Map<String, Object> map = new LinkedHashMap<>();
            while (true) {
                int c = nextContent(at);
                if (c < 0) break;
                String line = lines[c];
                if (isMarker(line, "---") || isMarker(line, "...")) break;
                int ind = indent(line);
                if (ind < n) break;
                if (ind > n) throw new YamlException(c + 1, "unexpected indentation");
                at = c;
                checkIndent(at);
                String text = line.substring(n);
                int end = keyEnd(text);
                if (end < 0) throw new YamlException(c + 1, "expected a key and a colon");
                String key = key(text.substring(0, end), c + 1);
                String rest = stripComment(text.substring(end + 1)).strip();
                if (text.substring(0, end).strip().equals("<<")) throw new YamlException(c + 1, "merge keys are not supported");
                int ln = at;
                at++;
                Object v = rest.isEmpty() ? nested(n, depth) : value(rest, n, ln, depth + 1);
                if (map.put(key, v) != null) throw new YamlException(ln + 1, "the key '" + key + "' is given twice");
            }
            return map;
        }

        /** What follows a line that ended in a key's colon or a dash: a block indented deeper, or nothing (null). */
        private Object nested(int parent, int depth) {
            int c = nextContent(at);
            if (c < 0) return literal("null");
            String l = lines[c];
            int ind = indent(l);
            boolean dash = l.substring(ind).equals("-") || l.substring(ind).startsWith("- ");
            if (ind > parent || (ind == parent && dash && !l.isEmpty() && parentIsKey(parent))) {
                at = c;
                return block(ind, depth + 1);
            }
            return literal("null");
        }

        /** A sequence may sit at its key's own indent; the dash of an enclosing sequence at the same indent is not a child. */
        private boolean parentIsKey(int parent) {
            int back = at - 1;
            while (back >= 0 && (lines[back].strip().isEmpty() || lines[back].strip().startsWith("#"))) back--;
            if (back < 0) return false;
            String prev = lines[back].substring(Math.min(parent, lines[back].length()));
            return !(prev.equals("-") || prev.startsWith("- "));
        }

        // ---- values on a line ----

        /** A value that starts on line {@code line} after {@code parent}'s key or dash. {@code at} is the line after it. */
        private Object value(String text, int parent, int line, int depth) {
            char c = text.charAt(0);
            if (c == '&' || c == '*') throw new YamlException(line + 1, "anchors and aliases are not supported");
            if (c == '!') throw new YamlException(line + 1, "tags are not supported");
            if (c == '|' || c == '>') return blockScalar(text, parent, line);
            if (c == '[' || c == '{') return flow(text, line);
            if (c == '"' || c == '\'') return quoted(text, line);
            if (c == '?' && (text.length() == 1 || text.charAt(1) == ' ')) throw new YamlException(line + 1, "complex keys are not supported");
            return plain(text, parent);
        }

        /** A plain scalar and the lines that continue it (more indented than its key or dash), folded with single spaces. */
        private Object plain(String first, int parent) {
            StringBuilder s = new StringBuilder(first);
            while (true) {
                int c = nextContent(at);
                if (c < 0 || indent(lines[c]) <= parent) break;
                String more = stripComment(lines[c].strip()).strip();
                if (more.isEmpty()) break;
                if (keyEnd(more) >= 0) throw new YamlException(c + 1, "unexpected indentation");
                s.append(' ').append(more);
                at = c + 1;
            }
            return scalar(s.toString());
        }

        private Object quoted(String first, int line) {
            Gathered g = gather(first, line);
            String v = unquote(g.text, 0, line, new int[1]);
            if (v == null) throw new YamlException(line + 1, "a quote that is never closed");
            if (!stripComment(g.rest).strip().isEmpty()) throw new YamlException(line + 1, "text after a quoted value");
            return v;
        }

        private Object blockScalar(String header, int parent, int line) {
            boolean literal = header.charAt(0) == '|';
            char chomp = 'c';   // clip
            int explicit = 0;
            for (int i = 1; i < header.length(); i++) {
                char ch = header.charAt(i);
                if (ch == '-' || ch == '+') chomp = ch;
                else if (ch >= '1' && ch <= '9') explicit = ch - '0';
                else if (ch == ' ' || ch == '#') break;
                else throw new YamlException(line + 1, "a bad block scalar header");
            }
            int base = explicit > 0 ? Math.max(parent, 0) + explicit : -1;
            List<String> body = new ArrayList<>();
            while (at < lines.length) {
                String l = lines[at];
                if (l.strip().isEmpty()) { body.add(""); at++; continue; }
                int ind = indent(l);
                if (base < 0) {
                    if (ind <= parent) break;
                    base = ind;
                }
                if (ind < base) break;
                body.add(l.substring(base));
                at++;
            }
            // Blank lines after the last text line belong to the chomping, not the text.
            int trailing = 0;
            while (!body.isEmpty() && body.get(body.size() - 1).isEmpty()) { body.remove(body.size() - 1); trailing++; }
            StringBuilder s = new StringBuilder();
            if (literal) {
                s.append(String.join("\n", body));
            } else {
                for (int i = 0; i < body.size(); i++) {
                    String l = body.get(i);
                    if (i > 0) {
                        String prev = body.get(i - 1);
                        boolean blank = l.isEmpty(), prevBlank = prev.isEmpty();
                        if (blank) s.append('\n');
                        else if (!prevBlank && !l.startsWith(" ") && !prev.startsWith(" ")) s.append(' ');
                        else if (!prevBlank) s.append('\n');
                    }
                    s.append(l);
                }
            }
            if (!body.isEmpty()) {
                if (chomp == 'c') s.append('\n');
                else if (chomp == '+') s.append("\n".repeat(1 + trailing));
            }
            return s.toString();
        }

        // ---- flow collections ----

        /** A flow collection that starts on line {@code line} and may run over more, until its brackets close. */
        private Object flow(String first, int line) {
            Gathered g = gather(first, line);
            int[] pos = {0};
            Object v;
            try { v = new Flow(g.text, line).value(pos, 0); }
            catch (Flow.Unfinished incomplete) { throw new YamlException(line + 1, "a flow collection that is not complete"); }
            if (!stripComment(g.rest).strip().isEmpty()) throw new YamlException(line + 1, "text after a flow collection");
            return v;
        }

        /** What was read of a flow collection or quoted scalar: its text, and what follows it on the line it ended on. */
        private record Gathered(String text, String rest) {}

        /**
         * The text of the flow collection or quoted scalar that begins {@code first}, taking lines as it needs them until its
         * brackets or quote close. One pass over the text, so a long unclosed one costs its length and no more. Comments are
         * dropped, a line break inside a quoted scalar is folded as YAML folds it (to a space, a blank line to a line feed, an
         * escaped one to nothing), and a line break inside a flow collection is a space.
         */
        private Gathered gather(String first, int line) {
            boolean flow = first.charAt(0) == '[' || first.charAt(0) == '{';
            StringBuilder out = new StringBuilder();
            String cur = first;
            int depth = 0, blank = 0;
            char quote = 0;
            boolean escaped = false, atStart = true, joinTight = false;
            while (true) {
                int i = 0;
                if (!flow && quote == 0) { quote = cur.charAt(0); out.append(quote); i = 1; }
                for (; i < cur.length(); i++) {
                    char c = cur.charAt(i);
                    if (quote != 0) {
                        out.append(c);
                        if (quote == '"' && escaped) { escaped = false; continue; }
                        if (quote == '"' && c == '\\') { escaped = true; continue; }
                        if (c != quote) continue;
                        if (quote == '\'' && i + 1 < cur.length() && cur.charAt(i + 1) == '\'') { out.append('\''); i++; continue; }
                        quote = 0;
                        if (!flow) return new Gathered(out.toString(), cur.substring(i + 1));
                        atStart = false;
                        continue;
                    }
                    if (c == '#' && (i == 0 || cur.charAt(i - 1) == ' ' || cur.charAt(i - 1) == '\t')) break;
                    if (c == ' ' || c == '\t') { out.append(c); continue; }
                    if ((c == '"' || c == '\'') && atStart) { quote = c; out.append(c); continue; }
                    out.append(c);
                    atStart = c == '[' || c == '{' || c == ',' || c == ':';
                    if (c == '[' || c == '{') depth++;
                    else if ((c == ']' || c == '}') && --depth == 0) return new Gathered(out.toString(), cur.substring(i + 1));
                }
                // The line ended with the text still open: take the next one.
                if (quote != 0 && escaped) { out.setLength(out.length() - 1); escaped = false; joinTight = true; }
                String next;
                while (true) {
                    if (at >= lines.length) throw new YamlException(line + 1, flow ? "a bracket that is never closed" : "a quote that is never closed");
                    next = lines[at++].strip();
                    if (quote != 0 && next.isEmpty()) { blank++; continue; }
                    break;
                }
                if (quote != 0) {
                    if (blank > 0) out.append("\n".repeat(blank));
                    else if (!joinTight) out.append(' ');
                } else out.append(' ');
                blank = 0;
                joinTight = false;
                cur = next;
            }
        }

        // ---- scalars and keys ----

        /** A plain scalar's meaning under the YAML 1.2 core schema. */
        private static Object scalar(String t) {
            return switch (t) {
                case "null", "Null", "NULL", "~" -> literal("null");
                case "true", "True", "TRUE" -> literal("true");
                case "false", "False", "FALSE" -> literal("false");
                default -> NUMBER.matcher(t).matches() ? literal(t) : t;
            };
        }

        /** The index of the colon that ends the key at the start of {@code text}, or -1 when it does not begin with a key. */
        private static int keyEnd(String text) {
            if (text.isEmpty()) return -1;
            char c = text.charAt(0);
            if (c == '"' || c == '\'') {
                int i = 1;
                while (i < text.length()) {
                    char ch = text.charAt(i);
                    if (c == '"' && ch == '\\') { i += 2; continue; }
                    if (ch == c) {
                        if (c == '\'' && i + 1 < text.length() && text.charAt(i + 1) == '\'') { i += 2; continue; }
                        break;
                    }
                    i++;
                }
                int after = i + 1;
                while (after < text.length() && text.charAt(after) == ' ') after++;
                return after < text.length() && text.charAt(after) == ':' && (after + 1 == text.length() || text.charAt(after + 1) == ' ') ? after : -1;
            }
            if (c == '[' || c == '{' || c == '|' || c == '>' || c == '&' || c == '*' || c == '!' || c == '#') return -1;
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch == ' ' && i + 1 < text.length() && text.charAt(i + 1) == '#') return -1;
                if (ch == ':' && (i + 1 == text.length() || text.charAt(i + 1) == ' ')) return i;
            }
            return -1;
        }

        private String key(String raw, int line) {
            String k = raw.strip();
            if (k.isEmpty()) throw new YamlException(line, "an empty key");
            if (k.charAt(0) == '"' || k.charAt(0) == '\'') {
                String v = unquote(k, 0, line - 1, new int[1]);
                if (v == null) throw new YamlException(line, "a quote that is never closed");
                return v;
            }
            return k;
        }

        /** The text without a comment at its end: a # after a space, outside quotes. A quote opens a string only where a value starts. */
        static String stripComment(String s) {
            char quote = 0;
            boolean atStart = true;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (quote == '"' && c == '\\') i++;
                    else if (c == quote) { quote = 0; atStart = false; }
                } else if ((c == '"' || c == '\'') && atStart) {
                    quote = c;
                } else if (c == '#' && (i == 0 || s.charAt(i - 1) == ' ' || s.charAt(i - 1) == '\t')) {
                    return s.substring(0, i);
                } else if (c != ' ' && c != '\t') {
                    atStart = c == '[' || c == '{' || c == ',' || c == ':';
                }
            }
            return s;
        }
    }

    /** The string the quoted scalar that starts at {@code from} in {@code t} spells, or null when its closing quote is not there; {@code end[0]} is the index after it. */
    private static String unquote(String t, int from, int line, int[] end) {
        char q = t.charAt(from);
        StringBuilder out = new StringBuilder();
    for (int i = from + 1; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (q == '\'') {
                if (ch == '\'') {
                    if (i + 1 < t.length() && t.charAt(i + 1) == '\'') { out.append('\''); i++; continue; }
                    end[0] = i + 1;
                    return out.toString();
                }
                out.append(ch);
            } else {
                if (ch == '"') { end[0] = i + 1; return out.toString(); }
                if (ch != '\\') { out.append(ch); continue; }
                if (++i >= t.length()) return null;
                char e = t.charAt(i);
                switch (e) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case '0' -> out.append('\0');
                    case '/' -> out.append('/');
                    case ' ' -> out.append(' ');
                    case '"', '\\' -> out.append(e);
                    case 'x', 'u', 'U' -> {
                        int len = e == 'x' ? 2 : e == 'u' ? 4 : 8;
                        if (i + len >= t.length()) return null;   // the digits are not all here yet
                        try { out.appendCodePoint(Integer.parseInt(t.substring(i + 1, i + 1 + len), 16)); }
                        catch (RuntimeException bad) { throw new YamlException(line + 1, "a bad escape in a quoted value"); }
                        i += len;
                    }
                    default -> throw new YamlException(line + 1, "the escape \\" + e + " is not supported");
                }
            }
        }
        return null;
    }

    private static Literal literal(String json) { return new Literal(json); }

    /** A flow collection read from one string, which may end before its brackets do. */
    private static final class Flow {
        /** The text ended inside a collection or a quote: more lines are needed. */
        static final class Unfinished extends RuntimeException {
            private static final long serialVersionUID = 1L;
            Unfinished() { super(null, null, false, false); }
        }

        private final String t;
        private final int line;

        Flow(String t, int line) { this.t = t; this.line = line; }

        Object value(int[] p, int depth) {
            if (depth > MAX_DEPTH) throw new YamlException(line + 1, "nesting deeper than " + MAX_DEPTH);
            skip(p);
            if (p[0] >= t.length()) throw new Unfinished();
            char c = t.charAt(p[0]);
            if (c == '[') return sequence(p, depth);
            if (c == '{') return mapping(p, depth);
            if (c == '"' || c == '\'') return quoted(p);
            if (c == '&' || c == '*') throw new YamlException(line + 1, "anchors and aliases are not supported");
            if (c == '!') throw new YamlException(line + 1, "tags are not supported");
            int start = p[0];
            while (p[0] < t.length() && ",]}".indexOf(t.charAt(p[0])) < 0
                    && !(t.charAt(p[0]) == ':' && (p[0] + 1 >= t.length() || " ,]}".indexOf(t.charAt(p[0] + 1)) >= 0))) p[0]++;
            String plain = t.substring(start, p[0]).strip();
            if (plain.isEmpty()) throw new YamlException(line + 1, "an empty entry in a flow collection");
            return Reader.scalar(plain);
        }

        private Object sequence(int[] p, int depth) {
            List<Object> items = new ArrayList<>();
            p[0]++;
            while (true) {
                skip(p);
                if (p[0] >= t.length()) throw new Unfinished();
                if (t.charAt(p[0]) == ']') { p[0]++; return items; }
                items.add(value(p, depth + 1));
                skip(p);
                if (p[0] >= t.length()) throw new Unfinished();
                if (t.charAt(p[0]) == ',') p[0]++;
                else if (t.charAt(p[0]) != ']') throw new YamlException(line + 1, "expected a comma or a closing bracket");
            }
        }

        private Object mapping(int[] p, int depth) {
            Map<String, Object> map = new LinkedHashMap<>();
            p[0]++;
            while (true) {
                skip(p);
                if (p[0] >= t.length()) throw new Unfinished();
                if (t.charAt(p[0]) == '}') { p[0]++; return map; }
                Object k = value(p, depth + 1);
                if (!(k instanceof String) && !(k instanceof Literal)) throw new YamlException(line + 1, "a key that is not a scalar");
                String key = k instanceof Literal l ? l.json() : (String) k;
                skip(p);
                Object v = new Literal("null");
                if (p[0] < t.length() && t.charAt(p[0]) == ':') { p[0]++; v = value(p, depth + 1); }
                if (map.put(key, v) != null) throw new YamlException(line + 1, "the key '" + key + "' is given twice");
                skip(p);
                if (p[0] >= t.length()) throw new Unfinished();
                if (t.charAt(p[0]) == ',') p[0]++;
                else if (t.charAt(p[0]) != '}') throw new YamlException(line + 1, "expected a comma or a closing brace");
            }
        }

        private String quoted(int[] p) {
            int[] end = new int[1];
            String v = unquote(t, p[0], line, end);
            if (v == null) throw new Unfinished();
            p[0] = end[0];
            return v;
        }

        private void skip(int[] p) {
            while (p[0] < t.length() && (t.charAt(p[0]) == ' ' || t.charAt(p[0]) == '\t')) p[0]++;
        }
    }

    // ---- writing ----

    private static void write(StringBuilder out, Object v) {
        if (v instanceof Literal l) out.append(l.json());
        else if (v instanceof String s) string(out, s);
        else if (v instanceof List<?> list) {
            out.append('[');
            for (int i = 0; i < list.size(); i++) { if (i > 0) out.append(','); write(out, list.get(i)); }
            out.append(']');
        } else {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) out.append(',');
                first = false;
                string(out, (String) e.getKey());
                out.append(':');
                write(out, e.getValue());
            }
            out.append('}');
        }
    }

    private static void string(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> { if (c < 0x20) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
            }
        }
        out.append('"');
    }
}
