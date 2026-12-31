package osertsuite.session;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** What a server can put in the jar: a bounded number, of a bounded size, with no control characters. */
public final class CookieJarLimitsTest {

    private static HttpMessage resp(String... setCookies) {
        StringBuilder sb = new StringBuilder("HTTP/1.1 200 OK\r\n");
        for (String c : setCookies) sb.append("Set-Cookie: ").append(c).append("\r\n");
        return new HttpMessage(Bytes.bytes(sb.append("Content-Length: 0\r\n\r\n").toString()));
    }

    public void run() {
        Harness.suite("cookie jar limits");
        HttpService svc = new HttpService("a.example.com", 443, true);

        Harness.test("one host cannot hold more cookies than the per-host limit, and the oldest give way", () -> {
            CookieJar jar = new CookieJar();
            String[] many = new String[CookieJar.MOST_PER_HOST + 30];
            for (int i = 0; i < many.length; i++) many[i] = "c" + i + "=v";
            jar.updateFrom(svc, resp(many));
            Expect.equal(jar.size(), CookieJar.MOST_PER_HOST, "the limit");
            boolean oldestGone = true, newestKept = false;
            for (Cookie c : jar.all()) { if (c.name.equals("c0")) oldestGone = false; if (c.name.equals("c" + (many.length - 1))) newestKept = true; }
            Expect.isTrue(oldestGone, "the oldest was dropped");
            Expect.isTrue(newestKept, "the newest was kept");
        });

        Harness.test("a cookie set again replaces itself and takes no room", () -> {
            CookieJar jar = new CookieJar();
            for (int i = 0; i < 500; i++) jar.updateFrom(svc, resp("sid=" + i));
            Expect.equal(jar.size(), 1, "one cookie");
        });

        Harness.test("the jar as a whole stops at its limit", () -> {
            CookieJar jar = new CookieJar();
            for (int i = 0; i < CookieJar.MOST_TOTAL + 200; i++) jar.set(new Cookie("n", "v", "h" + i + ".example", "/", false, 0));
            Expect.equal(jar.size(), CookieJar.MOST_TOTAL, "the limit");
        });

        Harness.test("a cookie over the size limit, or with a control character in it, is refused", () -> {
            CookieJar jar = new CookieJar();
            jar.updateFrom(svc, resp("big=" + "x".repeat(CookieJar.MOST_BYTES)));
            Expect.equal(jar.size(), 0, "too big");
            jar.updateFrom(svc, resp("ok=" + "x".repeat(CookieJar.MOST_BYTES - 10)));
            Expect.equal(jar.size(), 1, "just inside");
            jar.set(new Cookie("a\rb", "v", "h.example", "/", false, 0));
            jar.set(new Cookie("a", "v\r\nX-Evil: 1", "h.example", "/", false, 0));
            jar.set(new Cookie("a", "v", "h.example", "/p\nq", false, 0));
            Expect.equal(jar.size(), 1, "control characters refused");
        });

        Harness.test("the Cookie header built from the jar cannot carry a line break", () -> {
            CookieJar jar = new CookieJar();
            jar.updateFrom(svc, new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nSet-Cookie: a=b\rX-Evil: 1\r\nContent-Length: 0\r\n\r\n")));
            String header = jar.headerFor(svc, new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: a.example.com\r\n\r\n")), null);
            Expect.isTrue(header == null || (!header.contains("\r") && !header.contains("\n")), "header: " + header);
        });
    }
}
