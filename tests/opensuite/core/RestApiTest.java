package opensuite.core;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** The REST API: who is let in, and what each endpoint answers. */
public final class RestApiTest {

    public void run() {
        Harness.suite("rest api");

        Harness.test("a request made by a web page, or to a name that is not this machine's, is refused", () -> {
            String bound = "http://127.0.0.1:1337";
            Expect.isTrue(RestApi.refusal(request("GET", "127.0.0.1:1337", null, null), bound) == null, "the address");
            Expect.isTrue(RestApi.refusal(request("GET", "localhost:1337", null, null), bound) == null, "localhost");
            Expect.isTrue(RestApi.refusal(request("GET", "[::1]:1337", null, null), bound) == null, "an IPv6 address");
            Expect.isTrue(RestApi.refusal(request("GET", null, null, null), bound) == null, "a client that sends no Host");
            Expect.isTrue(RestApi.refusal(request("GET", "evil.example:1337", null, null), bound)[0].startsWith("403"), "a rebound name");
            Expect.isTrue(RestApi.refusal(request("GET", "127.0.0.1.evil.example", null, null), bound)[0].startsWith("403"), "an address inside a name");
            Expect.isTrue(RestApi.refusal(request("GET", "127.0.0.1:1337", "http://evil.example", null), bound)[0].startsWith("403"), "an Origin");
            Expect.isTrue(RestApi.refusal(request("GET", "scanner.lan:1337", null, null), "http://scanner.lan:1337") == null, "the host it was told to listen on");
        });

        Harness.test("a POST must be JSON", () -> {
            String bound = "http://127.0.0.1:1337";
            Expect.isTrue(RestApi.refusal(request("POST", "127.0.0.1", null, "application/json"), bound) == null, "json");
            Expect.isTrue(RestApi.refusal(request("POST", "127.0.0.1", null, "Application/JSON; charset=utf-8"), bound) == null, "json with a charset");
            Expect.isTrue(RestApi.refusal(request("POST", "127.0.0.1", null, "text/plain"), bound)[0].startsWith("415"), "text, which a form can send");
            Expect.isTrue(RestApi.refusal(request("POST", "127.0.0.1", null, "application/x-www-form-urlencoded"), bound)[0].startsWith("415"), "a form");
            Expect.isTrue(RestApi.refusal(request("POST", "127.0.0.1", null, null), bound)[0].startsWith("415"), "no type");
            Expect.isTrue(RestApi.refusal(request("GET", "127.0.0.1", null, "text/plain"), bound) == null, "a GET has no body to type");
        });

        Harness.test("the service turns a web page's request away and answers a client's", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            try {
                s.set(RestApi.NO_KEY, "true");
                s.set(RestApi.URL, "http://127.0.0.1:0");
                s.set(RestApi.RUNNING, "true");
                RestApi api = ctx.restApi();
                Expect.isTrue(api.running() && api.port() > 0, "listening");
                Expect.isTrue(exchange(api.port(), "GET /v0.1/ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").startsWith("HTTP/1.1 200"), "a client");
                Expect.isTrue(exchange(api.port(), "GET /v0.1/history HTTP/1.1\r\nHost: rebound.example\r\n\r\n").startsWith("HTTP/1.1 403"), "a rebound name");
                Expect.isTrue(exchange(api.port(), "POST /v0.1/scan HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/plain\r\nContent-Length: 2\r\n\r\n{}").startsWith("HTTP/1.1 415"), "a form post");
            } finally { s.set(RestApi.RUNNING, "false"); s.remove(RestApi.RUNNING); s.remove(RestApi.URL); s.remove(RestApi.NO_KEY); }
        });

