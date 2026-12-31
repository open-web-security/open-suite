package osertsuite.script;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.script.api.Http;
import osertsuite.script.api.Utilities;
import osertsuite.script.api.HttpRequest;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.HttpResponse;
import osertsuite.script.api.Issue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;

/**
 * The sample custom actions OSERT Suite offers compile against the script API
 * as it is, and the re-signing sample signs what it says it signs.
 */
public final class SamplesTest {

    public void run() {
        Harness.suite("script samples");

        Harness.test("every bundled sample compiles", () -> {
            ScriptCompiler c = new ScriptCompiler(ToolProvider.getSystemJavaCompiler());
            Expect.isTrue(Samples.CUSTOM_ACTIONS.size() >= 4, "samples offered");
            for (Map.Entry<String, String> e : Samples.CUSTOM_ACTIONS.entrySet()) {
                Expect.equal(c.compileCustomAction(e.getValue()).errors(), java.util.List.of(), e.getKey());
                Expect.isTrue(e.getValue().startsWith("// void action(HttpRequestResponse requestResponse, Utilities utilities)"), "signature line in " + e.getKey());
            }
        });

        Harness.test("the HMAC sample signs the timestamp and the body", () -> {
            String raw = "POST /api HTTP/1.1\r\nHost: example.test\r\nContent-Length: 7\r\n\r\n{\"a\":1}";
            RunResult r = new ScriptEngine(ToolProvider.getSystemJavaCompiler(), 5000).runCustomAction(
                    Samples.CUSTOM_ACTIONS.get("Re-sign request (HMAC)"), new HttpService("example.test", 443, true),
                    new HttpMessage(Bytes.bytes(raw)), null, s -> { }, new java.util.concurrent.atomic.AtomicBoolean());
            Expect.equal(r.status(), RunResult.Status.OK, "status: " + r.error());
            HttpMessage signed = r.newRequest();
            String ts = signed.header("X-Timestamp");
            Expect.notNull(ts, "timestamp");
            Utilities u = new Utilities(s -> { });
            String want = u.hex(u.hmacSha256(u.bytes("change-me"), u.concat(u.bytes(ts), signed.body())));
            Expect.equal(signed.header("X-Signature"), want, "signature");
            Expect.equal(Bytes.str(signed.body()), "{\"a\":1}", "body unchanged");
        });

        Harness.test("the sample scan check compiles, and finds a key and nothing else", () -> {
            ScriptCompiler sc = new ScriptCompiler(ToolProvider.getSystemJavaCompiler());
            for (var e : Samples.SCAN_CHECKS.entrySet()) {
                if (!e.getKey().equals("Leaked AWS access key")) continue;   // the others have a test of their own below
                Compiled<CheckFn> c = sc.compileCheck(e.getValue());
                Expect.isTrue(c.ok(), e.getKey() + " compiles: " + c.errors());
                try {
                    Utilities u = new Utilities(s -> { });
                    HttpRequest rq = HttpRequest.of(new HttpService("example.test", 80, false), new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n")));
                    HttpResponse hit = HttpResponse.of(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nid AKIAABCDEFGHIJKLMNOP here")));
                    List<Issue> found = c.fn().check(new HttpRequestResponse(rq, hit), u, Http.unavailable("test"));
                    Expect.equal(found.size(), 1, "one finding");
                    Expect.equal(found.get(0).severity(), Issue.Severity.HIGH, "high");
                    Expect.equal(found.get(0).evidence(), "AKIAABCDEFGHIJKLMNOP", "the key is the evidence");
                    HttpResponse clean = HttpResponse.of(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nnothing here")));
                    Expect.equal(c.fn().check(new HttpRequestResponse(rq, clean), u, Http.unavailable("test")).size(), 0, "a clean response");
                    Expect.equal(c.fn().check(new HttpRequestResponse(rq, null), u, Http.unavailable("test")).size(), 0, "no response");
                } catch (Exception ex) { throw new AssertionError(ex); }
            }
        });
        Harness.test("the backup-copy sample asks for the copy once, and reports it only when it differs from the page", () -> {
            ScriptCompiler sc = new ScriptCompiler(ToolProvider.getSystemJavaCompiler());
            Compiled<CheckFn> c = sc.compileCheck(Samples.SCAN_CHECKS.get("Backup copy of a page"));
            Expect.isTrue(c.ok(), "compiles: " + c.errors());
            HttpService svc = new HttpService("example.test", 80, false);
            HttpRequest rq = HttpRequest.of(svc, new HttpMessage(Bytes.bytes("GET /app.php?a=1 HTTP/1.1\r\nHost: example.test\r\n\r\n")));
            HttpRequestResponse base = new HttpRequestResponse(rq, HttpResponse.of(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n<p>hi</p>"))));
            String[][] cases = {{"200", "<p>source</p>", "1"}, {"404", "<p>source</p>", "0"}, {"200", "<p>hi</p>", "0"}};
            for (String[] k : cases) {
                List<String> asked = new java.util.ArrayList<>();
                Http http = Http.to(svc, (to, request) -> {
                    asked.add(request.method() + " " + request.requestTarget());
                    return new HttpMessage(Bytes.bytes("HTTP/1.1 " + k[0] + " X\r\n\r\n" + k[1]));
                });
                List<Issue> found;
                try { found = c.fn().check(base, new Utilities(s -> { }), http); } catch (Exception ex) { throw new AssertionError(ex); }
                Expect.equal(asked.size(), 1, "one request");
                Expect.equal(asked.get(0), "GET /app.php.bak?a=1", "for the copy, with the query kept");
                Expect.equal(found.size(), Integer.parseInt(k[2]), "findings for " + String.join("/", k));
            }
            try { Expect.equal(c.fn().check(base, new Utilities(s -> { }), Http.unavailable("live")).size(), 0, "on live traffic it sends nothing and does not fail"); }
            catch (Exception ex) { throw new AssertionError(ex); }
        });
    }
}
