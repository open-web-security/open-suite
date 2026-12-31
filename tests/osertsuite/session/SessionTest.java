package osertsuite.session;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import java.util.Arrays;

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
            RequestSignature.Credentials c = new RequestSignature.Credentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "", "", "us-east-1", "service");
            java.time.Instant at = java.time.Instant.parse("2015-08-30T12:36:00Z");
            HttpMessage req = get("/", "example.amazonaws.com");
            new AwsSigV4Signature().sign(req, svc, c, at, "");
            Expect.equal(req.header("Authorization"), "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=host;x-amz-date, "
                    + "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31", "get-vanilla");
            Expect.equal(req.header("X-Amz-Date"), "20150830T123600Z", "the date header");
            new AwsSigV4Signature().sign(req, svc, c, at, "");
            Expect.equal(req.headerText().split("(?i)authorization:", -1).length, 2, "signed twice, one Authorization");
            HttpMessage post = new HttpMessage(Bytes.bytes("POST / HTTP/1.1\r\nHost: example.amazonaws.com\r\n\r\n"));
            new AwsSigV4Signature().sign(post, svc, c, at, "");
            Expect.isTrue(post.header("Authorization").endsWith("Signature=5da7c1a2acd57cee7505fc6676e4e544621c30862966e37dddb68e92efbe5d6b"), "post-vanilla");
            HttpMessage withBody = new HttpMessage(Bytes.bytes("POST /a%20b?z=2&a=1 HTTP/1.1\r\nHost: example.amazonaws.com\r\nContent-Type: text/plain\r\nContent-Length: 2\r\n\r\nhi"));
            new AwsSigV4Signature().sign(withBody, svc, c, at, "");
            Expect.isTrue(withBody.header("Authorization").contains("SignedHeaders=content-type;host;x-amz-date"), "a content type is signed");
            RequestSignature.Credentials s3 = new RequestSignature.Credentials("AKID", "sk", "tok", "", "eu-west-1", "s3");
            HttpMessage bucket = get("/k", "example.amazonaws.com");
            new AwsSigV4Signature().sign(bucket, svc, s3, at, "");
            Expect.equal(bucket.header("X-Amz-Security-Token"), "tok", "session token sent");
            Expect.isTrue(bucket.header("X-Amz-Content-Sha256") != null, "S3 body hash sent");
            Expect.isTrue(bucket.header("Authorization").contains("SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token"), "S3 and token headers signed");
        });

        Harness.test("OAuth 1.0a matches the published HMAC-SHA1 example, folds the body in only for a form, and SHA-256 differs", () -> {
            HttpService svc = new HttpService("api.twitter.com", 443, true);
            RequestSignature.Credentials c = new RequestSignature.Credentials("xvz1evFS4wEEPTGEFPHBog", "kAcSOqF21Fu85e7zjz7ZN2U4ZRhfV3WpwPAoE3Z7kBw",
                    "370773112-GmHxMAgYyLbNEtIKZeRNFsMKPR9EyMZeS9weJAEb", "LswwdoUaIvS8ltyTt5jkRh4J50vUPVVHtR2YPi5kE", "", "");
            java.time.Instant at = java.time.Instant.ofEpochSecond(1318622958L);
            String nonce = "kYjzVBB8Y0ZFabxSWbWovY3uYSQ2pTgmZeNu2VS4cg";
            String body = "status=Hello%20Ladies%20%2B%20Gentlemen%2C%20a%20signed%20OAuth%20request%21";
            HttpMessage req = new HttpMessage(Bytes.bytes("POST /1.1/statuses/update.json?include_entities=true HTTP/1.1\r\nHost: api.twitter.com\r\n"
                    + "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: " + body.length() + "\r\nAuthorization: OAuth old\r\n\r\n" + body));
            new OAuth1Signature(false).sign(req, svc, c, at, nonce);
            Expect.isTrue(req.header("Authorization").contains("oauth_signature=\"hCtSmYh%2BiHYCEqBWrE7C7hYmtUk%3D\""), "the published signature");
            Expect.equal(req.headerText().split("(?i)authorization:", -1).length, 2, "the old Authorization is replaced");
            HttpMessage json = new HttpMessage(Bytes.bytes("POST /1.1/statuses/update.json?include_entities=true HTTP/1.1\r\nHost: api.twitter.com\r\n"
                    + "Content-Type: application/json\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
            new OAuth1Signature(false).sign(json, svc, c, at, nonce);
            Expect.isTrue(!json.header("Authorization").contains("hCtSmYh"), "a non-form body is not part of the signature");
            new OAuth1Signature(true).sign(req, svc, c, at, nonce);
            Expect.isTrue(req.header("Authorization").contains("oauth_signature_method=\"HMAC-SHA256\""), "the SHA-256 method");
            Expect.isTrue(!req.header("Authorization").contains("hCtSmYh"), "a different signature");
        });

        Harness.test("Hawk matches the specification's two examples (a GET and a POST with a payload hash), and signing again replaces the header", () -> {
            HttpService svc = new HttpService("example.com", 8000, false);
            RequestSignature.Credentials c = new RequestSignature.Credentials("dh37fgj492je", "werxhqb98rpaxn39848xrunpaw3489ruxnpa98w4rxn", "", "", "", "some-app-ext-data");
            java.time.Instant at = java.time.Instant.ofEpochSecond(1353832234L);
            HttpMessage get = new HttpMessage(Bytes.bytes("GET /resource/1?b=1&a=2 HTTP/1.1\r\nHost: example.com:8000\r\nAuthorization: Hawk old\r\n\r\n"));
            new HawkSignature().sign(get, svc, c, at, "j4h3g2");
            Expect.equal(get.header("Authorization"), "Hawk id=\"dh37fgj492je\", ts=\"1353832234\", nonce=\"j4h3g2\", ext=\"some-app-ext-data\", "
                    + "mac=\"6R4rV5iE+NPoym+WwjeHzjAGXUtLNIxmo1vpMofpLAE=\"", "the specification's GET");
            new HawkSignature().sign(get, svc, c, at, "j4h3g2");
            Expect.equal(get.headerText().split("(?i)authorization:", -1).length, 2, "signed twice, one Authorization");
            HttpMessage post = new HttpMessage(Bytes.bytes("POST /resource/1?b=1&a=2 HTTP/1.1\r\nHost: example.com:8000\r\nContent-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: 25\r\n\r\nThank you for flying Hawk"));
            new HawkSignature().sign(post, svc, c, at, "j4h3g2");
            Expect.equal(post.header("Authorization"), "Hawk id=\"dh37fgj492je\", ts=\"1353832234\", nonce=\"j4h3g2\", hash=\"Yi9LfIIFRtBEPt74PVmbTF/xVAwPn7ub15ePICfgnuY=\", "
                    + "ext=\"some-app-ext-data\", mac=\"aSe1DERmZuRl3pI36/9BdZmnErTw3sNzOOAUlfeKjVw=\"", "the specification's POST, content type parameters ignored in the hash");
            RequestSignature.Credentials noExt = new RequestSignature.Credentials("dh37fgj492je", "k", "", "", "", "");
            HttpMessage plain = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: Example.COM\r\n\r\n"));
            new HawkSignature().sign(plain, new HttpService("example.com", 443, true), noExt, at, "n");
            Expect.isTrue(!plain.header("Authorization").contains("ext=") && !plain.header("Authorization").contains("hash="), "no ext and no body: neither in the header");
            HttpMessage noHost = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\n\r\n"));
            new HawkSignature().sign(noHost, new HttpService("example.com", 8000, false), c, at, "j4h3g2");
            HttpMessage withHost = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: example.com:8000\r\n\r\n"));
            new HawkSignature().sign(withHost, new HttpService("example.com", 8000, false), c, at, "j4h3g2");
            Expect.equal(noHost.header("Authorization"), withHost.header("Authorization"), "with no Host header, the service's host and port are used");
            HttpMessage absolute = new HttpMessage(Bytes.bytes("GET http://example.com:8000/resource/1?b=1&a=2 HTTP/1.1\r\nHost: example.com:8000\r\n\r\n"));
            new HawkSignature().sign(absolute, svc, c, at, "j4h3g2");
            Expect.equal(absolute.header("Authorization"), get.header("Authorization"), "an absolute-form target signs the same resource");
            Expect.isTrue(new HawkSignature().problem(new RequestSignature.Credentials("a\"b", "k", "", "", "", "")) != null, "a quote in the key id is refused");
            Expect.isTrue(new HawkSignature().problem(new RequestSignature.Credentials("a", "k", "", "", "", "x\\y")) != null, "a backslash in the ext data is refused");
            Expect.isNull(new HawkSignature().problem(c), "the example's credentials are fine");
        });

        Harness.test("Hawk hashes the body the server reads: chunked framing off, binary and typeless bodies, an empty body only when the method carries one", () -> {
            HttpService svc = new HttpService("example.com", 8000, false);
            RequestSignature.Credentials c = new RequestSignature.Credentials("id", "key", "", "", "", "");
            java.time.Instant at = java.time.Instant.ofEpochSecond(1353832234L);
            String plainBody = "Thank you for flying Hawk";
            HttpMessage sized = new HttpMessage(Bytes.bytes("POST /r HTTP/1.1\r\nHost: example.com:8000\r\nContent-Type: text/plain\r\n\r\n" + plainBody));
            HttpMessage chunked = new HttpMessage(Bytes.bytes("POST /r HTTP/1.1\r\nHost: example.com:8000\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\n"
                    + "5;ext=1\r\nThank\r\n14\r\n you for flying Hawk\r\n0\r\nTrailer: x\r\n\r\n"));
            new HawkSignature().sign(sized, svc, c, at, "n");
            String trace = new HawkSignature().sign(chunked, svc, c, at, "n");
            Expect.equal(chunked.header("Authorization"), sized.header("Authorization"), "a chunked body is hashed as the data it carries");
            Expect.isFalse(trace.contains("not hashed"), "…and is not reported as unread");
            HttpMessage broken = new HttpMessage(Bytes.bytes("POST /r HTTP/1.1\r\nHost: example.com:8000\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\nbad"));
            String said = new HawkSignature().sign(broken, svc, c, at, "n");
            Expect.isTrue(said.contains("not hashed") && !broken.header("Authorization").contains("hash="), "a chunked body that cannot be read is left out, and the trace says so");
            Expect.isTrue(Arrays.equals(osertsuite.core.Chunked.decode(Bytes.bytes("A\r\n0123456789\r\n0\r\n\r\n")), Bytes.bytes("0123456789")), "hex sizes in upper case");
            Expect.isNull(osertsuite.core.Chunked.decode(Bytes.bytes("5\r\nab\r\n0\r\n\r\n")), "a chunk shorter than its size");
            Expect.isNull(osertsuite.core.Chunked.decode(Bytes.bytes("2\r\nabXX0\r\n\r\n")), "no line end after the data");
            Expect.isNull(osertsuite.core.Chunked.decode(Bytes.bytes("FFFFFFFF\r\n")), "a size that is too big to be one");
            Expect.isNull(osertsuite.core.Chunked.decode(new byte[0]), "nothing at all");
            HttpMessage empty = new HttpMessage(Bytes.bytes("POST /r HTTP/1.1\r\nHost: example.com:8000\r\n\r\n"));
            new HawkSignature().sign(empty, svc, c, at, "n");
            Expect.isTrue(empty.header("Authorization").contains("hash=\"" + HawkSignature.payloadHash(null, new byte[0]) + "\""), "an empty POST carries the hash of nothing");
            HttpMessage get = new HttpMessage(Bytes.bytes("GET /r HTTP/1.1\r\nHost: example.com:8000\r\n\r\n"));
            new HawkSignature().sign(get, svc, c, at, "n");
            Expect.isFalse(get.header("Authorization").contains("hash="), "a GET with no body has none");
            byte[] binary = new byte[256];
            for (int i = 0; i < 256; i++) binary[i] = (byte) i;
            Expect.equal(HawkSignature.payloadHash("Application/Octet-Stream; x=y", binary), HawkSignature.payloadHash("application/octet-stream", binary), "the type is lower-cased and loses its parameters");
            Expect.isFalse(HawkSignature.payloadHash("a/b", binary).equals(HawkSignature.payloadHash("a/b", Arrays.copyOf(binary, 255))), "every byte counts");
            HttpMessage v6 = new HttpMessage(Bytes.bytes("GET /r HTTP/1.1\r\nHost: [::1]:8000\r\n\r\n"));
            HttpMessage v6bare = new HttpMessage(Bytes.bytes("GET /r HTTP/1.1\r\nHost: ::1\r\n\r\n"));
            HttpMessage v6default = new HttpMessage(Bytes.bytes("GET /r HTTP/1.1\r\nHost: [::1]\r\n\r\n"));
            new HawkSignature().sign(v6, svc, c, at, "n");
            new HawkSignature().sign(v6bare, new HttpService("::1", 80, false), c, at, "n");
            new HawkSignature().sign(v6default, new HttpService("::1", 80, false), c, at, "n");
            Expect.equal(v6bare.header("Authorization"), v6default.header("Authorization"), "::1 without brackets has no port, like [::1]");
            Expect.isFalse(v6.header("Authorization").equals(v6default.header("Authorization")), "…and [::1]:8000 has one");
            Expect.equal(SigningSupport.pathAndQuery("http://h?x=1"), "/?x=1", "an absolute-form target with a query and no path");
            Expect.equal(SigningSupport.pathAndQuery("https://h"), "/", "…and with neither");
            Expect.equal(SigningSupport.pathAndQuery("http://h/a/b?c"), "/a/b?c", "…and with both");
            Expect.equal(SigningSupport.pathAndQuery("/a?c"), "/a?c", "an origin-form target is as it is");
        });

        Harness.test("EdgeGrid matches Akamai's published test cases: signatures for GET, POST (with and past the body limit), PUT, PATCH and chosen headers", () -> {
            String host = "akaa-baseurl-xxxxxxxxxxx-xxxxxxxxxxxxx.luna.akamaiapis.net";
            HttpService svc = new HttpService(host, 443, true);
            java.time.Instant at = java.time.Instant.parse("2014-03-21T19:34:21Z");
            String nonce = "nonce-xx-xxxx-xxxx-xxxx-xxxxxxxxxxxx";
            String prefix = "EG1-HMAC-SHA256 client_token=akab-client-token-xxx-xxxxxxxxxxxxxxxx;access_token=akab-access-token-xxx-xxxxxxxxxxxxxxxx;"
                    + "timestamp=20140321T19:34:21+0000;nonce=" + nonce + ";signature=";
            RequestSignature.Credentials c = new RequestSignature.Credentials("akab-client-token-xxx-xxxxxxxxxxxxxxxx", "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx=",
                    "akab-access-token-xxx-xxxxxxxxxxxxxxxx", "", "", "X-Test1, X-Test2, X-Test3");
            Object[][] cases = {
                { "simple GET", "GET", "/", "", "", "tL+y4hxyHxgWVD30X3pWnGKHcPzmrIF+LThiAOhMxYU=" },
                { "GET with querystring", "GET", "/testapi/v1/t1?p1=1&p2=2", "", "", "hKDH1UlnQySSHjvIcZpDMbQHihTQ0XyVAKZaApabdeA=" },
                { "POST inside limit", "POST", "/testapi/v1/t3", "", "datadatadatadatadatadatadatadata", "hXm4iCxtpN22m4cbZb4lVLW5rhX8Ca82vCFqXzSTPe4=" },
                { "POST too large", "POST", "/testapi/v1/t3", "", "d".repeat(2048 + 1000), "6Q6PiTipLae6n4GsSIDTCJ54bEbHUBp+4MUXrbQCBoY=" },
                { "POST length equals max_body", "POST", "/testapi/v1/t3", "", "d".repeat(2048), "6Q6PiTipLae6n4GsSIDTCJ54bEbHUBp+4MUXrbQCBoY=" },
                { "POST empty body", "POST", "/testapi/v1/t6", "", "", "1gEDxeQGD5GovIkJJGcBaKnZ+VaPtrc4qBUHixjsPCQ=" },
                { "simple header", "GET", "/testapi/v1/t4", "X-Test1: test-simple-header\r\n", "", "8F9AybcRw+PLxnvT+H0JRkjROrrUgsxJTnRXMzqvcwY=" },
                { "header with spaces", "GET", "/testapi/v1/t4", "X-Test1: \"     test-header-with-spaces     \"\r\n", "", "ucq2AbjCNtobHfCTuS38fdkl5UDdWHZhQX46fYR8CqI=" },
                { "headers out of order", "GET", "/testapi/v1/t4", "X-Test2: t2\r\nX-Test1: t1\r\nX-Test3: t3\r\n", "", "Wus73Nx8jOYM+kkBFF2q8D1EATRIMr0WLWwpLBgkBqY=" },
                { "extra header", "GET", "/testapi/v1/t5", "X-Test2: t2\r\nX-Test1: t1\r\nX-Test3: t3\r\nX-Extra: this won't be included\r\n", "", "Knd/jc0A5Ghhizjayr0AUUvl2MZjBpS3FDSzvtq4Ixc=" },
                { "PUT is not hashed", "PUT", "/testapi/v1/t6", "", "PPPPPPPPPPPPPPPPPPPPPPPPPPPPPPP", "GNBWEYSEWOLtu+7dD52da2C39aX/Jchpon3K/AmBqBU=" },
                { "PATCH is not hashed", "PATCH", "/testapi/v1/t6", "", "PPPPPPPPPPPPPPPPPPPPPPPPPPPPPPP", "JIl05ImY1AOnMtmw+9LKgaFA8mnzsEKabbnHmI8LsQ4=" },
                { "query params", "GET", "/testapi/v1/configs/111?from=12345&limit=200000", "", "", "XM+hsuSs6nuy/5eDRty1IjtVCAdr8xPFRAZ/b8RXDm8=" },
                { "separator in the path", "GET", "/testapi/v1/configs/111;222;333?from=12345&limit=200000", "", "", "pmQF7Is2+O4r/mMojPR4yeF58BrempNNoBX5/DT0Fxs=" },
            };
            for (Object[] t : cases) {
                String body = (String) t[4];
                HttpMessage req = new HttpMessage(Bytes.bytes(t[1] + " " + t[2] + " HTTP/1.1\r\nHost: " + host + "\r\n" + t[3]
                        + (body.isEmpty() ? "" : "Content-Length: " + body.length() + "\r\n") + "\r\n" + body));
                new EdgeGridSignature().sign(req, svc, c, at, nonce, 2048);
                Expect.equal(req.header("Authorization"), prefix + t[5], "Akamai's case: " + t[0]);
            }
            HttpMessage again = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: old\r\n\r\n"));
            new EdgeGridSignature().sign(again, svc, c, at, nonce);
            new EdgeGridSignature().sign(again, svc, c, at, nonce);
            Expect.equal(again.headerText().split("(?i)authorization:", -1).length, 2, "signed twice, one Authorization");
            Expect.equal(again.header("Authorization"), prefix + "tL+y4hxyHxgWVD30X3pWnGKHcPzmrIF+LThiAOhMxYU=", "the default body limit leaves a GET as it was");
            HttpMessage chunked = new HttpMessage(Bytes.bytes("POST /testapi/v1/t3 HTTP/1.1\r\nHost: " + host + "\r\nTransfer-Encoding: chunked\r\n\r\n"
                    + "20\r\ndatadatadatadatadatadatadatadata\r\n0\r\n\r\n"));
            new EdgeGridSignature().sign(chunked, svc, c, at, nonce, 2048);
            Expect.equal(chunked.header("Authorization"), prefix + "hXm4iCxtpN22m4cbZb4lVLW5rhX8Ca82vCFqXzSTPe4=", "a chunked POST is hashed as the data it carries");
            Expect.isNull(new EdgeGridSignature().problem(c), "complete credentials");
            Expect.isTrue(new EdgeGridSignature().problem(new RequestSignature.Credentials("k", "s", " ", "", "", "")) != null, "the access token is needed");
            Expect.isTrue(new EdgeGridSignature().problem(new RequestSignature.Credentials("k;x", "s", "t", "", "", "")) != null, "a semicolon would end the client token early");
        });

        Harness.test("every signature is listed once, named in the saved rule, and a rule can choose each; the editor's rows follow the list", () -> {
            java.util.Set<SessionRule.Sign> seen = new java.util.HashSet<>();
            for (RequestSignature s : RequestSignatures.all()) {
                Expect.isTrue(seen.add(s.id()), "no name twice: " + s.id());
                Expect.isTrue(RequestSignatures.of(s.id()) == s, "found by its name: " + s.id());
                Expect.isTrue(s.fields().key() != null && s.fields().secret() != null, "every scheme has a key and a secret: " + s.label());
                Expect.equal(SessionPanel.SIGN_LABELS[RequestSignatures.all().indexOf(s) + 1], s.label(), "the list shows it in its place");
                Expect.isTrue(SessionPanel.signatureAt(RequestSignatures.all().indexOf(s) + 1) == s, "the row leads back to it");
            }
            Expect.isNull(RequestSignatures.of(SessionRule.Sign.NONE), "None has no signature");
            Expect.isNull(SessionPanel.signatureAt(0), "the first row is None");
            Expect.equal(SessionPanel.SIGN_LABELS[0], "None", "…and says so");
            for (SessionRule.Sign id : SessionRule.Sign.values()) if (id != SessionRule.Sign.NONE) Expect.isTrue(seen.contains(id), "every name has a signature: " + id);
        });

        Harness.test("a rule signs with Hawk through the manager, traced without the key", () -> {
            SessionManager sm = new SessionManager(null);
            sm.setTracing(true);
            SessionRule r = new SessionRule();
            r.useCookieJar = false; r.sign = SessionRule.Sign.HAWK_SHA256; r.signKey = "id1"; r.signSecret = "hawk-key-secret";
            sm.rules().add(r);
            HttpService svc = new HttpService("api.example.com", 443, true);
            HttpMessage req = get("/x", "api.example.com");
            sm.beforeSend("repeater", svc, req);
            Expect.isTrue(req.header("Authorization").startsWith("Hawk id=\"id1\", ts=\""), "signed through the rule");
            Expect.isFalse(sm.trace().isEmpty(), "the signing was traced");
            boolean said = false;
            for (SessionManager.Trace tr : sm.trace()) {
                Expect.isFalse(tr.action().contains("hawk-key-secret"), "no key in the trace");
                said |= tr.action().contains("Signed with Hawk as id1");
            }
            Expect.isTrue(said, "…and says what was done");
            r.signSecret = "";
            HttpMessage no = get("/x", "api.example.com");
            sm.beforeSend("repeater", svc, no);
            Expect.isNull(no.header("Authorization"), "not signed with no key");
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
