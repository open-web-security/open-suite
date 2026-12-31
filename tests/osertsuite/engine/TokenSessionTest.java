package osertsuite.engine;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** Tests the life of a scan's bearer token: fetched, used, renewed near its end, lost only once it has run out. */
public final class TokenSessionTest {

    /** A source that hands out numbered tokens, or fails on demand. */
    private static final class Fake implements TokenSource {
        int calls;
        boolean fail;
        @Override public Token fetch() throws Exception {
            calls++;
            if (fail) throw new Exception("token request failed: HTTP 500");
            return new Token("t" + calls, now[0] + 100_000);
        }
        @Override public String describe() { return "OAuth2 client test"; }
    }

    private static final long[] now = {1_000_000};

    private static TokenSession started(Fake f) {
        now[0] = 1_000_000;
        TokenSession s = new TokenSession(f, () -> now[0]);
        try { s.start(); } catch (Exception e) { throw new RuntimeException(e); }
        return s;
    }

    public void run() {
        Harness.suite("Scan bearer token");

        Harness.test("start fetches a token and gives it as an Authorization header for every site", () -> {
            ScanAuth.Header h = started(new Fake()).header();
            Expect.equal(h.name(), "Authorization", "header name");
            Expect.equal(h.value(), "Bearer t1", "header value");
            Expect.equal(h.site(), "", "every site");
        });

        Harness.test("start throws when the first request fails", () -> {
            Fake f = new Fake();
            f.fail = true;
            boolean threw = false;
            try { new TokenSession(f).start(); } catch (Exception e) { threw = true; }
            Expect.isTrue(threw, "no scan with a token it could not get");
        });

        Harness.test("a token is not due until 30 s before it ends", () -> {
            TokenSession s = started(new Fake());
            now[0] += 69_000;
            Expect.isFalse(s.due(), "31 s left");
            now[0] += 2_000;
            Expect.isTrue(s.due(), "29 s left");
        });

        Harness.test("a renewal swaps in a new token, and a failed one is not repeated for 5 s", () -> {
            Fake f = new Fake();
            TokenSession s = started(f);
            now[0] += 80_000;
            f.fail = true;
            Expect.isFalse(s.refresh(), "fails");
            Expect.isFalse(s.due(), "just failed");
            now[0] += 5_000;
            Expect.isTrue(s.due(), "5 s later");
            f.fail = false;
            Expect.isTrue(s.refresh(), "works");
            Expect.equal(s.header().value(), "Bearer t3", "new token");
            Expect.isFalse(s.exhausted(), "failure forgotten");
        });

        Harness.test("a failing renewal keeps the old token and loses the session only once it has run out", () -> {
            Fake f = new Fake();
            TokenSession s = started(f);
            now[0] += 80_000;                       // 20 s left
            f.fail = true;
            s.refresh();
            Expect.isFalse(s.exhausted(), "20 s of token left");
            Expect.equal(s.header().value(), "Bearer t1", "old token kept");
            now[0] += 21_000;
            Expect.isTrue(s.exhausted(), "failed and run out");
            Expect.isTrue(s.error().contains("HTTP 500"), "says why");
        });
    }
}
