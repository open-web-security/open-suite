package osertsuite.coverage;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the tests cover, from JaCoCo's XML report: a summary, and for a change
 * a mark on each method it touches, saying whether the tests run the lines
 * changed there.
 *
 * <p>The marks are printed as GitHub's workflow commands, which GitHub shows
 * beside the lines in a pull request. They need no permission to write to it,
 * so they work for one from a fork. Run by {@code tools/coverage.sh}. It
 * reports and judges nothing: no figure here fails a build.
 */
public final class CoverageReport {

    /** From this share of a method's changed lines run by the tests, the change to it counts as well covered. */
    static final double WELL_COVERED = 0.8;

    /** GitHub shows this many annotations of each kind from one step, and drops the rest. */
    static final int SHOWN_OF_EACH = 10;

    /** The most methods the summary lists. */
    private static final int LISTED = 100;

    /** A method: its name with the classes it is inside of ("Inner.read"), "" for what is outside the methods, and its first line. */
    record Method(String name, int start) {}

    /** Says which method a line of a file is in. */
    interface Methods { Method at(String file, int line); }

    /** Lines of code: how many the tests run, of how many. */
    private record Count(int covered, int total) {
        String percent() { return String.format(Locale.ROOT, "%.1f%%", total == 0 ? 100.0 : 100.0 * covered / total); }
    }

    /** By file ("src/osertsuite/proxy/A.java") and line: instructions run, branches missed. */
    private final Map<String, Map<Integer, int[]>> sources = new HashMap<>();
    private final TreeMap<String, Count> packages = new TreeMap<>();
    private Count all = new Count(0, 0);

    private CoverageReport() {}