        Harness.test("a request needs an enabled key unless keys are switched off", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            String good = RestApi.newKey(), disabled = RestApi.newKey();
            try {
                s.set(RestApi.KEYS, "true\tci\t2026-01-01\t" + RestApi.hash(good) + "\nfalse\told\t2025-01-01\t" + RestApi.hash(disabled) + "\n");
                RestApi api = ctx.restApi();
                Expect.isTrue(api.handle("GET", "/v0.1/", "")[0].startsWith("401"), "no key");
                Expect.isTrue(api.handle("GET", "/not-the-key/v0.1/", "")[0].startsWith("401"), "a wrong key");
                Expect.isTrue(api.handle("GET", "/" + disabled + "/v0.1/", "")[0].startsWith("401"), "a disabled key");
                Expect.isTrue(api.handle("GET", "/" + good + "/v0.1/", "")[0].startsWith("200"), "the key");
                Expect.isTrue(!s.get(RestApi.KEYS, "").contains(good), "the key itself is not what is stored");
                s.set(RestApi.NO_KEY, "true");
                Expect.isTrue(api.handle("GET", "/v0.1/", "")[0].startsWith("200"), "keys switched off");
            } finally { s.remove(RestApi.KEYS); s.remove(RestApi.NO_KEY); }
        });

        Harness.test("a scan is started for each URL and can be followed by its task id", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            try {
                s.set(RestApi.NO_KEY, "true");
                RestApi api = ctx.restApi();
                Expect.isTrue(api.handle("POST", "/v0.1/scan", "{\"urls\":[\"http://a.test/\"]}")[0].startsWith("503"), "no scanner yet");
                List<String> launched = new ArrayList<>();
                ctx.setScanLauncher((url, audit) -> launched.add(url + " " + audit));
                Expect.isTrue(api.handle("POST", "/v0.1/scan", "{}")[0].startsWith("400"), "no URLs");
                Expect.isTrue(api.handle("POST", "/v0.1/scan", "{\"urls\":[\"file:///etc/passwd\"]}")[0].startsWith("400"), "only http and https are scanned");
                Expect.isTrue(launched.isEmpty(), "and nothing was launched for the refused requests");
                String[] made = api.handle("POST", "/v0.1/scan", "{\"urls\": [\"http://a.test/\", \"https://b.test/x\"], \"audit\": false}");
                Expect.isTrue(made[0].startsWith("201") && made.length == 3, "created, with a Location");
                Expect.isTrue(launched.equals(List.of("http://a.test/ false", "https://b.test/x false")), "launched " + launched);
                String[] status = api.handle("GET", "/v0.1/scan/" + made[2], "");
                Expect.isTrue(status[0].startsWith("200") && status[1].contains("\"scan_status\":\"initializing\""), status[1]);
                Expect.isTrue(api.handle("GET", "/v0.1/scan/999", "")[0].startsWith("404"), "an unknown task id");
                Expect.isTrue(api.handle("GET", "/v0.1/scan", "")[0].startsWith("405"), "the wrong method");
            } finally { s.remove(RestApi.NO_KEY); }
        });

        Harness.test("a scan request may name a configuration and give a login", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            try {
                s.set(RestApi.NO_KEY, "true");
                RestApi api = ctx.restApi();
                List<String> launched = new ArrayList<>();
                ctx.setScanLauncher(new SuiteContext.ScanLauncher() {
                    @Override public void launch(String url, boolean audit) { launched.add(url + " " + audit); }
                    @Override public void launch(String url, boolean audit, String configuration, String username, String password) {
                        launched.add(url + " " + audit + " [" + configuration + "] [" + username + "] [" + password + "]");
                    }
                });
                String[] made = api.handle("POST", "/v0.1/scan", "{\"urls\": [\"http://a.test/\"],"
                        + " \"scan_configurations\": [{\"name\": \"Deep\", \"type\": \"NamedConfiguration\"}],"
                        + " \"application_logins\": [{\"type\": \"UsernameAndPasswordLogin\", \"username\": \"alice\", \"password\": \"a\\\"b\\\\c\"}]}");
                Expect.isTrue(made[0].startsWith("201"), made[0]);
                Expect.isTrue(launched.equals(List.of("http://a.test/ true [Deep] [alice] [a\"b\\c]")), "launched " + launched);
                launched.clear();
                api.handle("POST", "/v0.1/scan", "{\"urls\": [\"http://a.test/\"], \"application_logins\": [{\"username\": \"u\", \"password\": \"p\"}]}");
                Expect.isTrue(launched.equals(List.of("http://a.test/ true [] [u] [p]")), "a login alone: " + launched);
                launched.clear();
                api.handle("POST", "/v0.1/scan", "{\"urls\": [\"http://a.test/\"]}");
                Expect.isTrue(launched.equals(List.of("http://a.test/ true")), "neither: the plain scan, " + launched);
            } finally { s.remove(RestApi.NO_KEY); }
        });

        Harness.test("a closing bracket inside a username or a password does not end the login", () -> {
            String logins = RestApi.section("{\"urls\": [\"http://a.test/\"], \"application_logins\": [{\"username\": \"al]ice\", \"password\": \"pa]s\\\"]s\"}], \"x\": []}",
                    "application_logins");
            Expect.equal(RestApi.field(logins, "username"), "al]ice", "the username whole");
            Expect.equal(RestApi.field(logins, "password"), "pa]s\"]s", "the password whole, an escaped quote and all");
            Expect.equal(RestApi.section("{\"a\": [[1, 2], [3]], \"b\": [4]}", "a"), "[1, 2], [3]", "an array within is passed over");
            Expect.equal(RestApi.section("{\"a\": [\"never closed]", "a"), "", "a bracket in a value that never ends closes nothing");
        });

        Harness.test("a scan configuration that does not exist is refused, and nothing is started", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            try {
                s.set(RestApi.NO_KEY, "true");
                RestApi api = ctx.restApi();
                List<String> launched = new ArrayList<>();
                ctx.setScanLauncher(new SuiteContext.ScanLauncher() {
                    @Override public void launch(String url, boolean audit) { launched.add(url); }
                    @Override public void launch(String url, boolean audit, String configuration, String username, String password) { launched.add(url + " [" + configuration + "]"); }
                    @Override public boolean knows(String configuration) { return configuration.equals("Deep"); }
                });
                String[] refused = api.handle("POST", "/v0.1/scan", "{\"urls\": [\"http://a.test/\"], \"scan_configurations\": [{\"name\": \"Nope\"}]}");
                Expect.isTrue(refused[0].startsWith("400"), refused[0]);
                Expect.isTrue(refused[1].contains("Nope"), "the answer names it: " + refused[1]);
                Expect.isTrue(launched.isEmpty(), "nothing started: " + launched);
                String[] made = api.handle("POST", "/v0.1/scan", "{\"urls\": [\"http://a.test/\"], \"scan_configurations\": [{\"name\": \"Deep\"}]}");
                Expect.isTrue(made[0].startsWith("201"), made[0]);
                Expect.isTrue(launched.equals(List.of("http://a.test/ [Deep]")), "one that exists is started: " + launched);
            } finally { s.remove(RestApi.NO_KEY); }
        });

        Harness.test("a scan request with very long values is read, not choked on", () -> {
            // A client writes the body and may send a megabyte of it: reading it must not depend on its length.
            String longName = "u".repeat(900_000), quotes = "\\\"".repeat(100_000);
            Expect.isTrue(longName.equals(RestApi.field("{\"username\": \"" + longName + "\"}", "username")), "a long value comes back whole");
            Expect.isTrue("\"".repeat(100_000).equals(RestApi.field("{\"password\": \"" + quotes + "\"}", "password")), "escaped quotes by the thousand");
            Expect.isTrue("".equals(RestApi.field("{\"username\": \"" + longName, "username")), "a value that never closes is no value");
            Expect.isTrue("".equals(RestApi.field("{\"username\": 5, \"other\": \"x\"}", "username")), "a value that is not a string is no value");
            Expect.isTrue("b".equals(RestApi.field("{\"name\": 1, \"name\" : \"b\"}", "name")), "the first that is a string");
            String inner = "{\"name\": \"" + longName + "\"}";
            Expect.isTrue(inner.equals(RestApi.section("{\"scan_configurations\": [" + inner + "], \"x\": []}", "scan_configurations")), "a long array comes back whole");
            Expect.isTrue("".equals(RestApi.section("{\"scan_configurations\": [" + inner, "scan_configurations")), "an array that never closes is none");
            Expect.isTrue("".equals(RestApi.section(null, "a")) && "".equals(RestApi.field(null, "a")), "nothing in, nothing out");
        });

        Harness.test("a scan that could not start is reported as failed, with the reason", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            try {
                s.set(RestApi.NO_KEY, "true");
                RestApi api = ctx.restApi();
                ctx.setScanLauncher((url, audit) -> { });
                String id = api.handle("POST", "/v0.1/scan", "{\"urls\": [\"http://a.test/\"]}")[2];
                ScanTask t = new ScanTask(ScanTask.Type.AUDIT, "Crawl and audit of a.test", "Fast");
                ctx.addTask(t);
                Expect.isTrue(api.handle("GET", "/v0.1/scan/" + id, "")[1].contains("\"scan_status\":\"running\""), "running while it runs");
                t.setState(ScanTask.State.FINISHED);
                String done = api.handle("GET", "/v0.1/scan/" + id, "")[1];
                Expect.isTrue(done.contains("\"scan_status\":\"succeeded\"") && !done.contains("\"message\""), "one that ran to its end succeeded: " + done);
                t.setFailure("could not log in: the \"login\" was refused");
                String failed = api.handle("GET", "/v0.1/scan/" + id, "")[1];
                Expect.isTrue(failed.contains("\"scan_status\":\"failed\""), "one that could not start failed: " + failed);
                Expect.isTrue(failed.contains("\"message\":\"could not log in: the \\\"login\\\" was refused\""), "and says why: " + failed);
            } finally { s.remove(RestApi.NO_KEY); }
        });

        Harness.test("text is escaped in the JSON it answers with", () -> {
            Expect.isTrue("\"a\\\"b\\\\c\\nd\\u0001\"".equals(RestApi.str("a\"b\\c\nd\u0001")), RestApi.str("a\"b\\c\nd\u0001"));
        });
    }

    private static HttpMessage request(String method, String host, String origin, String type) {
        StringBuilder sb = new StringBuilder(method).append(" /v0.1/ HTTP/1.1\r\n");
        if (host != null) sb.append("Host: ").append(host).append("\r\n");
        if (origin != null) sb.append("Origin: ").append(origin).append("\r\n");
        if (type != null) sb.append("Content-Type: ").append(type).append("\r\n");
        return new HttpMessage(sb.append("\r\n").toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
    }

    /** Send raw text to the service and read what it answers. */
    private static String exchange(int port, String text) {
        try (java.net.Socket c = new java.net.Socket("127.0.0.1", port)) {
            c.setSoTimeout(10_000);
            c.getOutputStream().write(text.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            return new String(c.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
}
