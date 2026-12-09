package opensuite.engine;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;


/** Tests the life of a scan's bearer token: fetched, used, refreshed near its end, given up on after three failures. */
public final class TokenSessionTest {

    /** A source that hands out numbered tokens, or fails on demand. */
    private static final class Fake implements TokenSource {
        int calls;
        boolean fail;
        long lifetimeMs = 100_000;
        @Override public Token fetch() throws Exception {
            calls++;
            if (fail) throw new Exception("token request failed: HTTP 500");
            return new Token("t" + calls, now[0] + lifetimeMs);
        }
        @Override public String describe() { return "OAuth2 client test"; }
    }

    private static final long[] now = {1_000_000};

    private static TokenSession session(Fake f) { now[0] = 1_000_000; return new TokenSession(f, () -> now[0]); }

    public void run() {
        Harness.suite("Scan bearer token");

        Harness.test("start fetches a token and gives it as an Authorization header for every site", () -> {
            Fake f = new Fake();
            TokenSession s = session(f);
            try { s.start(); } catch (Exception e) { throw new RuntimeException(e); }
            ScanAuth.Header h = s.header();
            Expect.equal(h.name(), "Authorization", "header name");
            Expect.equal(h.value(), "Bearer t1", "header value");
            Expect.equal(h.site(), "", "every site");
        });

        Harness.test("start throws when the first request fails", () -> {
            Fake f = new Fake();
            f.fail = true;
            boolean threw = false;
            try { session(f).start(); } catch (Exception e) { threw = true; }
            Expect.isTrue(threw, "no scan with a token it could not get");
        });

        Harness.test("a token is not due until 30 s before it ends", () -> {
            Fake f = new Fake();
            TokenSession s = session(f);
            try { s.start(); } catch (Exception e) { throw new RuntimeException(e); }
            now[0] += 69_000;
            Expect.isFalse(s.due(), "31 s left");
            now[0] += 2_000;
            Expect.isTrue(s.due(), "29 s left");
        });

        Harness.test("refresh swaps in a new token and clears the failures", () -> {
            Fake f = new Fake();
            TokenSession s = session(f);
            try { s.start(); } catch (Exception e) { throw new RuntimeException(e); }
            f.fail = true;
            Expect.isFalse(s.refresh(), "fails");
            f.fail = false;
            Expect.isTrue(s.refresh(), "works");
            Expect.equal(s.header().value(), "Bearer t3", "new token");
            Expect.isFalse(s.exhausted(), "failures cleared");
        });

        Harness.test("a failed renewal is not tried again for 5 s", () -> {
            Fake f = new Fake();
            TokenSession s = session(f);
            try { s.start(); } catch (Exception e) { throw new RuntimeException(e); }
            now[0] += 80_000;
            f.fail = true;
            Expect.isTrue(s.due(), "due");
            s.refresh();
            Expect.isFalse(s.due(), "just failed");
            now[0] += 5_000;
            Expect.isTrue(s.due(), "5 s later");
        });

        Harness.test("three failed renewals do not give up while the old token still works", () -> {
            Fake f = new Fake();
            TokenSession s = session(f);
            try { s.start(); } catch (Exception e) { throw new RuntimeException(e); }
            now[0] += 80_000;                       // 20 s left
            f.fail = true;
            s.refresh(); s.refresh(); s.refresh();
            Expect.isFalse(s.exhausted(), "20 s of token left");
            Expect.equal(s.header().value(), "Bearer t1", "old token kept");
            now[0] += 21_000;
            Expect.isTrue(s.exhausted(), "three failures and the token has run out");
            Expect.isTrue(s.error().contains("HTTP 500"), "says why");
        });
    }
}
