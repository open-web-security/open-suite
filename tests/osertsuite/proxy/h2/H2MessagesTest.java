package osertsuite.proxy.h2;

import osertsuite.testkit.Cases;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The translation between HTTP/2 messages and HTTP/1.1: what a request may carry, and what a response leaves behind. */
public final class H2MessagesTest {

    private static List<String[]> fields(String... pairs) {
        List<String[]> out = new ArrayList<>();
        for (int i = 0; i < pairs.length; i += 2) out.add(new String[]{pairs[i], pairs[i + 1]});
        return out;
    }

    private static List<String[]> get(String... more) {
        List<String[]> out = fields(":method", "GET", ":scheme", "https", ":authority", "example.test", ":path", "/a?b=1");
        out.addAll(fields(more));
        return out;
    }

    private static String head(List<String[]> f, long body) throws H2Exception {
        return new String(H2Messages.requestHead(f, body, 1), StandardCharsets.ISO_8859_1);
    }

    private static void refused(List<String[]> f, long body, int code, String what) {
        try {
            H2Messages.requestHead(f, body, 5);
            throw new AssertionError(what + ": was accepted");
        } catch (H2Exception e) {
            Expect.equal(e.code, code, what + ": the error code");
            Expect.equal(e.stream, 5, what + ": names the stream, so only it is reset");
        }
    }

    private static H2Messages.Reply reply(String http1, boolean head) throws IOException {
        return H2Messages.reply(http1.getBytes(StandardCharsets.ISO_8859_1), head);
    }