    /** Read JaCoCo's XML report. */
    static CoverageReport read(InputStream xml) throws XMLStreamException {
        XMLInputFactory f = XMLInputFactory.newInstance();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);   // the report names a DTD that is not there to be read
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        XMLStreamReader r = f.createXMLStreamReader(xml);
        CoverageReport report = new CoverageReport();
        Deque<String> open = new ArrayDeque<>();
        String pkg = "";
        Map<Integer, int[]> source = null;
        while (r.hasNext()) {
            int event = r.next();
            if (event == XMLStreamConstants.END_ELEMENT) open.pop();
            if (event != XMLStreamConstants.START_ELEMENT) continue;
            String in = open.isEmpty() ? "" : open.peek();
            String tag = r.getLocalName();
            open.push(tag);
            switch (tag) {
                case "package" -> pkg = r.getAttributeValue(null, "name");
                case "sourcefile" -> report.sources.put("src/" + pkg + "/" + r.getAttributeValue(null, "name"), source = new HashMap<>());
                case "line" -> source.put(number(r, "nr"), new int[] { number(r, "ci"), number(r, "mb") });
                case "counter" -> {
                    if (!"LINE".equals(r.getAttributeValue(null, "type"))) break;
                    Count c = new Count(number(r, "covered"), number(r, "covered") + number(r, "missed"));
                    if (in.equals("package")) report.packages.put(pkg.replaceFirst("^osertsuite/", "").replace('/', '.'), c);
                    if (in.equals("report")) report.all = c;
                }
                default -> { }
            }
        }
        return report;
    }

    private static int number(XMLStreamReader r, String name) { return Integer.parseInt(r.getAttributeValue(null, name)); }

    private static final Pattern HUNK = Pattern.compile("@@ -\\d+(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*");

    /** The lines each file has gained, from {@code git diff --unified=0}. */
    static Map<String, Set<Integer>> addedLines(List<String> diff) {
        Map<String, Set<Integer>> added = new TreeMap<>();
        String file = null;
        int inHunk = 0;   // lines of the hunk still to come, which are code whatever they look like
        for (String l : diff) {
            if (inHunk > 0) { if (!l.startsWith("\\")) inHunk--; continue; }
            if (l.startsWith("+++ ")) file = l.startsWith("+++ b/") ? l.substring(6).stripTrailing() : null;
            Matcher m = HUNK.matcher(l);
            if (!m.matches()) continue;
            int gone = m.group(1) == null ? 1 : Integer.parseInt(m.group(1));
            int from = Integer.parseInt(m.group(2));
            int come = m.group(3) == null ? 1 : Integer.parseInt(m.group(3));
            inHunk = gone + come;
            if (file == null || come == 0) continue;
            Set<Integer> lines = added.computeIfAbsent(file, p -> new TreeSet<>());
            for (int i = 0; i < come; i++) lines.add(from + i);
        }
        return added;
    }

    /**
     * The change to one method: how many of its changed lines the tests run.
     *
     * @param line   the line to show it at: the first no test runs, or the first changed when enough are
     * @param missed the changed lines no test runs
     * @param half   the changed lines the tests run without taking every branch
     */
    record Mark(String file, String method, int line, int covered, int total, List<Integer> missed, List<Integer> half) {

        boolean wellCovered() { return covered >= WELL_COVERED * total; }

        /** "A.read", or "A" for what is outside the methods. */
        String name() {
            String cls = file.substring(file.lastIndexOf('/') + 1).replaceFirst("\\.java$", "");
            return method.isEmpty() ? cls : cls + "." + method;
        }

        String says() {
            String s = "The tests run " + covered + " of the " + total + " changed line" + (total == 1 ? "" : "s") + " here.";
            if (!missed.isEmpty()) s += " Not run: line" + (missed.size() > 1 ? "s " : " ") + ranges(missed) + ".";
            if (!half.isEmpty()) s += " Run with a branch not taken on line" + (half.size() > 1 ? "s " : " ") + ranges(half) + ".";
            return s;
        }

        /** The mark as GitHub reads it from a job's output. */
        String annotation() {
            return "::" + (wellCovered() ? "notice" : "warning") + " file=" + field(file) + ",line=" + line
                    + ",title=" + field((wellCovered() ? "Well covered by tests: " : "Not well covered by tests: ") + name()) + "::" + text(says());
        }

        private static String text(String s) { return s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A"); }
        private static String field(String s) { return text(s).replace(":", "%3A").replace(",", "%2C"); }
    }

    /** "3-5, 9". Lines with no code between two missed ones are not looked into. */
    private static String ranges(List<Integer> lines) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            int from = lines.get(i);
            while (i + 1 < lines.size() && lines.get(i + 1) == lines.get(i) + 1) i++;
            s.append(s.isEmpty() ? "" : ", ").append(from).append(lines.get(i) > from ? "-" + lines.get(i) : "");
        }
        return s.toString();
    }

    /** A mark for each method with changed lines of code in it, the ones with the most left untested first. */
    List<Mark> marks(Map<String, Set<Integer>> changed, Methods methods) {
        List<Mark> marks = new ArrayList<>();
        changed.forEach((file, lines) -> {
            Map<Integer, int[]> s = sources.get(file);
            if (s == null) return;
            Map<Method, List<Integer>> byMethod = new LinkedHashMap<>();
            for (int l : new TreeSet<>(lines)) {
                if (s.containsKey(l)) byMethod.computeIfAbsent(methods.at(file, l), m -> new ArrayList<>()).add(l);
            }
            byMethod.forEach((method, code) -> {
                List<Integer> missed = code.stream().filter(l -> s.get(l)[0] == 0).toList();
                List<Integer> half = code.stream().filter(l -> s.get(l)[0] > 0 && s.get(l)[1] > 0).toList();
                Mark m = new Mark(file, method.name, code.get(0), code.size() - missed.size(), code.size(), missed, half);
                marks.add(m.wellCovered() ? m : new Mark(file, method.name, missed.get(0), m.covered, m.total, missed, half));
            });
        });
        marks.sort(Comparator.comparingInt((Mark m) -> -m.missed.size()).thenComparing(Mark::file).thenComparing(Mark::line));
        return marks;
    }

    /** The marks as workflow commands, no more of either kind than GitHub shows. */
    static List<String> annotations(Collection<Mark> marks) {
        List<String> out = new ArrayList<>();
        for (boolean well : new boolean[] { false, true }) {
            marks.stream().filter(m -> m.wellCovered() == well).limit(SHOWN_OF_EACH).map(Mark::annotation).forEach(out::add);
        }
        return out;
    }

    /** The report as Markdown; {@code forChange} when it is for a change, whose marks are given. */
    String summary(List<Mark> marks, boolean forChange) {
        StringBuilder s = new StringBuilder("## Test coverage\n\nThe tests run **" + all.percent() + "** of the lines of code ("
                + all.covered + " of " + all.total + ").\n");
        if (forChange && marks.isEmpty()) s.append("\nThis change has no code in `src` for the tests to run.\n");
        if (!marks.isEmpty()) {
            Count c = new Count(marks.stream().mapToInt(Mark::covered).sum(), marks.stream().mapToInt(Mark::total).sum());
            s.append("\n### This change: ").append(c.percent()).append("\n\nOf the lines of code it adds or edits, the tests run ")
                    .append(c.covered).append(" of ").append(c.total).append(".\n\n| | Method | Changed lines run | Lines not run |\n|---|---|---|---|\n");
            for (Mark m : marks.subList(0, Math.min(LISTED, marks.size()))) {
                s.append("| ").append(m.wellCovered() ? "✅" : "⚠️").append(" | `").append(m.name()).append("` | ").append(m.covered).append(" of ")
                        .append(m.total).append(" | ").append(ranges(m.missed)).append(" |\n");
            }
            if (marks.size() > LISTED) s.append("\nand ").append(marks.size() - LISTED).append(" more methods.\n");
        }
        s.append("\n<details><summary>By package</summary>\n\n| Package | Covered | Lines |\n|---|---|---|\n");
        packages.forEach((name, c) -> s.append("| ").append(name).append(" | ").append(c.percent()).append(" | ")
                .append(c.covered).append(" of ").append(c.total).append(" |\n"));
        return s.append("\n</details>\n").toString();
    }

    /**
     * {@code <jacoco.xml> <summary.md> [<diff> <classes>]}: writes the summary and, given the
     * diff of a change, prints its marks.
     */
    public static void main(String[] args) throws IOException, XMLStreamException {
        CoverageReport report;
        try (InputStream in = Files.newInputStream(Path.of(args[0]))) { report = read(in); }
        boolean forChange = args.length > 2;
        List<Mark> marks = List.of();
        if (forChange) {
            // Split where git does: a source file may hold a carriage return, or bytes that are no text at all, inside a line.
            List<String> diff = List.of(new String(Files.readAllBytes(Path.of(args[2])), StandardCharsets.UTF_8).split("\n"));
            marks = report.marks(addedLines(diff), new SourceMethods(Path.of(args[3])));
        }
        Files.writeString(Path.of(args[1]), report.summary(marks, forChange));
        annotations(marks).forEach(System.out::println);
    }
}
