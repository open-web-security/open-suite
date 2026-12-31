package osertsuite.gate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which of the points of one way of taking a request apart belong to the first element of an array, or to no array.
 *
 * <p>The engine gives every element of an array a point of its own: a JSON array {@code "a":[1,2,3]} gives the points
 * {@code a[0]}, {@code a[1]} and {@code a[2]}, a query {@code a[]=1&a[]=2} gives {@code a[]} twice, and a query
 * {@code a=1&a=2} gives {@code a} twice. When an audit is to use the first element of an array only, the others are left
 * out. A point is told to be an element of an array by its name alone, as that is all the engine gives, so what a name
 * does not say is not told: the leaves of objects inside an array are all named by their own key, and the first of them
 * is not told from the others. Only the last pair of brackets of a name is read, so of two arrays inside an array
 * ({@code a[0][0]}, {@code a[0][1]}, {@code a[1][0]}) the first element of each is used.
 *
 * <p>This class knows nothing of the engine: it is given names and answers which of them to use.
 */
public final class ArrayPoints {

    private ArrayPoints() {}

    /** A name that ends in an element's number: {@code a[0]}, {@code items[12]}. */
    private static final Pattern NUMBERED = Pattern.compile("^(.*)\\[(\\d+)]$");

    /** A name that ends in empty brackets, which every element of an array shares: {@code tags[]}. */
    private static final String EMPTY_BRACKETS = "[]";

    /**
     * The positions of the points to use, in order: all of them, unless only the first element of each array is to be used and
     * the points are of a kind whose names tell arrays (see {@link #firstElements}). Names of other kinds (a cookie, a header,
     * a path, an XML or GWT body) are left as they are: a name there that looks like {@code a[1]} is only a name.
     *
     * @param firstOnly      only the first element of each array is wanted
     * @param namesTellArrays whether the names of these points tell arrays (a JSON body, a query, a form, a multipart body)
     */
    public static List<Integer> use(boolean firstOnly, boolean namesTellArrays, boolean repeatedNames, List<String> names) {
        if (!firstOnly || !namesTellArrays) {
            List<Integer> all = new ArrayList<>(names.size());
            for (int i = 0; i < names.size(); i++) all.add(i);
            return all;
        }
        return firstElements(names, repeatedNames);
    }

    /**
     * The positions, in order, of the points to use when only the first element of each array is.
     *
     * <ul>
     *   <li>a name ending in a number in brackets is used when the number is 0 or when it is the first of that array seen,
     *       counting each name before its brackets apart (so {@code a[1]} alone, with no {@code a[0]}, is the first of its array);</li>
     *   <li>a name ending in empty brackets is used the first time it comes;</li>
     *   <li>any other name is used each time it comes, unless {@code repeatedNames} says that a name that comes again is an
     *       element of an array too, as in a query, a form or a multipart body: then it is used the first time only.</li>
     * </ul>
     *
     * A name that comes again after a gap, such as the two {@code c[0]} of two different arrays in one JSON body, is two
     * arrays: a number 0 always starts one.
     *
     * @param names          the points' names, in the order the engine lists them
     * @param repeatedNames  whether a plain name that comes more than once is the elements of one array
     */
    public static List<Integer> firstElements(List<String> names, boolean repeatedNames) {
        List<Integer> kept = new ArrayList<>();
        Set<String> seenBare = new HashSet<>();
        Set<String> seenEmpty = new HashSet<>();
        Set<String> started = new HashSet<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            Matcher numbered = NUMBERED.matcher(name);
            if (numbered.matches()) {
                String array = numbered.group(1);
                // Element 0 starts an array; another number is used only when nothing of that array has been seen.
                boolean starts = numbered.group(2).equals("0");
                if (starts) { started.add(array); kept.add(i); }
                else if (started.add(array)) kept.add(i);
            } else if (name.endsWith(EMPTY_BRACKETS)) {
                if (seenEmpty.add(name)) kept.add(i);
            } else if (!repeatedNames || seenBare.add(name)) {
                kept.add(i);
            }
        }
        return kept;
    }
}
