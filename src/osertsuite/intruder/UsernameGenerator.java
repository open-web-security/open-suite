package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Makes the user names an application is likely to use from the real names or email addresses of its
 * people: for "Jane Smith", jsmith, jane.smith, smithj and so on. For finding valid accounts, where the
 * names are known from a staff page or a search and the naming scheme is not.
 */
class UsernameGenerator extends AbstractGenerator {

    /**
     * The ways to write a user name, as templates: {first} and {last} are the names, {f} and {l} their first letters.
     * A new way is a new line. The first is the most usual, so it comes first in the list of payloads.
     */
    private static final List<String> TEMPLATES = List.of(
            "{first}{last}", "{first}.{last}", "{first}_{last}", "{first}-{last}",
            "{last}{first}", "{last}.{first}", "{last}_{first}", "{last}-{first}",
            "{f}{last}", "{f}.{last}", "{f}_{last}",
            "{first}{l}", "{first}.{l}",
            "{last}{f}", "{last}.{f}",
            "{f}{l}",
            "{first}", "{last}");

    /** The parts of a line that name a person: one name, or a first and a last name. */
    private record Name(String first, String last, String domain, boolean single) { }

    /** Lines of names shown before the list scrolls. */
    private static final int VISIBLE_LINES = 8;

    private final JTextArea names = new JTextArea(VISIBLE_LINES, 28);
    private final JCheckBox keepDomain = Ui.check(I18n.t("keep the domain of an email address"), false);
    private final JPanel panel;

    UsernameGenerator() {
        names.setFont(Ui.PLAIN);
        names.setBorder(Ui.pad(3, 5, 3, 5));
        fireOnEdit(names);
        keepDomain.addActionListener(e -> fire());
        JScrollPane list = Ui.scroll(names);
        list.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, names.getFontMetrics(names.getFont()).getHeight() * VISIBLE_LINES + 12));   // a list, not the whole page
        panel = Ui.vbox(Ui.label(I18n.t("names or email addresses, one per line:")), list, keepDomain);
    }

    @Override public String label() { return " username generator"; }
    @Override public String description() { return "Likely user names made from a list of people's names or email addresses."; }
    @Override public JComponent config() { return panel; }
    @Override public int count() { return generate().size(); }
    @Override public List<String> generate() { return usernames(List.of(names.getText().split("\\R")), keepDomain.isSelected(), CAP); }

    /**
     * The user names for each line, in the order of the lines, each once, at most {@code cap}. A line is a
     * name ("Jane Smith", "Smith, Jane", the last word being the last name) or an email address, whose part
     * before the @ is split at dots, underscores and hyphens. A line of one word makes only that word.
     * Blank lines make nothing. With {@code keepDomain}, an email address's domain is put back after each.
     */
    static List<String> usernames(List<String> lines, boolean keepDomain, int cap) {
        Set<String> out = new LinkedHashSet<>();
        for (String line : lines) {
            Name n = parse(line);
            if (n == null) continue;
            String at = keepDomain && n.domain() != null ? "@" + n.domain() : "";
            if (n.single()) { out.add(n.first() + at); }
            else for (String template : TEMPLATES) out.add(fill(template, n) + at);
            if (out.size() >= cap) break;
        }
        List<String> all = new ArrayList<>(out);
        return all.size() > cap ? all.subList(0, cap) : all;
    }

    private static Name parse(String line) {
        String s = line.strip().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return null;
        String domain = null;
        String[] words;
        int at = s.indexOf('@');
        if (at == 0) return null;                                   // an address with no name before the @
        if (at > 0) {
            domain = at + 1 < s.length() ? s.substring(at + 1) : null;
            String local = s.substring(0, at);
            int tag = local.indexOf('+');
            if (tag >= 0) local = local.substring(0, tag);                  // jane+shop@x.org is jane's address: the tag is not a name
            words = local.split("[._\\-]+");
        } else if (s.indexOf(',') > 0) {
            String[] parts = s.split(",", 2);                       // "smith, jane": the last name is first
            String[] given = parts[1].strip().split("[\\s,]+");
            String[] family = parts[0].strip().split("\\s+");              // as in "Jan van der Berg", the last word is the last name
            words = new String[]{ given[0], family[family.length - 1] };
        } else {
            words = s.split("\\s+");
        }
        List<String> kept = new ArrayList<>();
        for (String w : words) if (w.codePoints().anyMatch(Character::isLetterOrDigit)) kept.add(w);   // stray punctuation is not a name
        if (kept.isEmpty()) return null;
        return new Name(kept.get(0), kept.get(kept.size() - 1), domain, kept.size() == 1);
    }

    /** The template with each {name} replaced, in one pass: a name that looks like a field is not replaced again. */
    private static String fill(String template, Name n) {
        StringBuilder out = new StringBuilder();
        for (int at = 0; at < template.length(); ) {
            int close = template.charAt(at) == '{' ? template.indexOf('}', at) : -1;
            if (close < 0) { out.append(template.charAt(at++)); continue; }
            out.append(switch (template.substring(at + 1, close)) {
                case "first" -> n.first();
                case "last" -> n.last();
                case "f" -> initial(n.first());
                case "l" -> initial(n.last());
                default -> throw new IllegalStateException("unknown field in username template " + template);
            });
            at = close + 1;
        }
        return out.toString();
    }

    private static String initial(String word) { return word.substring(0, word.offsetByCodePoints(0, 1)); }
}
