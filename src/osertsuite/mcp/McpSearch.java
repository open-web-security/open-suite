package osertsuite.mcp;

import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Restricts regex matching work without clipping the stored or returned text. */
final class McpSearch {
    private McpSearch() {}

    static Predicate<String> filter(String search, boolean regex) {
        if (!regex) {
            String literal = search.toLowerCase(Locale.ROOT);
            return row -> row.toLowerCase(Locale.ROOT).contains(literal);
        }
        if (search.length() > 1024) throw new IllegalArgumentException("Regex too long");
        Pattern pattern = Pattern.compile(search, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        int[] remaining = {2_000_000};
        return row -> {
            try {
                return pattern.matcher(new SearchInput(row, remaining, 0, row.length())).find();
            } catch (StackOverflowError e) {
                throw new IllegalArgumentException("Regex exceeds matching budget", e);
            }
        };
    }

    private record SearchInput(String text, int[] remaining, int start, int end) implements CharSequence {
        @Override public int length() { return end - start; }

        @Override public char charAt(int index) {
            java.util.Objects.checkIndex(index, length());
            if (--remaining[0] < 0) throw new IllegalArgumentException("Regex exceeds matching budget");
            return text.charAt(start + index);
        }

        @Override public CharSequence subSequence(int from, int to) {
            java.util.Objects.checkFromToIndex(from, to, length());
            return new SearchInput(text, remaining, start + from, start + to);
        }

        @Override public String toString() { return text.substring(start, end); }
    }
}
