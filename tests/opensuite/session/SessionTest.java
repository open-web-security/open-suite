package opensuite.session;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/**
 * Tests the session-handling engine headless: the cookie jar's parsing and
 * matching, value extraction, rule scoping and triggers, and the manager's
 * learn-cookies / re-authenticate-and-retry decision.
 */
public final class SessionTest {

    private static HttpMessage resp(String raw) { return new HttpMessage(Bytes.bytes(raw.replace("\n", "\r\n"))); }
    private static HttpMessage get(String path, String host) {
        return new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n"));
    }

    public void run() {
        Harness.suite("session handling");

        Harness.test("Set-Cookie headers are learned and offered back on matching requests", () -> {
            CookieJar jar = new CookieJar();
            HttpService svc = new HttpService("example.com", 443, true);
            jar.updateFrom(svc, resp("HTTP/1.1 200 OK\nSet-Cookie: sid=abc; Path=/\n"
                    + "Set-Cookie: theme=dark; Domain=example.com\nContent-Length: 0\n\n"));
            Expect.equal(jar.size(), 2, "cookies learned");
            String h = jar.headerFor(svc, get("/", "example.com"), null);
            Expect.isTrue(h.contains("sid=abc"), "sid offered");
            Expect.isTrue(h.contains("theme=dark"), "theme offered");
        });

        Harness.test("secure cookies are withheld from plain http", () -> {
            CookieJar jar = new CookieJar();
            jar.set(new Cookie("sid", "abc", "example.com", "/", true, 0));
            Expect.isNull(jar.headerFor(new HttpService("example.com", 80, false), get("/", "example.com"), null),
                    "no cookie over http");
            Expect.notNull(jar.headerFor(new HttpService("example.com", 443, true), get("/", "example.com"), null),
                    "cookie over https");
        });

        Harness.test("path-scoped cookies only match under their path", () -> {
            CookieJar jar = new CookieJar();
            jar.set(new Cookie("adm", "1", "example.com", "/admin", false, 0));
            HttpService svc = new HttpService("example.com", 80, false);
            Expect.isNull(jar.headerFor(svc, get("/public", "example.com"), null), "not on /public");
            Expect.notNull(jar.headerFor(svc, get("/admin/panel", "example.com"), null), "on /admin/panel");
        });

        Harness.test("the jar wins over a cookie already on the request", () -> {
            CookieJar jar = new CookieJar();
            jar.set(new Cookie("sid", "fresh", "example.com", "/", false, 0));
            String h = jar.headerFor(new HttpService("example.com", 80, false), get("/", "example.com"), "sid=stale; other=keep");
            Expect.isTrue(h.contains("sid=fresh"), "jar value used");
            Expect.isTrue(h.contains("other=keep"), "unrelated cookie preserved");
        });

        Harness.test("extraction reads regex, header and cookie sources", () -> {
            CookieJar jar = new CookieJar();
            jar.set(new Cookie("auth", "tok123", "example.com", "/", false, 0));
            HttpMessage r = resp("HTTP/1.1 200 OK\nX-CSRF: hdrtok\nContent-Length: 34\n\n<input name=csrf value=\"body-tok\">");
            Expect.equal(new Extraction("c", Extraction.From.REGEX, "value=\"([^\"]+)\"").extract(r, jar), "body-tok", "regex group");
            Expect.equal(new Extraction("h", Extraction.From.HEADER, "X-CSRF").extract(r, jar), "hdrtok", "header");
            Expect.equal(new Extraction("k", Extraction.From.COOKIE, "auth").extract(r, jar), "tok123", "cookie");
        });

        Harness.test("rule scoping matches host globs and tools", () -> {
            SessionRule r = new SessionRule();
            r.hostPattern = "*.example.com";
            r.tools.add("repeater");
            Expect.isTrue(r.appliesTo("repeater", new HttpService("app.example.com", 443, true)), "subdomain + tool");
            Expect.isFalse(r.appliesTo("intruder", new HttpService("app.example.com", 443, true)), "wrong tool");
            Expect.isFalse(r.appliesTo("repeater", new HttpService("other.org", 443, true)), "wrong host");
        });

        Harness.test("status and content triggers fire on the right responses", () -> {
            SessionRule r = new SessionRule();
            r.macroName = "login";
            r.trigger = SessionRule.Trigger.STATUS;
            r.triggerValue = "401,403";
            Expect.isTrue(r.triggered(resp("HTTP/1.1 401 Unauthorized\nContent-Length: 0\n\n")), "401 fires");
            Expect.isFalse(r.triggered(resp("HTTP/1.1 200 OK\nContent-Length: 0\n\n")), "200 does not");
            r.trigger = SessionRule.Trigger.CONTAINS;
            r.triggerValue = "Please log in";
            Expect.isTrue(r.triggered(resp("HTTP/1.1 200 OK\nContent-Length: 11\n\nPlease log in")), "body text fires");
        });

        Harness.test("the manager learns cookies and asks for a retry only when a rule triggers", () -> {
            SessionManager sm = new SessionManager(null);
            SessionRule r = new SessionRule();
            r.name = "reauth";
            r.hostPattern = "example.com";
            r.macroName = "login";
            r.trigger = SessionRule.Trigger.STATUS;
            r.triggerValue = "401";
            sm.rules().add(r);
            sm.macros().add(new Macro("login")); // empty: re-run does no network in the test

            HttpService svc = new HttpService("example.com", 443, true);
            HttpMessage req = get("/", "example.com");
            boolean retry = sm.afterResponse("repeater", svc, req,
                    resp("HTTP/1.1 401 Unauthorized\nSet-Cookie: sid=learned; Path=/\nContent-Length: 0\n\n"));
            Expect.isTrue(retry, "401 asks for a retry");
            Expect.isTrue(sm.jar().size() >= 1, "cookie learned from the response");

            boolean noRetry = sm.afterResponse("repeater", svc, req, resp("HTTP/1.1 200 OK\nContent-Length: 0\n\n"));
            Expect.isFalse(noRetry, "200 does not retry");
        });

        Harness.test("a rule's authentication is applied after the cookies, replaces what the request had, and never shows its secret in the trace", () -> {
            SessionManager sm = new SessionManager(null);
            sm.setTracing(true);
            SessionRule basic = new SessionRule();
            basic.hostPattern = "example.com"; basic.useCookieJar = false;
            basic.auth = SessionRule.Auth.BASIC; basic.authUser = "bob"; basic.authSecret = "s3cret";
            sm.rules().add(basic);
            HttpService svc = new HttpService("example.com", 80, false);
            HttpMessage req = get("/", "example.com");
            req.setHeader("Authorization", "Bearer old");
            sm.beforeSend("repeater", svc, req);
            Expect.equal(req.header("Authorization"), "Basic Ym9iOnMzY3JldA==", "Basic, replacing the old one");
            Expect.equal(req.headerText().split("(?i)authorization:", -1).length, 2, "one Authorization header");
            // A later rule overrides an earlier one.
            SessionRule bearer = new SessionRule();
            bearer.useCookieJar = false; bearer.auth = SessionRule.Auth.BEARER; bearer.authSecret = " tok123 ";
            sm.rules().add(bearer);
            HttpMessage again = get("/", "example.com");
            sm.beforeSend("repeater", svc, again);
            Expect.equal(again.header("Authorization"), "Bearer tok123", "the later rule wins");
            for (SessionManager.Trace t : sm.trace()) Expect.isFalse(t.action().contains("s3cret") || t.action().contains("tok123"), "no secret in the trace: " + t.action());
            HttpMessage other = get("/", "other.org");
            sm.beforeSend("repeater", new HttpService("other.org", 80, false), other);
            Expect.equal(other.header("Authorization"), "Bearer tok123", "a host only the second rule covers");
        });

        Harness.test("an API key goes in a header or the query, replaces its own earlier value, and leaves the other parameters as written", () -> {
            Expect.equal(Authentication.withParameter("/a?x=1&api_key=old&y=%20z", "api_key", "k 1&2"), "/a?x=1&y=%20z&api_key=k%201%262", "replaced and encoded");
            Expect.equal(Authentication.withParameter("/a", "k", "v"), "/a?k=v", "none before");
            Expect.equal(Authentication.withParameter("/a?%6B=1", "k", "v"), "/a?k=v", "the same name, encoded");
            SessionManager sm = new SessionManager(null);
            SessionRule r = new SessionRule();
            r.useCookieJar = false; r.auth = SessionRule.Auth.API_KEY_HEADER; r.authName = "X-API-Key"; r.authSecret = "abc";
            sm.rules().add(r);
            HttpMessage req = get("/p?q=1", "example.com");
            sm.beforeSend("repeater", new HttpService("example.com", 80, false), req);
            Expect.equal(req.header("X-API-Key"), "abc", "header");
            Expect.equal(java.util.Arrays.asList(sm.credentialHeaders()), java.util.List.of("X-API-Key"), "the redirect strip knows it");
            r.auth = SessionRule.Auth.API_KEY_QUERY; r.authName = "api_key";
            HttpMessage q = get("/p?q=1", "example.com");
            sm.beforeSend("repeater", new HttpService("example.com", 80, false), q);
            Expect.equal(q.requestTarget(), "/p?q=1&api_key=abc", "query");
        });

        Harness.test("credentials that are incomplete, hold a line break, or come from an old project are not applied", () -> {
            SessionManager sm = new SessionManager(null);
            SessionRule r = new SessionRule();
            r.useCookieJar = false; r.auth = SessionRule.Auth.BEARER; r.authSecret = "a\r\nX-Evil: 1";
            sm.rules().add(r);
            HttpMessage req = get("/", "example.com");
            sm.beforeSend("repeater", new HttpService("example.com", 80, false), req);
            Expect.isNull(req.header("Authorization"), "no header injection");
            Expect.isNull(req.header("X-Evil"), "nothing smuggled");
            r.auth = null; r.authSecret = null; r.authName = null; r.authUser = null;   // as read from a project saved before this existed
            sm.beforeSend("repeater", new HttpService("example.com", 80, false), get("/", "example.com"));
            Expect.equal(r.auth(), SessionRule.Auth.NONE, "no authentication");
            Expect.isNull(SessionPanel.authProblem(SessionRule.Auth.NONE, "", "", ""), "None needs nothing");
            Expect.isTrue(SessionPanel.authProblem(SessionRule.Auth.BASIC, "", "x", "") != null, "Basic needs a user");
            Expect.isTrue(SessionPanel.authProblem(SessionRule.Auth.API_KEY_QUERY, "", "x", " ") != null, "a key needs a name");
            Expect.isNull(SessionPanel.authProblem(SessionRule.Auth.BEARER, "", "t", ""), "a token alone is enough");
        });

        Harness.test("AWS Signature V4 matches Amazon's published get-vanilla and post-vanilla vectors, and a second signing replaces the first", () -> {
            HttpService svc = new HttpService("example.amazonaws.com", 443, true);
            RequestSigner.Credentials c = new RequestSigner.Credentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "", "", "us-east-1", "service");
            java.time.Instant at = java.time.Instant.parse("2015-08-30T12:36:00Z");
            HttpMessage req = get("/", "example.amazonaws.com");
            RequestSigner.aws(req, svc, c, at);
            Expect.equal(req.header("Authorization"), "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=host;x-amz-date, "
                    + "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31", "get-vanilla");
            Expect.equal(req.header("X-Amz-Date"), "20150830T123600Z", "the date header");
            RequestSigner.aws(req, svc, c, at);
            Expect.equal(req.headerText().split("(?i)authorization:", -1).length, 2, "signed twice, one Authorization");
            HttpMessage post = new HttpMessage(Bytes.bytes("POST / HTTP/1.1\r\nHost: example.amazonaws.com\r\n\r\n"));
            RequestSigner.aws(post, svc, c, at);
            Expect.isTrue(post.header("Authorization").endsWith("Signature=5da7c1a2acd57cee7505fc6676e4e544621c30862966e37dddb68e92efbe5d6b"), "post-vanilla");
            HttpMessage withBody = new HttpMessage(Bytes.bytes("POST /a%20b?z=2&a=1 HTTP/1.1\r\nHost: example.amazonaws.com\r\nContent-Type: text/plain\r\nContent-Length: 2\r\n\r\nhi"));
            RequestSigner.aws(withBody, svc, c, at);
            Expect.isTrue(withBody.header("Authorization").contains("SignedHeaders=content-type;host;x-amz-date"), "a content type is signed");
            RequestSigner.Credentials s3 = new RequestSigner.Credentials("AKID", "sk", "tok", "", "eu-west-1", "s3");
            HttpMessage bucket = get("/k", "example.amazonaws.com");
            RequestSigner.aws(bucket, svc, s3, at);
            Expect.equal(bucket.header("X-Amz-Security-Token"), "tok", "session token sent");
            Expect.isTrue(bucket.header("X-Amz-Content-Sha256") != null, "S3 body hash sent");
            Expect.isTrue(bucket.header("Authorization").contains("SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token"), "S3 and token headers signed");
        });

