package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/** Settings > Project > Scope, "Drop all out-of-scope requests". */
public final class DropOutOfScopeTest {

    private static HttpMessage get(String path) {
        return new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: x\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
    }

    public void run() {
        Harness.suite("drop out-of-scope requests");

        Harness.test("a stored scope that declares a vast array is refused and cleared, so it cannot stop the next start", () -> {
            Settings s = new Settings();
            String key = "scope.outOfScope.custom";
            String before = s.get(key, "");
            try {
                // An Object[] of 2^31-1 elements: a few dozen bytes that ask for gigabytes.
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                java.io.DataOutputStream d = new java.io.DataOutputStream(b);
                d.writeShort(0xACED); d.writeShort(5);
                d.writeByte(0x75); d.writeByte(0x72); d.writeUTF("[Ljava.lang.Object;");
                d.writeLong(0x90CE589F1073296CL); d.writeByte(2); d.writeShort(0); d.writeByte(0x78); d.writeByte(0x70);
                d.writeInt(Integer.MAX_VALUE);
                s.set(key, java.util.Base64.getEncoder().encodeToString(b.toByteArray()));
                StoredScope stored = new StoredScope(s, key);
                Expect.isTrue(stored.scope().include().isEmpty(), "nothing read");
                Expect.equal(s.get(key, ""), "", "the bad value is cleared");
            } catch (Throwable t) {
                Expect.isTrue(false, "escaped: " + t);
            } finally {
                if (before.isEmpty()) s.remove(key); else s.set(key, before);
            }
        });

        Harness.test("nothing is sent outside the scope once the option is on", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            // A port nothing listens on: a request that is let through fails to connect instead.
            HttpService in = new HttpService("127.0.0.1", 9, false), out = new HttpService("127.0.0.2", 9, false);
            try {
                ctx.scope().include().add(Scope.Rule.prefix("http://127.0.0.1:9/app", false));
                Expect.isTrue(ctx.dropReason(out, get("/")) == null, "off: everything may be sent");
                s.setBool(SuiteContext.DROP_OUT_OF_SCOPE, true);
                Expect.isTrue(ctx.dropReason(in, get("/app/x")) == null, "in scope");
                Expect.isTrue(ctx.dropReason(in, get("/other")) != null, "same host, outside the prefix");
                Expect.isTrue(ctx.dropReason(out, get("/app/x")) != null, "another host");
                HttpClient.Options opt = new HttpClient.Options();
                opt.connectTimeoutMs = 300;
                HttpClient.Result r = new HttpClient().send(out, get("/"), opt);
                Expect.isTrue(r.error.startsWith("dropped: out of scope"), "the client refuses it: " + r.error);
                r = new HttpClient().send(in, get("/app/x"), opt);
                Expect.isTrue(!r.error.startsWith("dropped"), "and tries the in-scope one: " + r.error);
            } finally { s.remove(SuiteContext.DROP_OUT_OF_SCOPE); HttpClient.setGate(null); }
        });