    public void run() {
        Harness.suite("h2 messages");

        Cases.test("a request becomes an HTTP/1.1 head, the authority as its Host", () -> {
            Expect.equal(head(get("accept", "*/*", "user-agent", "t"), 0),
                    "GET /a?b=1 HTTP/1.1\r\nHost: example.test\r\naccept: */*\r\nuser-agent: t\r\n\r\n", "the head");
        });

        Cases.test("a body is announced with its length, and an empty POST says 0", () -> {
            List<String[]> post = fields(":method", "POST", ":scheme", "https", ":authority", "h", ":path", "/");
            Expect.isTrue(head(post, 5).endsWith("Content-Length: 5\r\n\r\n"), "five bytes");
            Expect.isTrue(head(post, 0).endsWith("Content-Length: 0\r\n\r\n"), "an empty POST");
            Expect.isFalse(head(get(), 0).contains("Content-Length"), "a GET with no body says nothing");
        });

        Cases.test("cookie fields are joined into one, where the first stood", () -> {
            String h = head(get("cookie", "a=1", "accept", "*/*", "cookie", "b=2"), 0);
            Expect.isTrue(h.contains("Cookie: a=1; b=2\r\naccept: */*\r\n"), h);
            Expect.equal(h.split("(?i)cookie:", -1).length, 2, "one Cookie line");
        });

        Cases.test("a Host field is replaced by the authority, and stands in for a missing one", () -> {
            Expect.isFalse(head(get("host", "other.test"), 0).contains("other.test"), "the authority wins");
            List<String[]> noAuthority = fields(":method", "GET", ":scheme", "https", ":path", "/", "host", "h.test:8443");
            Expect.isTrue(head(noAuthority, 0).contains("Host: h.test:8443\r\n"), "Host used");
        });

        Cases.test("bytes beyond ASCII in a value survive as the bytes they are", () -> {
            byte[] raw = H2Messages.requestHead(get("x-name", "café"), 0, 1);
            Expect.equal(new String(raw, StandardCharsets.ISO_8859_1).contains("x-name: café\r\n"), true, "the octet kept");
        });

        Cases.test("a line break or NUL in a name or value is refused, never written into the head", () -> {
            refused(get("x", "a\r\nInjected: 1"), 0, H2Frames.PROTOCOL_ERROR, "CRLF in a value");
            refused(get("x", "a\nb"), 0, H2Frames.PROTOCOL_ERROR, "LF in a value");
            refused(get("x", "a\0b"), 0, H2Frames.PROTOCOL_ERROR, "NUL in a value");
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h", ":path", "/ HTTP/1.1\r\nX: y"), 0, H2Frames.PROTOCOL_ERROR, "a path that carries a request line");
            refused(get("bad name", "v"), 0, H2Frames.PROTOCOL_ERROR, "a space in a name");
            refused(get("x:y", "v"), 0, H2Frames.PROTOCOL_ERROR, "a colon in a name");
        });

        Cases.test("a path or authority with a space or control character is refused", () -> {
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h", ":path", "/a b"), 0, H2Frames.PROTOCOL_ERROR, "space in path");
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h x", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "space in authority");
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "u@h", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "user information in authority");
            refused(fields(":method", "GE T", ":scheme", "https", ":authority", "h", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "space in method");
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h", ":path", ""), 0, H2Frames.PROTOCOL_ERROR, "empty path");
        });

        Cases.test("missing, repeated, unknown or late pseudo-header fields are refused", () -> {
            refused(fields(":scheme", "https", ":authority", "h", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "no method");
            refused(fields(":method", "GET", ":authority", "h", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "no scheme");
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h"), 0, H2Frames.PROTOCOL_ERROR, "no path");
            refused(fields(":method", "GET", ":scheme", "https", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "no authority and no Host");
            refused(fields(":method", "GET", ":method", "POST", ":scheme", "https", ":authority", "h", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "two methods");
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h", ":path", "/", ":status", "200"), 0, H2Frames.PROTOCOL_ERROR, "a response pseudo-header");
            refused(fields(":method", "GET", ":scheme", "https", "accept", "*/*", ":authority", "h", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "a pseudo-header after a regular field");
        });

        Cases.test("upper-case names and connection-specific fields are refused; te may only say trailers", () -> {
            refused(get("Accept", "*/*"), 0, H2Frames.PROTOCOL_ERROR, "upper case name");
            for (String name : new String[]{"connection", "keep-alive", "proxy-connection", "transfer-encoding", "upgrade"}) {
                refused(get(name, "x"), 0, H2Frames.PROTOCOL_ERROR, name);
            }
            refused(get("te", "gzip"), 0, H2Frames.PROTOCOL_ERROR, "te: gzip");
            Expect.isFalse(head(get("te", "trailers"), 0).toLowerCase().contains("te:"), "te: trailers is accepted and not forwarded");
        });

        Cases.test("only https on this connection, and CONNECT is turned away without a protocol error", () -> {
            refused(fields(":method", "GET", ":scheme", "http", ":authority", "h", ":path", "/"), 0, H2Frames.PROTOCOL_ERROR, "http scheme inside TLS");
            refused(fields(":method", "CONNECT", ":scheme", "https", ":authority", "h:443", ":path", "/"), 0, H2Frames.REFUSED_STREAM, "CONNECT");
        });

        Cases.test("a content-length that is not the body's length is refused, a matching one is rewritten once", () -> {
            refused(get("content-length", "4"), 5, H2Frames.PROTOCOL_ERROR, "length 4, body 5");
            refused(get("content-length", "abc"), 0, H2Frames.PROTOCOL_ERROR, "not a number");
            refused(get("content-length", "-1"), 0, H2Frames.PROTOCOL_ERROR, "negative");
            refused(get("content-length", ""), 0, H2Frames.PROTOCOL_ERROR, "empty");
            refused(get("content-length", "99999999999999999999"), 0, H2Frames.PROTOCOL_ERROR, "too many digits");
            refused(get("content-length", "1", "content-length", "1"), 1, H2Frames.PROTOCOL_ERROR, "twice");
            String h = head(get("content-length", "5"), 5);
            Expect.equal(h.split("(?i)content-length:", -1).length, 2, "one Content-Length line");
        });

        Cases.test("a response loses the fields that belong to an HTTP/1.1 connection and its names go lower case", () -> {
            H2Messages.Reply r = reply("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nConnection: close, X-Hop\r\nX-Hop: 1\r\nKeep-Alive: timeout=5\r\nUpgrade: x\r\nContent-Length: 2\r\nSet-Cookie: a=1\r\nSet-Cookie: b=2\r\n\r\nhi", false);
            Expect.equal(r.status(), 200, "status");
            List<String> names = new ArrayList<>();
            for (String[] f : r.fields()) names.add(f[0] + "=" + f[1]);
            Expect.equal(names, List.of("content-type=text/plain", "content-length=2", "set-cookie=a=1", "set-cookie=b=2"), "what is left, in order");
            Expect.equal(new String(r.body(), StandardCharsets.ISO_8859_1), "hi", "body");
        });

        Cases.test("a chunked response is sent whole with its length", () -> {
            H2Messages.Reply r = reply("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2;x=y\r\nde\r\n0\r\nTrailer-X: 1\r\n\r\n", false);
            Expect.equal(new String(r.body(), StandardCharsets.ISO_8859_1), "abcde", "joined");
            boolean length = false;
            for (String[] f : r.fields()) {
                Expect.isFalse(f[0].equals("transfer-encoding"), "the framing field is gone");
                if (f[0].equals("content-length")) { length = true; Expect.equal(f[1], "5", "its length"); }
            }
            Expect.isTrue(length, "a length says where the body ends");
        });

        Cases.test("a malformed chunked body or status line is an error, not a half answer", () -> {
            for (String bad : new String[]{
                    "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\nabc\r\n0\r\n\r\n",
                    "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nab",
                    "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n99999999\r\nabc",
                    "", "garbage\r\n\r\n", "HTTP/1.1 OK\r\n\r\n", "HTTP/1.1 100 Continue\r\n\r\n"}) {
                try { reply(bad, false); throw new AssertionError("accepted: " + bad); }
                catch (IOException expected) { Expect.notNull(expected.getMessage(), "says why"); }
            }
        });

        Cases.test("no body goes with a HEAD, a 204 or a 304", () -> {
            Expect.equal(reply("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nbody", true).body().length, 0, "HEAD");
            Expect.equal(reply("HTTP/1.1 204 No Content\r\n\r\nx", false).body().length, 0, "204");
            Expect.equal(reply("HTTP/1.1 304 Not Modified\r\n\r\nx", false).body().length, 0, "304");
            Expect.equal(reply("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nbody", false).body().length, 4, "a 200 keeps it");
        });

        Cases.test("the length a response announces is the length of the body that is sent", () -> {
            Expect.equal(reply("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nabc", false).fields().get(0)[1], "3", "an edited body is shorter than announced");
            Expect.equal(reply("HTTP/1.1 200 OK\r\nContent-Length: 1\r\n\r\nabc", false).fields().get(0)[1], "3", "and longer");
            H2Messages.Reply twice = reply("HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Length: 1\r\n\r\nabc", false);
            Expect.equal(twice.fields().size(), 1, "one length only");
            Expect.equal(twice.fields().get(0)[1], "3", "the right one");
            Expect.equal(reply("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nabcd", true).fields().get(0)[1], "4", "a HEAD keeps what a GET would be sent");
            Expect.equal(reply("HTTP/1.1 200 OK\r\n\r\nabc", false).fields().size(), 0, "no length is made up for a body that ends with the connection");
        });

        Cases.test("a target that names a host is refused; only OPTIONS may ask for *", () -> {
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h", ":path", "http://169.254.169.254/latest"), 0, H2Frames.PROTOCOL_ERROR, "absolute-form");
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h", ":path", "*"), 0, H2Frames.PROTOCOL_ERROR, "* for a GET");
            refused(fields(":method", "GET", ":scheme", "https", ":authority", "h", ":path", "example.test/x"), 0, H2Frames.PROTOCOL_ERROR, "no leading slash");
            Expect.isTrue(head(fields(":method", "OPTIONS", ":scheme", "https", ":authority", "h", ":path", "*"), 0).startsWith("OPTIONS * HTTP/1.1\r\n"), "OPTIONS * is the one exception");
        });

        Cases.test("a response field with a NUL in it is dropped, not the response", () -> {
            H2Messages.Reply r = reply("HTTP/1.1 200 OK\r\nX-Nul: a\0b\r\nGood: y\r\n\r\n", false);
            Expect.equal(r.fields().size(), 1, "one field left");
            Expect.equal(r.fields().get(0)[0], "good", "the one that can be carried");
        });

        Cases.test("a field name that HTTP/2 cannot carry is dropped from a response", () -> {
            H2Messages.Reply r = reply("HTTP/1.1 200 OK\r\nBad Name: x\r\nGood: y\r\n\r\n", false);
            Expect.equal(r.fields().size(), 1, "one field");
            Expect.equal(r.fields().get(0)[0], "good", "the valid one");
        });
    }
}