        Harness.test("OAuth 1.0a matches the published HMAC-SHA1 example, folds the body in only for a form, and SHA-256 differs", () -> {
            HttpService svc = new HttpService("api.twitter.com", 443, true);
            RequestSigner.Credentials c = new RequestSigner.Credentials("xvz1evFS4wEEPTGEFPHBog", "kAcSOqF21Fu85e7zjz7ZN2U4ZRhfV3WpwPAoE3Z7kBw",
                    "370773112-GmHxMAgYyLbNEtIKZeRNFsMKPR9EyMZeS9weJAEb", "LswwdoUaIvS8ltyTt5jkRh4J50vUPVVHtR2YPi5kE", "", "");
            java.time.Instant at = java.time.Instant.ofEpochSecond(1318622958L);
            String nonce = "kYjzVBB8Y0ZFabxSWbWovY3uYSQ2pTgmZeNu2VS4cg";
            String body = "status=Hello%20Ladies%20%2B%20Gentlemen%2C%20a%20signed%20OAuth%20request%21";
            HttpMessage req = new HttpMessage(Bytes.bytes("POST /1.1/statuses/update.json?include_entities=true HTTP/1.1\r\nHost: api.twitter.com\r\n"
                    + "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: " + body.length() + "\r\nAuthorization: OAuth old\r\n\r\n" + body));
            RequestSigner.oauth1(req, svc, c, false, at, nonce);
            Expect.isTrue(req.header("Authorization").contains("oauth_signature=\"hCtSmYh%2BiHYCEqBWrE7C7hYmtUk%3D\""), "the published signature");
            Expect.equal(req.headerText().split("(?i)authorization:", -1).length, 2, "the old Authorization is replaced");
            HttpMessage json = new HttpMessage(Bytes.bytes("POST /1.1/statuses/update.json?include_entities=true HTTP/1.1\r\nHost: api.twitter.com\r\n"
                    + "Content-Type: application/json\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
            RequestSigner.oauth1(json, svc, c, false, at, nonce);
            Expect.isTrue(!json.header("Authorization").contains("hCtSmYh"), "a non-form body is not part of the signature");
            RequestSigner.oauth1(req, svc, c, true, at, nonce);
            Expect.isTrue(req.header("Authorization").contains("oauth_signature_method=\"HMAC-SHA256\""), "the SHA-256 method");
            Expect.isTrue(!req.header("Authorization").contains("hCtSmYh"), "a different signature");
        });

        Harness.test("a rule that signs is traced without its secret, skips a missing field, and sends the security token only to its own host", () -> {
            SessionManager sm = new SessionManager(null);
            sm.setTracing(true);
            SessionRule r = new SessionRule();
            r.hostPattern = "amazonaws.com"; r.useCookieJar = false; r.sign = SessionRule.Sign.AWS_SIGV4;
            r.signKey = "AKID"; r.signSecret = "topsecret"; r.signRegion = "us-east-1"; r.signService = "s3"; r.signToken = "sessiontok";
            sm.rules().add(r);
            HttpService svc = new HttpService("example.amazonaws.com", 443, true);
            HttpMessage req = get("/", "example.amazonaws.com");
            sm.beforeSend("repeater", svc, req);
            Expect.isTrue(req.header("Authorization").contains("Credential=AKID/"), "signed through the rule");
            for (SessionManager.Trace tr : sm.trace()) Expect.isFalse(tr.action().contains("topsecret") || tr.action().contains("sessiontok"), "no secret in the trace");
            Expect.isTrue(java.util.Arrays.asList(sm.credentialHeaders()).contains("X-Amz-Security-Token"), "the token is stripped on a cross-origin redirect");
            r.signService = "";
            HttpMessage no = get("/", "example.amazonaws.com");
            sm.beforeSend("repeater", svc, no);
            Expect.isNull(no.header("Authorization"), "not signed with the service missing");
            r.sign = SessionRule.Sign.OAUTH1; r.signKey = "ck"; r.signSecret = "cs"; r.signToken = ""; r.signTokenSecret = "";
            HttpMessage o = get("/", "example.amazonaws.com");
            sm.beforeSend("repeater", svc, o);
            Expect.isTrue(o.header("Authorization").contains("OAuth oauth_consumer_key=\"ck\""), "OAuth through the rule");
            Expect.isNull(SessionPanel.signProblem(SessionRule.Sign.AWS_SIGV4, "k", "s", "us-east-1", "s3", "", ""), "AWS complete");
            Expect.isTrue(SessionPanel.signProblem(SessionRule.Sign.AWS_SIGV4, "k", "s", "", "s3", "", "") != null, "AWS needs a region");
            Expect.isTrue(SessionPanel.signProblem(SessionRule.Sign.OAUTH1, "", "s", "", "", "", "") != null, "OAuth needs a consumer key");
            Expect.isTrue(SessionPanel.signProblem(SessionRule.Sign.OAUTH1, "k", "s", "", "", "t\nX: y", "") != null, "no line break in a token");
            Expect.isNull(SessionPanel.signProblem(SessionRule.Sign.NONE, "", "", "", "", "", ""), "None needs nothing");
        });

        Harness.test("a rule can both authenticate and sign, and the signature covers the credential it added", () -> {
            SessionManager sm = new SessionManager(null);
            SessionRule r = new SessionRule();
            r.useCookieJar = false;
            r.auth = SessionRule.Auth.API_KEY_HEADER; r.authName = "X-Api-Key"; r.authSecret = "k1";
            r.sign = SessionRule.Sign.AWS_SIGV4; r.signKey = "AKID"; r.signSecret = "sk"; r.signRegion = "eu-west-1"; r.signService = "execute-api";
            sm.rules().add(r);
            HttpService svc = new HttpService("api.example.com", 443, true);
            HttpMessage req = get("/", "api.example.com");
            sm.beforeSend("repeater", svc, req);
            Expect.equal(req.header("X-Api-Key"), "k1", "the key was added");
            Expect.isTrue(req.header("Authorization").startsWith("AWS4-HMAC-SHA256 Credential=AKID/"), "and the request signed");
            r.sign = null; r.signKey = null; r.signSecret = null; r.signRegion = null; r.signService = null; r.signToken = null; r.signTokenSecret = null;
            HttpMessage old = get("/", "api.example.com");
            sm.beforeSend("repeater", svc, old);
            Expect.equal(r.sign(), SessionRule.Sign.NONE, "a project saved before signing existed signs nothing");
            Expect.isNull(old.header("Authorization"), "no signature");
        });

        Harness.test("a rule that may run a macro and send again is what makes a response unfit to be handed on as it is read", () -> {
            SessionManager sm = new SessionManager(null);
            HttpService svc = new HttpService("example.com", 80, false);
            Expect.isFalse(sm.mayRetry("proxy", svc), "no rules");
            SessionRule r = new SessionRule();
            r.hostPattern = "example.com";
            sm.rules().add(r);
            Expect.isTrue(r.macroName == null || r.macroName.isBlank(), "a fresh rule runs no macro");
            Expect.isFalse(sm.mayRetry("proxy", svc), "a rule with no macro cannot send again");
            r.macroName = "login";
            Expect.isTrue(sm.mayRetry("proxy", svc), "one with a macro and a trigger may");
            Expect.isFalse(sm.mayRetry("proxy", new HttpService("other.org", 80, false)), "not for a host it does not cover");
            r.trigger = SessionRule.Trigger.NONE;
            Expect.isFalse(sm.mayRetry("proxy", svc), "not with no trigger");
            r.trigger = SessionRule.Trigger.STATUS;
            r.enabled = false;
            Expect.isFalse(sm.mayRetry("proxy", svc), "not when switched off");
        });

        Harness.test("beforeSend applies jar cookies when a rule governs the request", () -> {
            SessionManager sm = new SessionManager(null);
            SessionRule r = new SessionRule();
            r.hostPattern = "example.com";
            r.useCookieJar = true;
            sm.rules().add(r);
            sm.jar().set(new Cookie("sid", "abc", "example.com", "/", false, 0));

            HttpMessage req = get("/", "example.com");
            sm.beforeSend("repeater", new HttpService("example.com", 80, false), req);
            Expect.isTrue(req.header("Cookie") != null && req.header("Cookie").contains("sid=abc"), "cookie applied");

            HttpMessage untouched = get("/", "other.org");
            sm.beforeSend("repeater", new HttpService("other.org", 80, false), untouched);
            Expect.isNull(untouched.header("Cookie"), "no cookie for an unmatched host");
        });
    }
}
