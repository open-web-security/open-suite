package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A scan login finds what its browser sent, whatever else the engine holds. */
public final class EngineLoginTest {

    private static final String SITE = "http://app.test:8080";

    /**
     * Stands in for the engine. It holds a login's two requests among an
     * audit's, and can be told that one request it holds cannot be read back:
     * the engine's own listing and count then fail as a whole, as they do in
     * the engine, while the add-on passes that request over.
     */
    private static final class Engine implements AutoCloseable {
        volatile int gate = 6;
        volatile boolean unreadable;
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                Map<String, String> q = new HashMap<>();
                String raw = x.getRequestURI().getRawQuery();
                if (raw != null) for (String kv : raw.split("&")) {
                    int eq = kv.indexOf('=');
                    if (eq > 0) q.put(kv.substring(0, eq), URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8));
                }
                String body;
                int code = 200;
                String failed = "{\"code\":\"internal_error\",\"message\":\"Internal Error\"}";
                if (path.contains("/autoupdate/view/installedAddons")) {
                    body = "{\"installedAddons\":[{\"id\":\"osertsuitegate\",\"version\":\"" + gate + ".0.0\"}]}";
                } else if (path.contains("/osertsuitegate/view/lastMessage")) {
                    body = "{\"last\":\"40\"}";
                } else if (path.contains("/osertsuitegate/view/messages")) {
                    // After request 40: an audit's request, the login's two, and the mark the add-on ends with.
                    body = "{\"messages\":[" + one(41, "1", "GET", "/search?q=1", 200) + "," + one(42, "11", "GET", "/login", 200) + ","
                            + one(43, "11", "POST", "/login", 302)
                            + ",{\"next\":\"44\",\"skipped\":\"" + (unreadable ? 1 : 0) + "\",\"more\":\"0\"}]}";
                } else if (path.contains("/core/view/numberOfMessages")) {
                    if (unreadable) { code = 500; body = failed; } else body = "{\"numberOfMessages\":\"40\"}";
                } else if (path.contains("/core/view/messages")) {
                    if (unreadable) { code = 500; body = failed; }
                    else body = "{\"messages\":[" + one(41, "1", "GET", "/search?q=1", 200) + "," + one(42, "11", "GET", "/login", 200) + ","
                            + one(43, "11", "POST", "/login", 302) + "]}";
                } else {
                    code = 404; body = "{}";
                }
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(code, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
        }

        static String one(int id, String type, String method, String target, int status) {
            return "{\"id\":\"" + id + "\",\"type\":\"" + type + "\",\"requestHeader\":\"" + method + " " + SITE + target
                    + " HTTP/1.1\\r\\nHost: app.test:8080\\r\\n\\r\\n\",\"requestBody\":\"\",\"responseHeader\":\"HTTP/1.1 " + status
                    + " OK\\r\\n\\r\\n\",\"responseBody\":\"\"}";
        }

