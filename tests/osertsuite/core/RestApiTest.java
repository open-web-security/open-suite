package osertsuite.core;

import osertsuite.core.Json;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** The REST API: who is let in, and what each endpoint answers. */
public final class RestApiTest {

    public void run() {
        Harness.suite("rest api");

        hostile();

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
            Expect.isTrue("\"a\\\"b\\\\c\\nd\\u0001\"".equals(Json.quote("a\"b\\c\nd\u0001")), Json.quote("a\"b\\c\nd\u0001"));
        });
    }

    private static final String LOCAL = "http://127.0.0.1:1337";

    /** A request with the header lines given, as a client would send them. */
    private static HttpMessage raw(String method, String... lines) {
        StringBuilder sb = new StringBuilder(method).append(" /v0.1/ HTTP/1.1\r\n");
        for (String l : lines) sb.append(l).append("\r\n");
        return new HttpMessage(sb.append("\r\n").toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
    }

    private static String refused(HttpMessage m) { String[] r = RestApi.refusal(m, LOCAL); return r == null ? "served" : r[0]; }

    /** Run {@code body} against a service of its own, switched off again afterwards. */
    private static void withService(java.util.function.Consumer<RestApi> body) {
        SuiteContext ctx = new SuiteContext();
        Settings s = ctx.settings();
        long deadline = RestApi.readDeadlineMs;
        try {
            s.set(RestApi.NO_KEY, "true");
            s.set(RestApi.URL, "http://127.0.0.1:0");
            s.set(RestApi.RUNNING, "true");
            ctx.setScanLauncher((url, audit) -> { });
            RestApi api = ctx.restApi();
            Expect.isTrue(api.running() && api.port() > 0, "listening");
            body.accept(api);
        } finally {
            RestApi.readDeadlineMs = deadline;
            s.set(RestApi.RUNNING, "false"); s.remove(RestApi.RUNNING); s.remove(RestApi.URL); s.remove(RestApi.NO_KEY);
        }
    }

    /** The cases a web page, a rebinding name or a broken client brings that the plain ones do not. */
    private void hostile() {
        Harness.suite("rest api against hostile requests");

        Harness.test("a request with two Hosts, or a Host that is not a plain address, is refused", () -> {
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "Host: evil.example")).startsWith("400"), "two Hosts, the second a rebound name");
            Expect.isTrue(refused(raw("GET", "Host: evil.example", "Host: 127.0.0.1")).startsWith("400"), "two Hosts, the first");
            Expect.isTrue(refused(raw("GET", "Host: evil.example@127.0.0.1")).startsWith("403"), "an address after an @");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1@evil.example")).startsWith("403"), "an address before an @");
            Expect.isTrue(refused(raw("GET", "Host: 999.1.1.1")).startsWith("403"), "an address with an octet over 255");
            Expect.isTrue(refused(raw("GET", "Host: 1.2.3")).startsWith("403"), "three octets");
            Expect.isTrue(refused(raw("GET", "Host: ")).startsWith("403"), "an empty Host");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1 evil.example")).startsWith("403"), "a space inside");
            Expect.isTrue(refused(raw("GET", "Host: LOCALHOST:1337")).equals("served"), "localhost in capitals");
            Expect.isTrue(refused(raw("GET", "Host: 10.20.30.40:1337")).equals("served"), "an address on the network");
            Expect.isTrue(refused(raw("GET", "Host: 0.0.0.0")).equals("served"), "the unspecified address");
            Expect.isTrue(refused(raw("GET", "Host: [fe80::1]:1337")).equals("served"), "a bracketed IPv6 address");
            Expect.isTrue(refused(raw("GET", "Host: fe80::1")).startsWith("403"), "an IPv6 address with no brackets is not a Host");
            Expect.isTrue(refused(raw("GET", "Host: http://127.0.0.1/x")).startsWith("403"), "a URL in place of a Host");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1:80@evil.example")).startsWith("403"), "a port then an @");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1:abc")).startsWith("403"), "a port that is not a number");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1:123456")).startsWith("403"), "a port of six digits");
            Expect.isTrue(refused(raw("GET", "Host: localhost.:1337")).equals("served"), "localhost with the dot of a full name");
            Expect.isTrue(refused(raw("GET", "Host: localhost.evil.example")).startsWith("403"), "localhost at the head of a name");
        });

        Harness.test("a request a page made is refused whatever else it sends", () -> {
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "Origin: null")).startsWith("403"), "an Origin of null, as from a sandboxed frame");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "Origin:")).startsWith("403"), "an empty Origin");
            Expect.isTrue(refused(raw("OPTIONS", "Host: 127.0.0.1", "Origin: http://evil.example", "Access-Control-Request-Method: POST")).startsWith("403"), "a preflight");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "Sec-Fetch-Site: cross-site")).startsWith("403"), "Sec-Fetch-Site cross-site");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "Sec-Fetch-Site: same-site")).startsWith("403"), "Sec-Fetch-Site same-site");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "Sec-Fetch-Site: same-origin")).startsWith("403"), "Sec-Fetch-Site same-origin");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "Sec-Fetch-Site: none")).equals("served"), "an address typed into a browser");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "origin: http://evil.example")).startsWith("403"), "a header name in lower case");
        });

        Harness.test("only JSON is taken as a POST's type, whatever else a form or a page can send", () -> {
            for (String type : new String[] { "application/jsonx", "application/json-patch", "text/json", "multipart/form-data; boundary=x", "application/json5", "text/plain;application/json", "*/*" })
                Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: " + type)).startsWith("415"), "refused: " + type);
            for (String type : new String[] { "application/json", "APPLICATION/JSON", "application/json;charset=utf-8", "application/json ; charset=UTF-8", " application/json" })
                Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: " + type)).equals("served"), "taken: " + type);
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Origin: http://evil.example")).startsWith("403"), "JSON from a page is still refused");
            Expect.equal(RestApi.hostOfHeader("[::1]:8080"), "::1", "an IPv6 host");
            Expect.equal(RestApi.hostOfHeader("Example.TEST:1"), "Example.TEST", "a name with a port");
            Expect.isTrue(RestApi.hostOfHeader("a b") == null && RestApi.hostOfHeader("") == null, "junk is no host");
        });

        Harness.test("the framing of a request is checked", () -> {
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: 2", "Content-Length: 2")).startsWith("400"), "two lengths");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: -1")).startsWith("400"), "a negative length");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: +5")).startsWith("400"), "a signed length");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: 5x")).startsWith("400"), "a length with a letter");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: ")).startsWith("400"), "an empty length");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: 99999999999999999999")).startsWith("400"), "a length past a long");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: " + (RestApi.MAX_BODY + 1))).startsWith("413"), "a body one byte over the limit");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: " + RestApi.MAX_BODY)).equals("served"), "a body at the limit");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Content-Length: 0")).equals("served"), "an empty body");
            Expect.isTrue(refused(raw("POST", "Host: 127.0.0.1", "Content-Type: application/json", "Transfer-Encoding: chunked")).startsWith("501"), "a chunked body");
            Expect.isTrue(refused(raw("GET", "Host: 127.0.0.1", "Transfer-Encoding: chunked")).startsWith("501"), "a chunked body on a GET");
        });

        Harness.test("the service answers what it refuses, with nothing kept and nothing sniffed", () -> withService(api -> {
            String answer = exchange(api.port(), "GET /v0.1/ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
            Expect.isTrue(answer.contains("Cache-Control: no-store"), "an answer is not kept by a cache");
            Expect.isTrue(answer.contains("X-Content-Type-Options: nosniff"), "nosniff");
            Expect.isTrue(!answer.toLowerCase().contains("access-control-allow"), "no CORS header is ever sent");
            String refused = exchange(api.port(), "GET /v0.1/ HTTP/1.1\r\nHost: evil.example\r\n\r\n");
            Expect.isTrue(refused.startsWith("HTTP/1.1 403") && refused.contains("Cache-Control: no-store") && refused.contains("\\\"evil.example\\\"") && refused.contains("Service URL"), "a refusal says what to do: " + refused);
            Expect.isTrue(exchange(api.port(), "OPTIONS /v0.1/scan HTTP/1.1\r\nHost: 127.0.0.1\r\nOrigin: http://evil.example\r\nAccess-Control-Request-Method: POST\r\n\r\n").startsWith("HTTP/1.1 403"), "a preflight is refused, so a page never gets to post");
        }));

        Harness.test("a head that is too long, or that ends too soon, is answered and not parsed", () -> withService(api -> {
            Expect.isTrue(exchange(api.port(), "GET /v0.1/ HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Pad: " + "a".repeat(RestApi.MAX_HEAD) + "\r\n\r\n").startsWith("HTTP/1.1 431"), "a head over the limit");
            Expect.isTrue(exchangeThenClose(api.port(), "GET /v0.1/ HTTP/1.1\r\nHost: 127.0.0.1\r\n").startsWith("HTTP/1.1 400"), "a head with no end");
            Expect.isTrue(exchangeThenClose(api.port(), "POST /v0.1/scan HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: 50\r\n\r\n{\"urls\"").startsWith("HTTP/1.1 400"), "a body shorter than announced");
            Expect.isTrue(exchange(api.port(), "POST /v0.1/scan HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: " + (RestApi.MAX_BODY + 1) + "\r\n\r\n").startsWith("HTTP/1.1 413"), "a body over the limit is refused before it is read");
        }));

        Harness.test("a client that sends slowly is given up on, and a body sent in pieces is taken whole", () -> withService(api -> {
            RestApi.readDeadlineMs = 600;
            long t0 = System.nanoTime();
            String slow;
            try (java.net.Socket c = new java.net.Socket("127.0.0.1", api.port())) {
                c.setSoTimeout(10_000);
                java.io.OutputStream out = c.getOutputStream();
                try {
                    for (char ch : "GET /v0.1/ HTTP/1.1\r\nHost: 127.0.0.1\r\n".toCharArray()) {
                        out.write(ch); out.flush();
                        try { Thread.sleep(80); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                    }
                } catch (java.io.IOException cut) {
                    // the service answered and let go while this was still sending
                }
                String said;
                try { said = new String(c.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1); }
                catch (java.io.IOException reset) { said = "(reset)"; }   // the system may reset a client that is still sending when it is let go
                slow = said;
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            Expect.isTrue(slow.startsWith("HTTP/1.1 408") || slow.equals("(reset)"), "a request that takes more than its time is answered 408 or let go: " + slow);
            awaitServing(api, 0);
            Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 8_000, "it let go within seconds, not minutes");
            RestApi.readDeadlineMs = 800;
            Expect.isTrue(exchangeThenWait(api.port(), "").startsWith("HTTP/1.1 408"), "a client that sends nothing is answered 408 when its time is up");
            RestApi.readDeadlineMs = RestApi.READ_DEADLINE_MS;
            try (java.net.Socket c = new java.net.Socket("127.0.0.1", api.port())) {
                c.setSoTimeout(10_000);
                java.io.OutputStream out = c.getOutputStream();
                String body = "{\"urls\": []}";
                out.write(("POST /v0.1/scan HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: " + body.length() + "\r\n\r\n").getBytes());
                out.flush();
                for (int i = 0; i < body.length(); i += 4) {
                    out.write(body.substring(i, Math.min(body.length(), i + 4)).getBytes()); out.flush();
                    try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                }
                String answer = new String(c.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
                Expect.isTrue(answer.startsWith("HTTP/1.1 400") && answer.contains("Specify the URLs"), "the whole body reached the endpoint: " + answer);
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        }));

        Harness.test("a refusal reaches a client that is still sending its body, and no request is left counted", () -> withService(api -> {
            String body = "x".repeat(200_000);
            String answer = exchange(api.port(), "POST /v0.1/scan HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/plain\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
            Expect.isTrue(answer.startsWith("HTTP/1.1 415") && answer.contains("application/json"), "the refusal is read, not a reset: " + answer);
            String page = exchange(api.port(), "POST /v0.1/scan HTTP/1.1\r\nHost: 127.0.0.1\r\nOrigin: http://evil.example\r\nContent-Type: application/json\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
            Expect.isTrue(page.startsWith("HTTP/1.1 403"), "a page's post is refused and told so: " + page);
            awaitServing(api, 0);
        }));

        Harness.test("what a full service says is a 503 that says when to come back", () -> {
            String said = RestApi.busyAnswer();
            Expect.isTrue(said.startsWith("HTTP/1.1 503 Service Unavailable\r\n") && said.contains("Retry-After: 1") && said.contains("Cache-Control: no-store"), said);
            int body = said.indexOf("\r\n\r\n") + 4;
            Expect.equal(said.substring(body).length(), Integer.parseInt(said.replaceAll("(?s).*Content-Length: (\\d+).*", "$1")), "the length it gives is the length of its body");
            Expect.isTrue(said.substring(body).startsWith("{\"error\""), "JSON like the rest");
        });

        Harness.test("clients past the most served at once are turned away, and served again when others leave", () -> withService(api -> {
            RestApi.readDeadlineMs = 30_000;
            java.util.List<java.net.Socket> held = new java.util.ArrayList<>();
            try {
                // One at a time, each waited for until it is being served: opened all at once they
                // overrun the listen backlog, and Windows then refuses the connection outright.
                for (int i = 0; i < RestApi.MOST_AT_ONCE; i++) {
                    held.add(new java.net.Socket("127.0.0.1", api.port()));
                    awaitServing(api, i + 1);
                }
                try (java.net.Socket extra = new java.net.Socket("127.0.0.1", api.port())) {
                    extra.setSoTimeout(5_000);
                    extra.getOutputStream().write("GET /v0.1/ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".getBytes());
                    String said;
                    try { said = new String(extra.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1); }
                    catch (java.io.IOException reset) { said = "(reset)"; }   // some systems reset instead of delivering what was sent before the close
                    Expect.isTrue(said.startsWith("HTTP/1.1 503") || said.equals("(reset)") || said.isEmpty(), "the client past the limit is told to come back or let go, never served: " + said);
                    Expect.isTrue(!said.contains("200 OK"), "and not served");
                }
                for (java.net.Socket c : held) c.close();
                held.clear();
                awaitServing(api, 0);
                Expect.isTrue(exchange(api.port(), "GET /v0.1/ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").startsWith("HTTP/1.1 200"), "served again once the others are gone");
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            finally { for (java.net.Socket c : held) try { c.close(); } catch (java.io.IOException ignored) { } }
        }));
    }

    /** Wait, for up to ten seconds, until the service is serving {@code count} requests. */
    private static void awaitServing(RestApi api, int count) {
        long until = System.nanoTime() + 10_000_000_000L;
        while (api.serving() != count && System.nanoTime() < until) {
            try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
        Expect.equal(api.serving(), count, "requests being served");
    }

    /** Connect, send {@code text} and keep the connection open, and read what the service says. */
    private static String exchangeThenWait(int port, String text) {
        try (java.net.Socket c = new java.net.Socket("127.0.0.1", port)) {
            c.setSoTimeout(10_000);
            c.getOutputStream().write(text.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            return new String(c.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    /** Send text, then close the sending side, and read the answer. */
    private static String exchangeThenClose(int port, String text) {
        try (java.net.Socket c = new java.net.Socket("127.0.0.1", port)) {
            c.setSoTimeout(10_000);
            c.getOutputStream().write(text.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            c.shutdownOutput();
            return new String(c.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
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