        Harness.test("a redirect out of the scope is not followed: not to another host, not to an excluded path, and a 307 body stays", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            java.util.List<String> excludedSaw = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
            java.util.List<String> inSaw = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
            com.sun.net.httpserver.HttpServer out = null, in = null;
            try {
                out = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
                out.createContext("/", x -> {
                    excludedSaw.add(x.getRequestMethod() + " " + x.getRequestURI() + " " + new String(x.getRequestBody().readAllBytes()));
                    x.sendResponseHeaders(200, -1); x.close();
                });
                out.start();
                int outPort = out.getAddress().getPort();
                in = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
                in.createContext("/", x -> {
                    String p = x.getRequestURI().getPath();
                    inSaw.add(p);
                    x.getRequestBody().readAllBytes();
                    if (p.equals("/app/away")) { x.getResponseHeaders().add("Location", "http://127.0.0.1:" + outPort + "/collect"); x.sendResponseHeaders(307, -1); }
                    else if (p.equals("/app/up")) { x.getResponseHeaders().add("Location", "/admin/secret"); x.sendResponseHeaders(302, -1); }
                    else if (p.equals("/app/next")) { x.getResponseHeaders().add("Location", "/app/done"); x.sendResponseHeaders(302, -1); }
                    else x.sendResponseHeaders(200, -1);
                    x.close();
                });
                in.start();
                int inPort = in.getAddress().getPort();
                HttpService svc = new HttpService("127.0.0.1", inPort, false);
                ctx.scope().include().add(Scope.Rule.prefix("http://127.0.0.1:" + inPort + "/app", false));
                s.setBool(SuiteContext.DROP_OUT_OF_SCOPE, true);
                HttpClient.Options opt = new HttpClient.Options();
                opt.followRedirects = true;
                HttpMessage post = new HttpMessage(("POST /app/away HTTP/1.1\r\nHost: 127.0.0.1:" + inPort
                        + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 15\r\n\r\npassword=secret").getBytes());
                HttpClient.Result r = new HttpClient().send(svc, post, opt);
                Expect.equal(r.response.statusCode(), 307, "the redirect itself is the answer");
                Expect.equal(r.redirectsFollowed, 0, "not followed");
                Expect.isTrue(r.note.contains("not followed"), "and it says why: " + r.note);
                r = new HttpClient().send(svc, get("/app/up"), opt);
                Expect.equal(r.response.statusCode(), 302, "a redirect to an excluded path on the same host is not followed either");
                Expect.isTrue(!inSaw.contains("/admin/secret"), "the excluded path was not asked for: " + inSaw);
                r = new HttpClient().send(svc, get("/app/next"), opt);
                Expect.equal(r.response.statusCode(), 200, "a redirect inside the scope is followed");
                Expect.isTrue(inSaw.contains("/app/done"), "to its target");
                Expect.isTrue(excludedSaw.isEmpty(), "the excluded server was never contacted: " + excludedSaw);
                s.remove(SuiteContext.DROP_OUT_OF_SCOPE);
                r = new HttpClient().send(svc, post, opt);
                Expect.equal(r.redirectsFollowed, 1, "with the option off, the redirect is followed as before");
            } catch (java.io.IOException e) {
                throw new RuntimeException(e);
            } finally {
                if (out != null) out.stop(0);
                if (in != null) in.stop(0);
                s.remove(SuiteContext.DROP_OUT_OF_SCOPE); HttpClient.setGate(null);
            }
        });

        Harness.test("a custom scope decides instead of the suite's, and is kept in the settings", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            HttpService a = new HttpService("a.test", 80, false), b = new HttpService("b.test", 80, false);
            try {
                ctx.scope().include().add(Scope.Rule.prefix("http://a.test/", false));
                ctx.dropScope().include().add(Scope.Rule.prefix("http://b.test/", false));
                ctx.saveDropScope();
                s.setBool(SuiteContext.DROP_OUT_OF_SCOPE, true);
                s.set(SuiteContext.DROP_MODE, "custom");
                Expect.isTrue(ctx.dropReason(a, get("/")) != null && ctx.dropReason(b, get("/")) == null, "the custom scope is the one used");
                String kept = s.get(SuiteContext.DROP_CUSTOM, "");
                Expect.isTrue(!kept.isEmpty(), "saved");
                // Another context over the same settings, as after reopening the project.
                SuiteContext again = new SuiteContext();
                again.settings().set(SuiteContext.DROP_CUSTOM, kept);
                Expect.isTrue(again.dropScope().include().size() == 1, "read back: " + again.dropScope().include().size());
                again.settings().set(SuiteContext.DROP_CUSTOM, "bm90IGEgc2NvcGU=");
                Expect.isTrue(again.dropScope().include().isEmpty(), "a value that is not a scope leaves it empty");
            } finally {
                s.remove(SuiteContext.DROP_OUT_OF_SCOPE); s.remove(SuiteContext.DROP_MODE); s.remove(SuiteContext.DROP_CUSTOM);
                HttpClient.setGate(null);
            }
        });
    }
}
