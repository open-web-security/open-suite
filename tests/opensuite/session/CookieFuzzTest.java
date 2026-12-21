package opensuite.session;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.fuzz.SeedsAccess;
import opensuite.testkit.Fuzz;
import opensuite.testkit.Harness;

/** The cookies a server sets, and the cookie header the jar then builds. */
public final class CookieFuzzTest {

    public void run() {
        Harness.suite("fuzz: the cookies a server sets");

        final HttpMessage[] requests = {new HttpMessage(SeedsAccess.requests().get(0)), new HttpMessage(SeedsAccess.requests().get(1))};

        Harness.test("a response's cookies are kept, and offered back, without a throw, a hang or an over-large allocation", () ->
            Fuzz.target("cookie-jar", SeedsAccess.pages(), Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                CookieJar jar = new CookieJar();
                HttpService svc = new HttpService("www.example.com", 443, true);
                HttpMessage resp = new HttpMessage(input);
                jar.updateFrom(svc, resp);
                jar.updateFrom(svc, resp);
                for (HttpMessage req : requests) {
                    jar.headerFor(svc, req, req.header("Cookie"));
                    jar.headerFor(new HttpService("api.example.com", 80, false), req, null);
                }
                jar.all();
            }));
    }
}
