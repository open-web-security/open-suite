package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * What a server on the other end must not be able to do: be handed another host's credentials by
 * a redirect, make room be set aside on its word alone, or be reached past the user's proxy.
 * Everything here talks to this machine only.
 */
public final class UntrustedPeerTest {

    private static HttpMessage request(String host, String extra) {
        return new HttpMessage(("GET / HTTP/1.1\r\nHost: " + host + "\r\n" + extra + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    /** A server that notes the head of each request and gives one fixed answer. */
    private static ServerSocket serve(List<String> heads, Supplier<String> answer) throws IOException {
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (true) {
                try (Socket s = ss.accept()) {
                    s.setSoTimeout(3000);
                    ByteArrayOutputStream head = new ByteArrayOutputStream();
                    InputStream in = s.getInputStream();
                    int c, run = 0;
                    try {
                        while (run < 4 && (c = in.read()) >= 0) {
                            head.write(c);
                            run = (c == '\r' && run % 2 == 0) || (c == '\n' && run % 2 == 1) ? run + 1 : 0;
                        }
                    } catch (IOException slow) { /* what came is noted */ }
                    heads.add(head.toString(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().write(answer.get().getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                } catch (IOException closed) { return; }
            }
        }, "test-server");
        t.setDaemon(true);
        t.start();
        return ss;
    }

    private static final String CREDENTIALS = "Authorization: Bearer test-token\r\nProxy-Authorization: Basic cHJveHk=\r\nCookie: session=secret\r\n";
    private static final String OK = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok";

    public void run() {
        Harness.suite("untrusted peers");

        Harness.test("a redirect to another host is followed without the request's credentials or cookies", () -> {
            try {
                List<String> other = Collections.synchronizedList(new ArrayList<>()), first = Collections.synchronizedList(new ArrayList<>());
                try (ServerSocket b = serve(other, () -> OK);
                     // 127.0.0.1 redirecting to localhost: another host by name, and the cookie it sets is its own.
                     ServerSocket a = serve(first, () -> "HTTP/1.1 302 Found\r\nLocation: http://localhost:" + b.getLocalPort()
                             + "/landed\r\nSet-Cookie: fresh=1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")) {
                    for (boolean cookies : new boolean[]{ false, true }) {
                        other.clear();
                        HttpClient.Options o = new HttpClient.Options();
                        o.followRedirects = true;
                        o.cookiesInRedirects = cookies;
                        HttpClient.Result r = new HttpClient().send(new HttpService("127.0.0.1", a.getLocalPort(), false),
                                request("127.0.0.1:" + a.getLocalPort(), CREDENTIALS), o);
                        Expect.equal(r.redirectsFollowed, 1, "the redirect was followed");
                        Expect.equal(other.size(), 1, "the other host was asked once");
                        String got = other.get(0);
                        Expect.isTrue(got.startsWith("GET /landed "), "for the page the redirect named");
                        for (String secret : new String[]{ "test-token", "cHJveHk=", "session=secret", "fresh=1" })
                            Expect.isFalse(got.contains(secret), secret + " did not travel (carry cookies " + (cookies ? "on" : "off") + ")");
                    }
                }
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a redirect within the same host keeps the credentials, and carries cookies when asked", () -> {
            try {
                List<String> seen = Collections.synchronizedList(new ArrayList<>());
                ServerSocket[] self = new ServerSocket[1];
                try (ServerSocket a = serve(seen, () -> seen.size() == 1
                        ? "HTTP/1.1 302 Found\r\nLocation: /next\r\nSet-Cookie: fresh=1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n" : OK)) {
                    self[0] = a;
                    HttpClient.Options o = new HttpClient.Options();
                    o.followRedirects = true;
                    o.cookiesInRedirects = true;
                    new HttpClient().send(new HttpService("127.0.0.1", a.getLocalPort(), false), request("127.0.0.1:" + a.getLocalPort(), CREDENTIALS), o);
                    Expect.equal(seen.size(), 2, "two requests to the one host");
                    String second = seen.get(1);
                    Expect.isTrue(second.startsWith("GET /next "), "the second is the redirect's");
                    for (String kept : new String[]{ "test-token", "cHJveHk=", "session=secret", "fresh=1" }) Expect.isTrue(second.contains(kept), kept + " is still sent");
                }
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("same host, port and scheme is the only same origin", () -> {
            HttpService a = new HttpService("a.test", 443, true);
            Expect.isTrue(HttpClient.sameOrigin(a, new HttpService("A.TEST", 443, true)), "case of the name aside");
            Expect.isFalse(HttpClient.sameOrigin(a, new HttpService("b.test", 443, true)), "another host");
            Expect.isFalse(HttpClient.sameOrigin(a, new HttpService("a.test", 8443, true)), "another port");
            Expect.isFalse(HttpClient.sameOrigin(a, new HttpService("a.test", 443, false)), "another scheme");
        });

        Harness.test("an endless chunk-size line is refused once it passes the limit, not read until memory runs out", () -> {
            long[] served = new long[1];
            InputStream endless = new InputStream() {
                @Override public int read() { served[0]++; return 'a'; }
            };
            try {
                HttpClient.readChunkLine(endless);
                Expect.isTrue(false, "an endless line was accepted");
            } catch (IOException e) {
                Expect.isTrue(served[0] <= HttpClient.CHUNK_LINE_LIMIT + 1, "stopped at the limit, read " + served[0]);
            }
            try {
                Expect.equal(HttpClient.readChunkLine(new ByteArrayInputStream("1a;name=value\r\n".getBytes(StandardCharsets.US_ASCII))),
                        "1a;name=value\r", "an ordinary line with an extension is read");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a WebSocket frame that declares a huge length is refused before room is made for it", () -> {
            byte[] head = { (byte) 0x82, 127, 0, 0, 0, 0, 0x7f, (byte) 0xff, (byte) 0xff, (byte) 0xf0 };
            String refused = null;
            try { osertsuite.proxy.WebSocketFrame.read(new ByteArrayInputStream(head)); }
            catch (IOException e) { refused = e.getMessage(); }
            Expect.notNull(refused, "refused");
            Expect.isTrue(refused.contains("frame too large"), "as too large");
            // One byte over the limit goes the same way; an ordinary frame is still read.
            long over = osertsuite.proxy.WebSocketFrame.MAX_PAYLOAD + 1;
            byte[] justOver = { (byte) 0x82, 127, 0, 0, 0, 0, (byte) (over >> 24), (byte) (over >> 16), (byte) (over >> 8), (byte) over };
            boolean thrown = false;
            try { osertsuite.proxy.WebSocketFrame.read(new ByteArrayInputStream(justOver)); } catch (IOException e) { thrown = true; }
            Expect.isTrue(thrown, "one byte over is refused");
            try {
                osertsuite.proxy.WebSocketFrame f = osertsuite.proxy.WebSocketFrame.read(new ByteArrayInputStream(new byte[]{ (byte) 0x81, 2, 'h', 'i' }));
                Expect.equal(new String(f.payload, StandardCharsets.UTF_8), "hi", "a small frame is read as before");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a body that unpacks past the limit is left as it was received", () -> {
            long was = HttpClient.unpackLimitBytes;
            try {
                HttpClient.unpackLimitBytes = 1 << 20;
                for (int megabytes : new int[]{ 8, 0 }) {       // 8 MB of noughts, then half a megabyte
                    ByteArrayOutputStream z = new ByteArrayOutputStream();
                    try (java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(z)) {
                        g.write(new byte[megabytes == 0 ? 1 << 19 : megabytes << 20]);
                    }
                    byte[] body = z.toByteArray();
                    HttpMessage m = new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    m.setBody(body);
                    HttpClient.unpack(m);
                    if (megabytes > 0) {
                        Expect.equal(m.header("Content-Encoding"), "gzip", "still marked as encoded");
                        Expect.equal(m.body().length, body.length, "and the body is the one received");
                    } else {
                        Expect.isNull(m.header("Content-Encoding"), "one inside the limit is unpacked");
                        Expect.equal(m.body().length, 1 << 19, "to its full length");
                    }
                }
            } catch (IOException e) { throw new RuntimeException(e); }
            finally { HttpClient.unpackLimitBytes = was; }
        });

        Harness.test("a host the settings send through an upstream proxy is not reached past it over HTTP/2", () -> {
            try {
                List<String> atProxy = Collections.synchronizedList(new ArrayList<>());
                try (ServerSocket p = serve(atProxy, () -> "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")) {
                    UpstreamProxy up = new UpstreamProxy();
                    up.host = "127.0.0.1";
                    up.port = p.getLocalPort();
                    HttpClient.setProxyProvider(svc -> up);
                    HttpService target = new HttpService("h2.invalid", 443, true);     // a name that resolves nowhere
                    Expect.isTrue(HttpClient.rerouted(target), "the host is one the settings route");
                    HttpClient.Options o = new HttpClient.Options();
                    o.mode = HttpMode.HTTP_2;
                    o.connectTimeoutMs = 3000;
                    o.readTimeoutMs = 3000;
                    HttpClient.Result r = new HttpClient().send(target, request("h2.invalid", ""), o);
                    Expect.equal(atProxy.size(), 1, "the proxy was asked");
                    Expect.isTrue(atProxy.get(0).startsWith("CONNECT h2.invalid:443 "), "for a tunnel to the host");
                    Expect.isTrue(r.note.contains("HTTP/1"), "and the result says HTTP/1 was used");
                } finally {
                    HttpClient.setProxyProvider(null);
                }
                Expect.isFalse(HttpClient.rerouted(new HttpService("h2.invalid", 443, true)), "with no proxy set the host is not routed");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a response body past the limit is cut there, and the caller told", () -> {
            long was = HttpClient.bodyLimitBytes;
            ServerSocket ss = null;
            try {
                HttpClient.bodyLimitBytes = 1 << 20;
                ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                ServerSocket server = ss;
                Thread t = new Thread(() -> {
                    try (Socket s = server.accept()) {
                        s.getInputStream().read(new byte[4096]);
                        java.io.OutputStream o = s.getOutputStream();
                        o.write(("HTTP/1.1 200 OK\r\nContent-Length: " + (8 << 20) + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                        byte[] zero = new byte[65536];
                        for (int i = 0; i < 128; i++) o.write(zero);
                    } catch (IOException ignored) { }
                });
                t.setDaemon(true);
                t.start();
                HttpClient.Result r = new HttpClient().send(new HttpService("127.0.0.1", ss.getLocalPort(), false),
                        request("127.0.0.1", ""), new HttpClient.Options());
                Expect.notNull(r.response, "a response came back");
                Expect.equal(r.response.body().length, 1 << 20, "with the body cut at the limit");
                Expect.isTrue(r.note.contains("only the first"), "and a note saying so");
            } catch (IOException e) { throw new RuntimeException(e); }
            finally {
                HttpClient.bodyLimitBytes = was;
                if (ss != null) try { ss.close(); } catch (IOException ignored) { }
            }
        });

        Harness.test("a capped buffer keeps what fits and then refuses", () -> {
            HttpClient.CappedBody b = new HttpClient.CappedBody(10);
            b.write(new byte[6], 0, 6);
            boolean refused = false;
            try { b.write(new byte[6], 0, 6); } catch (HttpClient.CappedBody.Full full) { refused = true; }
            Expect.isTrue(refused, "the write past the limit is refused");
            Expect.equal(b.size(), 10, "and what fitted is kept");
        });

        Harness.test("a project record that unpacks past the limit is refused, not unpacked", () -> {
            long was = ProjectStore.unpackLimit;
            try {
                ProjectStore.unpackLimit = 1 << 20;
                java.util.zip.Deflater d = new java.util.zip.Deflater(9);
                d.setInput(new byte[8 << 20]);
                d.finish();
                ByteArrayOutputStream z = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                while (!d.finished()) z.write(buf, 0, d.deflate(buf));
                d.end();
                boolean refused = false;
                try { ProjectStore.inflate(z.toByteArray()); } catch (IOException e) { refused = true; }
                Expect.isTrue(refused, "an 8 MB record is refused with a 1 MB limit");
            } finally { ProjectStore.unpackLimit = was; }
        });

        Harness.test("a scope pattern that would run for ever gives up and counts as not matching", () -> {
            Scope sc = new Scope();
            sc.include().add(new Scope.Rule("", "", "", "(.*a){20}b"));
            long t0 = System.nanoTime();
            boolean in = sc.isInScope(new HttpService("x.test", 80, false), "/" + "a".repeat(40));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Expect.isFalse(in, "the address is not in scope");
            Expect.isTrue(ms < 3000, "and the check ended quickly (" + ms + " ms)");
            Scope plain = new Scope();
            plain.include().add(new Scope.Rule("", "", "", "^/aa+b$"));
            Expect.isTrue(plain.isInScope(new HttpService("x.test", 80, false), "/aab"), "an ordinary pattern still matches");
        });

        Harness.test("one site cannot set cookies for another, or for every site", () -> {
            osertsuite.session.CookieJar jar = new osertsuite.session.CookieJar();
            jar.updateFrom(new HttpService("attacker.test", 80, false), new HttpMessage((
                    "HTTP/1.1 200 OK\r\nSet-Cookie: sid=PLANTED; Domain=victim.test; Path=/\r\n"
                  + "Set-Cookie: all=EVERYWHERE; Domain=; Path=/\r\n"
                  + "Set-Cookie: tld=X; Domain=test\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1)));
            HttpMessage req = request("victim.test", "");
            Expect.isNull(jar.headerFor(new HttpService("victim.test", 80, false), req, null), "nothing is sent to victim.test");
            Expect.equal(jar.headerFor(new HttpService("attacker.test", 80, false), request("attacker.test", ""), null),
                    "all=EVERYWHERE", "the empty Domain cookie stays with the host that set it");
            jar.updateFrom(new HttpService("www.example.test", 80, false), new HttpMessage((
                    "HTTP/1.1 200 OK\r\nSet-Cookie: s=1; Domain=.example.test\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1)));
            Expect.equal(jar.headerFor(new HttpService("api.example.test", 80, false), request("api.example.test", ""), null),
                    "s=1", "a parent domain of the host is still allowed");
        });
    }
}
