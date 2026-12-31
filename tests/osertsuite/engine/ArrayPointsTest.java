package osertsuite.engine;

import osertsuite.gate.ArrayPoints;
import osertsuite.gate.PointPolicy;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * Which points of a request an audit uses when it is to use the first element of each array only: the names the engine gives to
 * the elements of a JSON array, of a query and of a form, and the settings that ask for it.
 */
public final class ArrayPointsTest {

    private static List<Integer> first(boolean repeated, String... names) { return ArrayPoints.firstElements(List.of(names), repeated); }

    public void run() {
        Harness.suite("Array insertion points");

        Harness.test("a numbered array keeps its first element, and what is not an array is kept", () -> {
            Expect.equal(first(false, "a[0]", "a[1]", "a[2]", "b", "c[0]", "c[1]"), List.of(0, 3, 4), "a[0], b and c[0]");
        });

        Harness.test("two arrays that share a name are two arrays: element 0 starts each", () -> {
            Expect.equal(first(false, "c[0]", "c[1]", "c[0]", "c[1]"), List.of(0, 2), "the first element of each");
        });

        Harness.test("an array whose first element is not numbered 0 is still audited once", () -> {
            Expect.equal(first(false, "a[1]", "a[2]", "b"), List.of(0, 2), "the first seen, then the rest of it left out");
        });

        Harness.test("array-style names that share their brackets keep the first, each array apart", () -> {
            Expect.equal(first(true, "a[]", "a[]", "tags[]", "a[]", "tags[]", "x"), List.of(0, 2, 5), "a[], tags[] and x");
            Expect.equal(first(false, "a[]", "a[]"), List.of(0), "in a structured body too");
        });

        Harness.test("a plain name that comes again is an element only where names repeat as arrays: a query, a form, a multipart body", () -> {
            Expect.equal(first(true, "id", "q", "id", "id"), List.of(0, 1), "the first of a repeated name");
            Expect.equal(first(false, "k", "k", "k"), List.of(0, 1, 2), "in a JSON body the keys of different objects are not an array");
        });

        Harness.test("nothing and a name that only looks like an array", () -> {
            Expect.equal(first(true), List.of(), "no points");
            Expect.equal(first(true, "a[x]", "a[x]", "[0]", "a[0]x", "a[-1]"), List.of(0, 2, 3, 4), "brackets that are not a number or empty are a plain name");
            Expect.equal(first(false, "[0]", "[1]"), List.of(0), "a number in brackets with no name is an array's too");
        });

        Harness.test("nested arrays are read by their last brackets only, which is said", () -> {
            Expect.equal(first(false, "a[0][0]", "a[0][1]", "a[1][0]", "a[1][1]"), List.of(0, 2), "the first of each inner array");
        });

        Harness.test("the rule is used only for names that tell arrays, and only when the first element is asked for", () -> {
            List<String> names = List.of("a[0]", "a[1]", "id", "id");
            Expect.equal(ArrayPoints.use(true, true, true, names), List.of(0, 2), "asked for, and the names tell");
            Expect.equal(ArrayPoints.use(true, false, true, names), List.of(0, 1, 2, 3), "a cookie, a header or an XML body is left as it is");
            Expect.equal(ArrayPoints.use(false, true, true, names), List.of(0, 1, 2, 3), "not asked for");
            Expect.equal(ArrayPoints.use(false, false, false, List.of()), List.of(), "no points");
        });

        Harness.test("only the array setting is a limit, and it is asked for like the others", () -> {
            Expect.isFalse(PointPolicy.Setting.OFF.limits(), "off limits nothing");
            Expect.isTrue(new PointPolicy.Setting(0, 0, 0, true).limits(), "first elements only is a limit by itself");
            Expect.isFalse(new PointPolicy.Setting(0, 0, 0).firstArrayElementOnly(), "the older form uses every element");
            Expect.equal(PointPolicy.Setting.checked(0, 0, 0, true), new PointPolicy.Setting(0, 0, 0, true), "checked, with the array setting");
            Expect.equal(PointPolicy.Setting.checked(5, 0, 0), new PointPolicy.Setting(5, 0, 0, false), "checked, without it");
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(0, 0, 0, true));
            Expect.isTrue(p.begin("GET /x").firstArrayElementOnly(), "a request's budget says so");
            p.set(PointPolicy.Setting.OFF);
            Expect.isFalse(p.begin("GET /x").firstArrayElementOnly(), "and not once lifted");
        });

        Harness.test("the array setting is a limit, said in the line for the log with or without the others", () -> {
            Expect.isTrue(new ScanConfig.PointLimits(0, 0, true).any(), "alone it is a limit");
            Expect.isFalse(new ScanConfig.PointLimits(0, 0).firstArrayElementOnly(), "the two-number form audits every element");
            Expect.equal(ZapScanner.describe(new ScanConfig.PointLimits(0, 0, true)), "Insertion points: only the first element of an array of values.", "alone");
            Expect.equal(ZapScanner.describe(new ScanConfig.PointLimits(5, 0, true)), "Insertion points: at most 5 in a request; only the first element of an array of values.", "with a number");
            Expect.equal(ZapApi.gateNeededFor(new ScanConfig.PointLimits(5, 0)), ZapApi.POINT_LIMITS_NEEDS_GATE, "the older add-on does the rest");
            Expect.equal(ZapApi.gateNeededFor(new ScanConfig.PointLimits(0, 0, true)), ZapApi.ARRAY_POINTS_NEEDS_GATE, "the array setting needs the newer");
        });
    }
}
