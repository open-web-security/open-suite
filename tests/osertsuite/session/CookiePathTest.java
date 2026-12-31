package osertsuite.session;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** Cookies of one name set for different paths are all sent where they match, the longer path first (RFC 6265 5.4). */
public final class CookiePathTest {

    private static final HttpService SITE = new HttpService("example.com", 443, true);

    private static HttpMessage get(String path) {
        return new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: example.com\r\n\r\n"));
    }

    private static CookieJar jar(String... setCookies) {
        CookieJar jar = new CookieJar();
        for (String sc : setCookies)
            jar.updateFrom(SITE, new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nSet-Cookie: " + sc + "\r\nContent-Length: 0\r\n\r\n")));
        return jar;
    }

    public void run() {
        Harness.suite("cookie jar paths");

        Harness.test("two cookies of one name for different paths are both sent, the longer path first", () -> {
            CookieJar j = jar("sid=root; Path=/", "sid=admin; Path=/admin");
            Expect.equal(j.headerFor(SITE, get("/admin/panel"), null), "sid=admin; sid=root", "both, /admin first");
            Expect.equal(j.headerFor(SITE, get("/home"), null), "sid=root", "only the one whose path matches");
        });

        Harness.test("three of one name go longest path first, and other names keep their place", () -> {
            CookieJar j = jar("a=1; Path=/", "sid=root; Path=/", "sid=mid; Path=/x", "sid=deep; Path=/x/y");
            Expect.equal(j.headerFor(SITE, get("/x/y/z"), null), "sid=deep; sid=mid; a=1; sid=root", "longest path first, equal paths as set");
        });

        Harness.test("the same name on another domain is a different cookie", () -> {
            CookieJar j = new CookieJar();
            j.updateFrom(new HttpService("app.example.com", 443, true),
                    new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nSet-Cookie: sid=host\r\nSet-Cookie: sid=wide; Domain=example.com; Path=/\r\nContent-Length: 0\r\n\r\n")));
            String h = j.headerFor(new HttpService("app.example.com", 443, true), get("/"), null);
            Expect.isTrue(h.contains("sid=host") && h.contains("sid=wide"), "both sent: " + h);
        });

        Harness.test("the jar's cookies of a name replace every one of that name on the request, in place", () -> {
            CookieJar j = jar("sid=root; Path=/", "sid=admin; Path=/admin");
            Expect.equal(j.headerFor(SITE, get("/admin"), "x=1; sid=old; y=2; sid=older"), "x=1; sid=admin; sid=root; y=2",
                    "the jar's two stand where the first old one was");
        });

        Harness.test("the request's own cookies are never merged with each other", () -> {
            Expect.equal(new CookieJar().headerFor(SITE, get("/"), "a=1; a=2; flag"), "a=1; a=2; flag", "as written");
        });
    }
}
