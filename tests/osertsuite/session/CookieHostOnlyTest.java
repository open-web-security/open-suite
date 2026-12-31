package osertsuite.session;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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

    private static CookieJar learned(String host, String domain) {
        CookieJar jar = new CookieJar();
        jar.updateFrom(new HttpService(host, 443, true),
                resp("HTTP/1.1 200 OK\nSet-Cookie: sid=learned; Domain=" + domain + "; Path=/\nContent-Length: 0\n\n"));
        return jar;
    }

    private static String header(CookieJar jar, String host) {
        return jar.headerFor(new HttpService(host, 443, true), get("/"), null);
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

        Harness.test("a response cannot set a cookie across a public or private suffix", () -> {
            for (String suffix : new String[] {"co.uk", "github.io", "blogspot.com", "test"}) {
                CookieJar jar = learned("attacker." + suffix, suffix);
                Expect.equal(jar.size(), 0, "rejected Domain=" + suffix);
                Expect.isNull(header(jar, "victim." + suffix), "not offered to an unrelated site");
                Expect.equal(jar.headerFor(new HttpService("victim." + suffix, 443, true), get("/"), "sid=victim; keep=ok"),
                        "sid=victim; keep=ok", "existing request cookie survives");
            }
        });

        Harness.test("stored public-suffix cookies cannot retain broad authority after an upgrade", () -> {
            for (String suffix : new String[] {"co.uk", "github.io", "foo.ck"}) {
                CookieJar jar = new CookieJar();
                jar.set(new Cookie("sid", "old", suffix, "/", false, 0));
                Expect.isNull(header(jar, "victim." + suffix), "stored suffix cannot reach an unrelated site");
                Expect.equal(header(jar, suffix), "sid=old", "exact-host access survives");
            }
            CookieJar explicit = new CookieJar();
            explicit.set(new Cookie("manual", "override", "", "/", false, 0));
            Expect.equal(header(explicit, "any.example"), "manual=override", "explicit empty-domain user override survives");
        });

        Harness.test("wildcard suffixes and their exceptions follow the public-suffix rules", () -> {
            Expect.equal(learned("app.foo.ck", "foo.ck").size(), 0, "*.ck protects foo.ck");
            Expect.equal(learned("app.foo.kawasaki.jp", "foo.kawasaki.jp").size(), 0, "multi-label wildcard");
            Expect.notNull(header(learned("app.www.ck", "www.ck"), "other.www.ck"), "!www.ck remains registrable");
            Expect.notNull(header(learned("app.city.kawasaki.jp", "city.kawasaki.jp"), "other.city.kawasaki.jp"),
                    "a wildcard exception can share cookies below its registrable domain");
            Expect.notNull(header(learned("app.example.test", "example.test"), "other.example.test"),
                    "unknown TLDs use the default single-label suffix");
        });

        Harness.test("an exact suffix host's Domain attribute remains host-only", () -> {
            for (String suffix : new String[] {"co.uk", "github.io", "foo.ck", "test"}) {
                CookieJar jar = learned(suffix, suffix);
                Expect.equal(jar.size(), 1, "exact host can set a cookie");
                Expect.isTrue(jar.all().getFirst().hostOnly, "public suffix is host-only");
                Expect.notNull(header(jar, suffix), "offered back to its host");
                Expect.isNull(header(jar, "child." + suffix), "not offered to a child");
            }
        });

        Harness.test("cookie domains use one canonical DNS form and preserve address literals", () -> {
            CookieJar jar = learned("APP.B\u00dcCHER.example", ".XN--BCHER-KVA.EXAMPLE");
            Expect.equal(jar.all().getFirst().domain, "xn--bcher-kva.example", "stored ASCII domain");
            Expect.notNull(header(jar, "other.b\u00fccher.example"), "Unicode host matches its ASCII cookie domain");
            Expect.notNull(header(jar, "other.xn--bcher-kva.example"), "ASCII host matches the same cookie");
            Expect.equal(learned("app.example.com", "example.com.").size(), 0, "trailing-dot Domain rejected");
            Expect.equal(learned("app.example.com", "..example.com").size(), 0, "multiple leading dots rejected");
            Expect.equal(learned("app.example.com", "other.com").size(), 0, "unrelated domain rejected");
            for (String host : new String[] {"127.0.0.1", "::1", "[::1]"}) {
                CookieJar address = learned(host, host);
                Expect.notNull(header(address, host), "exact address cookie");
                Expect.isTrue(address.all().getFirst().hostOnly, "address cookie is host-only");
            }
        });

        Harness.test("a refresh replaces a restored cookie across equivalent domain spellings", () -> {
            Cookie saved = new Cookie("sid", "old", ".b\u00fccher.example", "/", false, 0);
            SessionManager.State state = new SessionManager.State();
            state.jar = java.util.List.of(saved);
            SessionManager sessions = new SessionManager(null);
            sessions.restore(state);
            CookieJar jar = sessions.jar();
            Expect.equal(header(jar, "app.xn--bcher-kva.example"), "sid=old", "restored Unicode domain matches its ASCII spelling");

            jar.updateFrom(new HttpService("app.xn--bcher-kva.example", 443, true),
                    resp("HTTP/1.1 200 OK\nSet-Cookie: sid=new; Domain=xn--bcher-kva.example; Path=/\nContent-Length: 0\n\n"));
            Expect.equal(jar.size(), 1, "the refresh replaces the restored entry");
            Expect.equal(header(jar, "app.b\u00fccher.example"), "sid=new", "only the refreshed cookie is sent");
            jar.remove(saved);
            Expect.isNull(header(jar, "app.xn--bcher-kva.example"), "either spelling identifies the same entry for removal");
        });

        Harness.test("host-only cookies preserve endpoint identities that cannot be canonicalized losslessly", () -> {
            for (String host : new String[] {"fa\u00df.example", "\u03c2.example", "app.example.", "app_internal.example"}) {
                CookieJar jar = new CookieJar();
                jar.updateFrom(new HttpService(host, 443, true),
                        resp("HTTP/1.1 200 OK\nSet-Cookie: sid=host; Path=/\nContent-Length: 0\n\n"));
                Expect.equal(jar.size(), 1, "host-only cookie retained for " + host);
                Expect.isTrue(jar.all().getFirst().hostOnly, "retains exact scope");
                Expect.equal(header(jar, host), "sid=host", "offered back to its endpoint");
                Expect.isNull(header(jar, "child." + host), "not offered to a child");
            }
            CookieJar deviation = new CookieJar();
            deviation.updateFrom(new HttpService("fa\u00df.example", 443, true),
                    resp("HTTP/1.1 200 OK\nSet-Cookie: sid=host\nContent-Length: 0\n\n"));
            Expect.isNull(header(deviation, "fass.example"), "Unicode deviation is not its IDNA 2003 mapped endpoint");
            Expect.equal(learned("fa\u00df.example", "fass.example").size(), 0, "mapped Domain has no authority");
            Expect.equal(learned("fa\u00df.example", "fa\u00df.example").size(), 0, "lossy Unicode Domain is rejected");
            Expect.equal(learned("app.fa\u00df.example", "fa\u00df.example").size(), 0, "lossy Unicode parent Domain is rejected");
            CookieJar finalSigma = new CookieJar();
            finalSigma.updateFrom(new HttpService("\u03c2.example", 443, true),
                    resp("HTTP/1.1 200 OK\nSet-Cookie: sid=host\nContent-Length: 0\n\n"));
            Expect.isNull(header(finalSigma, "\u03c3.example"), "final sigma is not the IDNA 2003 mapped sigma endpoint");
            Expect.isNull(CookieDomains.canonical("\u03c2.example"), "Unicode case-fold equivalence is not a lossless conversion");
            Expect.isFalse(CookieJar.mayScopeTo("\u03c2.example", "\u03c3.example"), "mapped sigma Domain has no authority");
        });

        Harness.test("a suffix list written with Windows line endings is read, and the runtime's own list is there", () -> {
            Path crlf = null;
            try {
                crlf = Files.createTempFile("crlf-suffixes-", ".dat");
                try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(crlf))) {
                    zip.putNextEntry(new ZipEntry("uk"));
                    zip.write("\u0000uk\r\n\u0000co.uk\r\n".getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
                CookieDomains.Rules r = CookieDomains.load(crlf);
                Expect.isTrue(r.available(), "read whatever the line endings");
                Expect.isTrue(r.publicSuffix("co.uk"), "co.uk is a suffix");
                Expect.isFalse(r.publicSuffix("example.co.uk"), "example.co.uk is not");
                Expect.isFalse(CookieDomains.publicSuffix("example.com"), "the list this runtime ships is found and read");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally {
                try { if (crlf != null) Files.deleteIfExists(crlf); } catch (Exception e) { throw new RuntimeException(e); }
            }
        });

        Harness.test("unavailable or malformed suffix data cannot broaden cookie scope", () -> {
            Path missing = null, malformed = null;
            try {
                missing = Files.createTempFile("missing-suffixes-", ".dat");
                Files.delete(missing);
                Expect.isTrue(CookieDomains.load(missing).publicSuffix("example.com"), "missing data fails closed");
                malformed = Files.createTempFile("bad-suffixes-", ".dat");
                try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(malformed))) {
                    zip.putNextEntry(new ZipEntry("com"));
                    zip.write("\u0000com\nunknown-format\n".getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
                Expect.isTrue(CookieDomains.load(malformed).publicSuffix("example.com"), "partly read data fails closed");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally {
                try { if (missing != null) Files.deleteIfExists(missing); if (malformed != null) Files.deleteIfExists(malformed); }
                catch (Exception e) { throw new RuntimeException(e); }
            }
        });
    }
}
