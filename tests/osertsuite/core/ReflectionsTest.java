package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** The request values that come back in a response: which count, in which forms, and what is left out. */
public final class ReflectionsTest {

    private static HttpMessage req(String start, String extraHeaders, String body) {
        String head = start + "\r\nHost: a.test\r\n" + extraHeaders + (body.isEmpty() ? "" : "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n") + "\r\n";
        return new HttpMessage((head + body).getBytes(StandardCharsets.UTF_8));
    }

    private static HttpMessage resp(String body) {
        return new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8));
    }

    public void run() {
        Harness.suite("reflections");

        Harness.test("a query value found in the response is reflected; one that is not is left out", () -> {
            List<String> r = Reflections.of(req("GET /s?q=hello&page=7xy&other=zzzz HTTP/1.1", "", ""), resp("<p>You searched for hello</p> page 7xy?"));
            Expect.equal(r, List.of("hello", "7xy"), "both found values, in request order; 'zzzz' is not in the response");
        });

        Harness.test("a value is looked for as sent, URL-decoded, and HTML-escaped", () -> {
            List<String> r = Reflections.of(req("GET /s?a=%3Cb%3E+x&c=caf%C3%A9 HTTP/1.1", "", ""),
                    resp("<p>&lt;b&gt; x</p><p>café</p>"));
            Expect.equal(r, List.of("&lt;b&gt; x", "café"), "the escaped form of a decoded value, and the decoded accent");
            List<String> raw = Reflections.of(req("GET /s?a=abc%20def HTTP/1.1", "", ""), resp("x abc%20def y"));
            Expect.equal(raw, List.of("abc%20def"), "as sent, when the response has it encoded as well");
        });

        Harness.test("values under three characters are not reported", () -> {
            Expect.isTrue(Reflections.of(req("GET /s?a=1&b=ab HTTP/1.1", "", ""), resp("1 ab 1 ab")).isEmpty(), "one and two characters are noise");
            Expect.equal(Reflections.of(req("GET /s?a=abc HTTP/1.1", "", ""), resp("abc")), List.of("abc"), "three is enough");
        });

        Harness.test("form, JSON and cookie values count; headers, which are not parameters, do not", () -> {
            Expect.equal(Reflections.of(req("POST /f HTTP/1.1", "Content-Type: application/x-www-form-urlencoded\r\n", "user=alice&pw=hidden99"),
                    resp("hi alice")), List.of("alice"), "form");
            Expect.equal(Reflections.of(req("POST /j HTTP/1.1", "Content-Type: application/json\r\n", "{\"name\":\"bobby\",\"n\":12345}"),
                    resp("{\"hello\":\"bobby\",\"id\":12345}")), List.of("bobby", "12345"), "json strings and numbers");
            Expect.equal(Reflections.of(req("GET /c HTTP/1.1", "Cookie: sid=tok123; theme=dark\r\n", ""), resp("theme dark tok123")),
                    List.of("tok123", "dark"), "cookies");
            Expect.isTrue(Reflections.of(req("GET /h HTTP/1.1", "X-Token: secretvalue\r\n", ""), resp("secretvalue a.test")).isEmpty(),
                    "a header is not a parameter");
        });

        Harness.test("JSON escapes, XML entities, quoted cookies and multipart values are read as a page prints them", () -> {
            Expect.equal(Reflections.of(req("POST /j HTTP/1.1", "Content-Type: application/json\r\n", "{\"q\":\"caf\\u00e9 \\\"x\\\"\"}"),
                    resp("caf\u00e9 \"x\"")).contains("caf\u00e9 \"x\""), true, "json escapes undone");
            Expect.equal(Reflections.of(req("POST /x HTTP/1.1", "Content-Type: application/xml\r\n", "<a><n>Tom &amp; Jerry</n></a>"),
                    resp("Tom & Jerry")), List.of("Tom & Jerry"), "xml entities undone");
            Expect.equal(Reflections.of(req("GET /c HTTP/1.1", "Cookie: a=\"quoted1\"; b=x+y1\r\n", ""), resp("quoted1 x+y1 x y1")),
                    List.of("quoted1", "x+y1"), "cookie quotes dropped; a plus stays a plus");
            String mp = "--B\r\nContent-Disposition: form-data; name=\"f\"\r\n\r\nmultival\r\n--B--\r\n";
            Expect.equal(Reflections.of(req("POST /m HTTP/1.1", "Content-Type: multipart/form-data; boundary=B\r\n", mp), resp("got multival!")),
                    List.of("multival"), "multipart value without its line end");
        });

        Harness.test("true, false and null in JSON are not reflections, and a value that is not text in the shown charset is not either", () -> {
            Expect.isTrue(Reflections.of(req("POST /j HTTP/1.1", "Content-Type: application/json\r\n", "{\"a\":true,\"b\":null}"), resp("{\"x\":true,\"y\":null}")).isEmpty(), "noise");
            HttpMessage latin = new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=iso-8859-1\r\n\r\ncaf").getBytes(StandardCharsets.ISO_8859_1));
            byte[] withE9 = new byte[latin.raw().length + 1];
            System.arraycopy(latin.raw(), 0, withE9, 0, latin.raw().length);
            withE9[withE9.length - 1] = (byte) 0xE9;
            HttpMessage resp9 = new HttpMessage(withE9);
            HttpMessage q9 = req("GET /s?q=caf%E9 HTTP/1.1", "", "");
            Expect.isTrue(Reflections.of(q9, resp9).isEmpty(), "two invalid bytes do not match each other");
            Expect.equal(Reflections.of(q9, resp9, StandardCharsets.ISO_8859_1).size(), 0, "a lone latin-1 byte cannot be read from a UTF-8 request value either");
        });

        Harness.test("only the first parameters are looked at", () -> {
            StringBuilder q = new StringBuilder("GET /s?");
            for (int i = 0; i < Reflections.MOST_PARAMETERS; i++) q.append("p").append(i).append("=none").append(i).append("&");
            q.append("late=lastvalue HTTP/1.1");
            Expect.isTrue(Reflections.of(req(q.toString(), "", ""), resp("lastvalue")).isEmpty(), "past the bound");
        });

        Harness.test("the same value twice is reported once", () -> {
            Expect.equal(Reflections.of(req("GET /s?a=same&b=same HTTP/1.1", "", ""), resp("same same")), List.of("same"), "once");
        });

        Harness.test("nothing to compare is no reflections, never an error", () -> {
            Expect.isTrue(Reflections.of(null, resp("x")).isEmpty(), "no request");
            Expect.isTrue(Reflections.of(req("GET /s?a=hello HTTP/1.1", "", ""), null).isEmpty(), "no response");
            Expect.isTrue(Reflections.of(req("GET /s?a=hello HTTP/1.1", "", ""), new HttpMessage(new byte[0])).isEmpty(), "empty response");
            Expect.isTrue(Reflections.of(new HttpMessage(new byte[0]), resp("hello")).isEmpty(), "empty request");
            Expect.isTrue(Reflections.of(resp("hello"), resp("hello")).isEmpty(), "a response given as the request has no parameters");
            Expect.isTrue(Reflections.of(req("GET /s HTTP/1.1", "", ""), resp("hello")).isEmpty(), "no parameters");
            Expect.isTrue(Reflections.of(req("GET /s?a=%zz%%&b=%E9 HTTP/1.1", "", ""), resp("zz")).isEmpty(), "a bad escape is not thrown");
        });

        Harness.test("a bad percent escape is kept as sent and does not stop the rest", () -> {
            Expect.equal(Reflections.of(req("GET /s?a=50%zz&b=fine HTTP/1.1", "", ""), resp("50%zz and fine")), List.of("50%zz", "fine"), "as sent");
        });

        Harness.test("the list is bounded in count and in the length of one value", () -> {
            StringBuilder q = new StringBuilder("GET /s?");
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < 300; i++) { q.append("p").append(i).append("=val").append(i).append("x&"); body.append("val").append(i).append("x "); }
            q.append("big=").append("B".repeat(Reflections.MOST_VALUE_LENGTH + 1)).append(" HTTP/1.1");
            body.append("B".repeat(Reflections.MOST_VALUE_LENGTH + 1));
            List<String> r = Reflections.of(req(q.toString(), "", ""), resp(body.toString()));
            Expect.equal(r.size(), Reflections.MOST_VALUES, "cut at the most");
            Expect.isFalse(r.contains("B".repeat(Reflections.MOST_VALUE_LENGTH + 1)), "a value too long to mark is left out");
        });

        Harness.test("a value is case-sensitive: a different case is not a reflection", () -> {
            Expect.isTrue(Reflections.of(req("GET /s?a=Hello HTTP/1.1", "", ""), resp("hello HELLO")).isEmpty(), "case differs");
        });
    }
}
