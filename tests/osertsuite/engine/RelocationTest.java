package osertsuite.engine;

import osertsuite.gate.Relocation;
import osertsuite.gate.Relocation.Parts;
import osertsuite.gate.Relocation.Place;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/** Moving a parameter from the query, the form body or the cookies to another of them with a payload as its value. */
public final class RelocationTest {

    private static Parts parts(String query, String body, String cookie, boolean form) { return new Parts(query, body, cookie, form); }

    public void run() {
        Harness.suite("Payload relocation");

        Harness.test("a query parameter moves to the body, leaving the others where they are", () -> {
            Parts p = parts("a=1&id=7&b=2", "x=9", "s=1", true);
            Parts moved = Relocation.move(p, Place.QUERY, Place.BODY, 1, "P%27Q");
            Expect.equal(moved, parts("a=1&b=2", "x=9&id=P%27Q", "s=1", true), "out of the query, at the end of the body");
        });

        Harness.test("every way between the three places puts the parameter in the place the way names", () -> {
            Parts p = parts("q=1", "b=2", "c=3", true);
            Expect.equal(Relocation.move(p, Place.QUERY, Place.COOKIE, 0, "P"), parts("", "b=2", "c=3; q=P", true), "query to cookie");
            Expect.equal(Relocation.move(p, Place.BODY, Place.QUERY, 0, "P"), parts("q=1&b=P", "", "c=3", true), "body to query");
            Expect.equal(Relocation.move(p, Place.BODY, Place.COOKIE, 0, "P"), parts("q=1", "", "c=3; b=P", true), "body to cookie");
            Expect.equal(Relocation.move(p, Place.COOKIE, Place.QUERY, 0, "P"), parts("q=1&c=P", "b=2", "", true), "cookie to query");
            Expect.equal(Relocation.move(p, Place.COOKIE, Place.BODY, 0, "P"), parts("q=1", "b=2&c=P", "", true), "cookie to body");
            Expect.equal(Relocation.move(p, Place.QUERY, Place.BODY, 0, "P"), parts("", "b=2&q=P", "c=3", true), "query to body");
        });

        Harness.test("a body that is not a form is neither read nor written, and an empty one that can hold a form is", () -> {
            Parts json = parts("a=1", "{\"a\":1}", "", false);
            Expect.equal(Relocation.read(json, Place.BODY), List.of(), "no parameters in a JSON body");
            Expect.isNull(Relocation.move(json, Place.QUERY, Place.BODY, 0, "P"), "and none is moved into it");
            Expect.isFalse(Relocation.accepts(json, Place.BODY), "it does not accept");
            Expect.isTrue(Relocation.accepts(json, Place.COOKIE) && Relocation.accepts(json, Place.QUERY), "the others do");
            Expect.equal(Relocation.move(parts("a=1", "", "", true), Place.QUERY, Place.BODY, 0, "P"), parts("", "a=P", "", true), "a POST with no body gets one");
        });

        Harness.test("what cannot be moved is not: no such parameter, the same place, a place with too many", () -> {
            Parts p = parts("a=1", "", "", true);
            Expect.isNull(Relocation.move(p, Place.QUERY, Place.BODY, 1, "P"), "past the last");
            Expect.isNull(Relocation.move(p, Place.QUERY, Place.BODY, -1, "P"), "before the first");
            Expect.isNull(Relocation.move(p, Place.QUERY, Place.QUERY, 0, "P"), "to where it is");
            Expect.isNull(Relocation.move(parts("", "", "", true), Place.QUERY, Place.COOKIE, 0, "P"), "from a place with none");
            StringBuilder many = new StringBuilder(), exactly = new StringBuilder();
            for (int i = 0; i <= Relocation.MOST_PAIRS; i++) {
                if (i < Relocation.MOST_PAIRS) exactly.append(i == 0 ? "" : "&").append("p").append(i).append("=1");
                many.append(i == 0 ? "" : "&").append("p").append(i).append("=1");
            }
            Expect.equal(Relocation.read(parts(exactly.toString(), "", "", true), Place.QUERY).size(), Relocation.MOST_PAIRS, "as many as allowed are read");
            Expect.equal(Relocation.read(parts(many.toString(), "", "", true), Place.QUERY).size(), 0, "one more and none is: it is not made into points");
            Expect.isNull(Relocation.move(parts(many.toString(), "", "", true), Place.QUERY, Place.COOKIE, 0, "P"), "and none is moved out of it");
            Expect.isNull(Relocation.move(parts("a=1", "", many.toString().replace("&", "; "), true), Place.QUERY, Place.COOKIE, 0, "P"), "nor into a place whose rest would be lost");
            Expect.notNull(Relocation.move(parts(exactly.toString(), "", "", true), Place.QUERY, Place.COOKIE, 0, "P"), "as many as allowed can be moved");
        });

        Harness.test("what is not moved stays as written: a name with no value, empty names, spacing, the order", () -> {
            Parts moved = Relocation.move(parts("debug&=x&id=7&&flag", "", "a=1;  b=2 ;c", true), Place.QUERY, Place.COOKIE, 1, "P");
            Expect.equal(moved.query(), "debug&=x&flag", "the others as they were, blank pieces gone");
            Expect.equal(moved.cookie(), "a=1; b=2; c; id=P", "the cookies were already split on their semicolons");
            Parts byIndex = Relocation.move(parts("debug&=x&id=7", "", "", true), Place.QUERY, Place.BODY, 1, "P");
            Expect.equal(byIndex.query(), "debug&=x", "the second parameter with a name is id: the empty name is not counted");
            Expect.equal(byIndex.body(), "id=P", "moved");
            Expect.equal(Relocation.move(parts("debug&id=7", "", "", true), Place.QUERY, Place.BODY, 0, "P").query(), "id=7", "a name with no value is a parameter, moved from the front");
        });

        Harness.test("a parameter that the destination already has is replaced, not repeated", () -> {
            Expect.equal(Relocation.move(parts("id=7", "id=1&b=2&ID=3", "", true), Place.QUERY, Place.BODY, 0, "P").body(), "b=2&ID=3&id=P", "in a form, by its name as written: case counts");
            Expect.equal(Relocation.move(parts("a%20b=7", "a+b=1", "", true), Place.QUERY, Place.BODY, 0, "P").body(), "a%20b=P", "by its name once decoded");
            Expect.equal(Relocation.move(parts("", "", "sid=1; x=2", true), Place.COOKIE, Place.QUERY, 0, "P").query(), "sid=P", "cookie into an empty query");
            Expect.equal(Relocation.move(parts("sid=9&k=1", "", "", true), Place.QUERY, Place.COOKIE, 0, "P").cookie(), "sid=P", "query into a cookie of the same name: none to replace");
            Expect.equal(Relocation.move(parts("sid=9", "", "sid=1; z=2", true), Place.QUERY, Place.COOKIE, 0, "P").cookie(), "z=2; sid=P", "a cookie of the same name is replaced");
        });

        Harness.test("parameters are read as the places write them: names without a value, empty names, cookies with spaces", () -> {
            Expect.equal(Relocation.read(parts("a&=x&b=&c=1=2&&d=3", "", "", true), Place.QUERY),
                    List.of(new Relocation.Pair("a", ""), new Relocation.Pair("b", ""), new Relocation.Pair("c", "1=2"), new Relocation.Pair("d", "3")), "query");
            Expect.equal(Relocation.read(parts("", "", "a=1;  b=2 ;c", true), Place.COOKIE),
                    List.of(new Relocation.Pair("a", "1"), new Relocation.Pair("b", "2"), new Relocation.Pair("c", "")), "cookie");
            Expect.equal(Relocation.read(parts("", "", "", true), Place.COOKIE), List.of(), "none");
            Expect.equal(Relocation.read(new Parts(null, null, null, true), Place.QUERY), List.of(), "nothing at all");
        });

        Harness.test("a payload is written so that it stays one value in its place and cannot end it", () -> {
            Expect.equal(Relocation.forForm("a b&c=d'\"<>%#\r\n"), "a+b%26c%3Dd%27%22%3C%3E%25%23%0D%0A", "form: one value, whatever it holds");
            Expect.equal(Relocation.forCookie("' OR 1=1--; a,b\"c%d\\e\r\n\0f"), "' OR 1=1--%3B a,b\"c%d\\e%0D%0A%00f", "cookie: only a semicolon and control characters are written as escapes");
            Expect.equal(Relocation.forCookie("é"), "%C3%A9", "and no byte outside ASCII");
            Expect.equal(Relocation.forCookie("plain-value_1.2~"), "plain-value_1.2~", "what is safe is as it is");
            Expect.equal(Relocation.decode("a%20b+c%zz"), "a%20b+c%zz", "a text with a bad escape is as it was");
            Expect.equal(Relocation.decode("a%20b+c"), "a b c", "and one without is decoded");
        });

        Harness.test("a payload moved into the query or the form is one parameter whatever it holds", () -> {
            for (String payload : new String[]{"a&b=c", "x#y", "p%0D%0Aq", "'+OR+1=1"}) {
                Parts moved = Relocation.move(parts("id=7", "", "", true), Place.QUERY, Place.BODY, 0, Relocation.forForm(payload));
                Expect.equal(Relocation.read(moved, Place.BODY).size(), 1, "one parameter for " + payload);
                Expect.equal(Relocation.decode(Relocation.read(moved, Place.BODY).get(0).value()), payload, "with the payload as its value: " + payload);
            }
        });

        Harness.test("a cookie's name moving to the query or the form is escaped there, and a query's moving to the cookies is not escaped", () -> {
            Expect.equal(Relocation.move(parts("", "", "a&b=1; x#y=2; s p=3", true), Place.COOKIE, Place.QUERY, 0, "P").query(), "a%26b=P", "an ampersand");
            Expect.equal(Relocation.move(parts("", "", "a&b=1; x#y=2; s p=3", true), Place.COOKIE, Place.BODY, 1, "P").body(), "x%23y=P", "a hash");
            Expect.equal(Relocation.move(parts("", "", "a&b=1; x#y=2; s p=3", true), Place.COOKIE, Place.QUERY, 2, "P").query(), "s+p=P", "a space");
            Expect.equal(Relocation.move(parts("a%20b=1", "", "", true), Place.QUERY, Place.COOKIE, 0, "P").cookie(), "a b=P", "a query's escape is resolved for a cookie");
        });

        Harness.test("a body is a form to read and write only when it says so or says nothing and can hold one", () -> {
            String form = "application/x-www-form-urlencoded";
            Expect.isTrue(Relocation.formBody(form, false, "POST", false), "a form with content");
            Expect.isTrue(Relocation.formBody(" Application/X-WWW-Form-Urlencoded; charset=UTF-8", false, "PUT", false), "case, space and a charset");
            Expect.isTrue(Relocation.formBody(null, false, "POST", true), "no type, no body, a method with a body");
            Expect.isTrue(Relocation.formBody(null, false, "PATCH", true) && Relocation.formBody(null, false, "PUT", true), "PUT and PATCH too");
            Expect.isFalse(Relocation.formBody(null, false, "GET", true), "a GET is not given a body");
            Expect.isFalse(Relocation.formBody(form, false, "GET", true), "nor one that says it is a form but has none");
            Expect.isFalse(Relocation.formBody(form, false, "DELETE", true), "nor a DELETE");
            Expect.isTrue(Relocation.formBody(form, false, "GET", false), "a form that is there is read, whatever the method");
            Expect.isFalse(Relocation.formBody(null, false, "POST", false), "a body that says nothing of itself is not taken for a form");
            Expect.isFalse(Relocation.formBody("application/json", false, "POST", false), "JSON");
            Expect.isFalse(Relocation.formBody("application/json", false, "POST", true), "and not for an empty one that says JSON");
            Expect.isFalse(Relocation.formBody(form, true, "POST", false), "a compressed body is not one");
        });

        Harness.test("a name moving into the cookies is written as a cookie name can be", () -> {
            Parts moved = Relocation.move(parts("a%3Bb=1", "", "", true), Place.QUERY, Place.COOKIE, 0, "P");
            Expect.equal(moved.cookie(), "a%3Bb=P", "the name's escape is written escaped, not as a semicolon");
        });
    }
}
