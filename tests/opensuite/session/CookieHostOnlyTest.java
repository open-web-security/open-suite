package opensuite.session;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/**
 * Where a learned cookie may be sent. A Set-Cookie with no Domain attribute is
 * host-only (RFC 6265 5.3) and belongs to the host that set it alone; one with
 * a Domain attribute reaches that domain's subdomains and nothing else.
 */
public final class CookieHostOnlyTest {

    private static HttpMessage resp(String raw) { return new HttpMessage(Bytes.bytes(raw.replace("\n", "\r\n"))); }
    private static HttpMessage get(String path) {
        return new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: example.com\r\n\r\n"));
    }

    public void run() {
        Harness.suite("cookie jar scope");

        Harness.test("a cookie set without Domain is not sent to a subdomain", () -> {
            CookieJar jar = new CookieJar();
            jar.updateFrom(new HttpService("example.com", 443, true),
                    resp("HTTP/1.1 200 OK\nSet-Cookie: sid=abc; Path=/\nContent-Length: 0\n\n"));
            Expect.notNull(jar.headerFor(new HttpService("example.com", 443, true), get("/"), null),
                    "offered back to the host that set it");
            Expect.isNull(jar.headerFor(new HttpService("api.example.com", 443, true), get("/"), null),
                    "not offered to a subdomain");
        });

        Harness.test("a cookie set with Domain reaches that domain and its subdomains", () -> {
            CookieJar jar = new CookieJar();
            jar.updateFrom(new HttpService("example.com", 443, true),
                    resp("HTTP/1.1 200 OK\nSet-Cookie: theme=dark; Domain=example.com; Path=/\nContent-Length: 0\n\n"));
            Expect.notNull(jar.headerFor(new HttpService("api.example.com", 443, true), get("/"), null),
                    "offered to a subdomain of the named domain");
            Expect.notNull(jar.headerFor(new HttpService("example.com", 443, true), get("/"), null),
                    "offered to the named domain itself");
            Expect.isNull(jar.headerFor(new HttpService("other.org", 443, true), get("/"), null),
                    "not offered to another host");
        });

        Harness.test("a host-only cookie set by a subdomain is not sent to the parent", () -> {
            CookieJar jar = new CookieJar();
            jar.updateFrom(new HttpService("api.example.com", 443, true),
                    resp("HTTP/1.1 200 OK\nSet-Cookie: sid=abc; Path=/\nContent-Length: 0\n\n"));
            Expect.notNull(jar.headerFor(new HttpService("api.example.com", 443, true), get("/"), null),
                    "offered back to the subdomain");
            Expect.isNull(jar.headerFor(new HttpService("example.com", 443, true), get("/"), null),
                    "not offered to the parent");
        });
    }
}