        ZapApi api() { return new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), ""); }

        @Override public void close() { server.stop(0); }
    }

    private interface Body { void run() throws Exception; }

    private static void test(String name, Body body) {
        Harness.test(name, () -> {
            try { body.run(); } catch (RuntimeException e) { throw e; } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static EngineLogin.Seen seen(osertsuite.core.HttpService svc, String raw, int status, String body) {
        return new EngineLogin.Seen(svc, new osertsuite.core.HttpMessage(osertsuite.core.Bytes.bytes(raw)), status, body);
    }

    private static osertsuite.core.HttpMessage post(String body) { return post(body, "application/x-www-form-urlencoded"); }

    private static osertsuite.core.HttpMessage post(String body, String type) {
        return new osertsuite.core.HttpMessage(osertsuite.core.Bytes.bytes("POST /login HTTP/1.1\r\nHost: h\r\nContent-Type: " + type + "\r\n\r\n" + body));
    }

    private static List<String> targets(List<EngineLogin.Seen> seen) {
        return seen.stream().map(s -> s.request().method() + " " + s.request().requestTarget()).toList();
    }

    public void run() {
        Harness.suite("EngineLogin");
        test("a login's requests are found, and an audit's are not taken for them", () -> {
            try (Engine e = new Engine()) {
                ZapApi api = e.api();
                EngineLogin.Mark mark = EngineLogin.mark(api, List.of(SITE));
                Expect.isTrue(mark.byAddOn(), "the add-on is asked where the record stands");
                Expect.equal(mark.last(), 40, "the last request before the login");
                Expect.equal(targets(EngineLogin.since(api, List.of(SITE), mark)), List.of("GET /login", "POST /login"),
                        "the login's own two requests");
            }
        });
        test("a request the engine cannot read back does not hide the login", () -> {
            try (Engine e = new Engine()) {
                e.unreadable = true;   // an earlier audit left one behind: the engine's own listing now fails as a whole
                ZapApi api = e.api();
                EngineLogin.Mark mark = EngineLogin.mark(api, List.of(SITE));
                List<EngineLogin.Seen> seen = EngineLogin.since(api, List.of(SITE), mark);
                Expect.equal(targets(seen), List.of("GET /login", "POST /login"), "the login is still found");
                Expect.isTrue(EngineLogin.judge(seen, "alice", "pw").detail() == null
                        || !EngineLogin.judge(seen, "alice", "pw").detail().contains("no request was sent"), "and is not called empty");
            }
        });
        test("requests to another site are not the login's", () -> {
            try (Engine e = new Engine()) {
                ZapApi api = e.api();
                EngineLogin.Mark mark = EngineLogin.mark(api, List.of("http://other.test"));
                Expect.equal(EngineLogin.since(api, List.of("http://other.test"), mark).size(), 0, "none for a site that was not asked about");
            }
        });
        test("an engine with an older add-on is read as before", () -> {
            try (Engine e = new Engine()) {
                e.gate = 5;
                ZapApi api = e.api();
                EngineLogin.Mark mark = EngineLogin.mark(api, List.of(SITE));
                Expect.isFalse(mark.byAddOn(), "the engine's own count is used");
                Expect.equal(mark.counts().get(SITE), 40, "how many requests the site had");
            }
        });

        test("a policy report the page posts after the login is not taken for the login", () -> {
            osertsuite.core.HttpService svc = osertsuite.core.HttpService.parse(SITE);
            List<EngineLogin.Seen> seen = List.of(
                    seen(svc, "GET /login HTTP/1.1\r\nHost: app.test:8080\r\n\r\n", 200, "<form><input type=password name=password></form>"),
                    seen(svc, "POST /login HTTP/1.1\r\nHost: app.test:8080\r\nContent-Type: application/x-www-form-urlencoded\r\n\r\nusername=alice&password=p%40ss+word", 302, ""),
                    seen(svc, "GET /account HTTP/1.1\r\nHost: app.test:8080\r\nCookie: session=abc\r\n\r\n", 200, "<p>Welcome alice</p>"),
                    seen(svc, "POST /csp-report?token= HTTP/1.1\r\nHost: app.test:8080\r\nContent-Type: application/csp-report\r\nCookie: session=abc\r\n\r\n{\"csp-report\":{}}", 204, ""));
            EngineLogin.Result r = EngineLogin.judge(seen, "alice", "p@ss word");
            Expect.isTrue(r.ok(), "logged in: " + r.detail());
            Expect.isTrue(r.headers().stream().anyMatch(h -> h.value().contains("session=abc")), "the session cookie is the scan's: " + r.headers());
            EngineLogin.Result noPassword = EngineLogin.judge(seen, "alice", "typed elsewhere");
            Expect.isTrue(noPassword.ok(), "with the password nowhere to be read, the report is still passed over: " + noPassword.detail());
        });

        test("the password is found however the page sent it", () -> {
            Expect.isTrue(EngineLogin.carries(post("username=a&password=p%40ss+word"), "p@ss word"), "a form");
            Expect.isTrue(EngineLogin.carries(post("username=a&password=p%40ss%20word"), "p@ss word"), "a form with %20");
            Expect.isTrue(EngineLogin.carries(post("{\"password\":\"say \\\"hi\\\"\"}"), "say \"hi\""), "JSON with an escaped quote");
            Expect.isTrue(EngineLogin.carries(post("password=plain"), "plain"), "as typed");
            Expect.isFalse(EngineLogin.carries(post("q=other"), "plain"), "not there");
            Expect.isFalse(EngineLogin.carries(post("q=other"), ""), "no password, nothing found");
            Expect.isTrue(EngineLogin.report(post("x", "application/reports+json")), "a reporting API post is a report");
            Expect.isFalse(EngineLogin.report(post("x", "application/json")), "JSON is not");
        });

        test("each login has its own context in the engine", () -> {
            String a = EngineLogin.contextName(), b = EngineLogin.contextName();
            Expect.isTrue(a.startsWith(EngineLogin.CONTEXT + " ") && b.startsWith(EngineLogin.CONTEXT + " "), "named as a login: " + a);
            Expect.isFalse(a.equals(b), "two logins, two names");
        });
    }
}
