package opensuite.core;

import opensuite.testkit.Expect;
import opensuite.testkit.FakeOrigin;
import opensuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/** The client hands a response's body on as it reads it, in the server's framing, and keeps the same whole message it always returned. */
public final class ResponsePassThroughTest {

    private static final class Capture implements HttpClient.StreamTarget {
        final boolean yes;
        final ByteArrayOutputStream got = new ByteArrayOutputStream();
        final AtomicInteger begun = new AtomicInteger(), flushes = new AtomicInteger();
        volatile boolean started;
        Capture(boolean yes) { this.yes = yes; }
        @Override public boolean begin(byte[] head) { begun.incrementAndGet(); started = yes; return yes; }
        @Override public void bytes(byte[] b, int off, int len) { got.write(b, off, len); }
        @Override public void flush() { flushes.incrementAndGet(); }
        @Override public boolean started() { return started; }
    }

    private static String ascii(byte[] b) { return new String(b, StandardCharsets.ISO_8859_1); }

    private static byte[] read(String wire, Capture target) throws IOException {
        return HttpClient.readResponse(new ByteArrayInputStream(wire.getBytes(StandardCharsets.ISO_8859_1)), "GET", null, -1, new boolean[2], false, target);
    }

    public void run() {
        Harness.suite("response pass-through");

        Harness.test("a chunked body goes on exactly as the server framed it, chunk extensions and trailers included, and the returned message is the same as without a target", () -> {
            String head = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n";
            String body = "5;ext=1\r\nhello\r\n6\r\n world\r\n0\r\nX-Trailer: a\r\n\r\n";
            try {
                Capture c = new Capture(true);
                byte[] with = read(head + body, c);
                Expect.equal(ascii(c.got.toByteArray()), body, "the body as it came");
                byte[] without = read(head + body, null);
                Expect.equal(ascii(with), ascii(without), "the same whole message");
                Expect.isTrue(ascii(with).endsWith("hello world") && ascii(with).contains("Content-Length: 11"), "which is whole, with its length");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("what has been passed on is flushed when the next read may be a wait, and at the end of the body", () -> {
            try {
                Capture c = new Capture(true);
                read("HTTP/1.1 200 OK\r\nContent-Length: 11\r\n\r\nhello world", c);
                Expect.isTrue(c.flushes.get() >= 1, "flushed after the last of the body");
                Capture d = new Capture(true);
                read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n", d);
                Expect.isTrue(d.flushes.get() >= 1, "and after the last chunk");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a body with a length and one that runs to the close go on as they came", () -> {
            try {
                Capture c = new Capture(true);
                read("HTTP/1.1 200 OK\r\nContent-Length: 11\r\n\r\nhello world", c);
                Expect.equal(ascii(c.got.toByteArray()), "hello world", "with a length");
                Capture d = new Capture(true);
                read("HTTP/1.1 200 OK\r\n\r\nuntil the close", d);
                Expect.equal(ascii(d.got.toByteArray()), "until the close", "to the close");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a target that says no gets nothing, and a response with no body or none to stream is not offered", () -> {
            try {
                Capture no = new Capture(false);
                byte[] r = read("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nabc", no);
                Expect.equal(no.begun.get(), 1, "shown the head once");
                Expect.equal(no.got.size(), 0, "no body passed on");
                Expect.isTrue(ascii(r).endsWith("abc"), "and the whole message returned");
                Capture head = new Capture(true);
                HttpClient.readResponse(new ByteArrayInputStream("HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\n".getBytes()), "HEAD", null, -1, new boolean[2], false, head);
                Expect.equal(head.begun.get(), 0, "HEAD: not offered");
                Capture empty = new Capture(true);
                read("HTTP/1.1 204 No Content\r\n\r\n", empty);
                Expect.equal(empty.begun.get(), 0, "204: not offered");
                Capture sse = new Capture(true);
                HttpClient.readResponse(new ByteArrayInputStream("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\ndata: x\n\n".getBytes()), "GET", null, -1, new boolean[2], true, sse);
                Expect.equal(sse.begun.get(), 0, "a response the client already treats as a stream: not offered");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a body that ends early is an error once it has been passed on, and what it always was when it has not", () -> {
            try {
                Capture c = new Capture(true);
                boolean threw = false;
                try { read("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabcd", c); } catch (IOException expected) { threw = true; }
                Expect.isTrue(threw, "cut after the head went on: an error, so the browser is let go");
                byte[] before = read("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabcd", null);
                Expect.isTrue(ascii(before).endsWith("abcd"), "without a target: the part that came, as before");
                boolean chunkThrew = false;
                try { read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhel", new Capture(true)); } catch (IOException expected) { chunkThrew = true; }
                Expect.isTrue(chunkThrew, "a chunk cut short likewise");
            } catch (IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("the client offers a body only when nothing in the send needs it whole: a 401 it may answer, a rule that may send again", () -> {
            HttpClient.closeIdle();
            try (FakeOrigin o = new FakeOrigin()) {
                HttpService svc = new HttpService("127.0.0.1", o.port(), false);
                HttpMessage ok = new HttpMessage(Bytes.bytes("GET /status/200 HTTP/1.1\r\nHost: x\r\n\r\n"));
                HttpMessage denied = new HttpMessage(Bytes.bytes("GET /status/401 HTTP/1.1\r\nHost: x\r\n\r\n"));
                Capture c1 = new Capture(true);
                HttpClient.Options opt = new HttpClient.Options();
                opt.stream = c1;
                opt.platformAuth = true;
                new HttpClient().send(svc, ok, opt);
                Expect.equal(c1.begun.get(), 1, "a 200 is offered");
                Expect.equal(ascii(c1.got.toByteArray()), "status 200", "with its body");
                Capture c2 = new Capture(true);
                HttpClient.Options o2 = new HttpClient.Options();
                o2.stream = c2;
                o2.platformAuth = true;
                new HttpClient().send(svc, denied, o2);
                Expect.equal(c2.begun.get(), 0, "a 401 the client may answer with a login is read whole");
                Capture c3 = new Capture(true);
                HttpClient.Options o3 = new HttpClient.Options();
                o3.stream = c3;
                o3.platformAuth = false;
                new HttpClient().send(svc, denied, o3);
                Expect.equal(c3.begun.get(), 1, "with platform login off it is offered");
                Capture c4 = new Capture(true);
                HttpClient.Options o4 = new HttpClient.Options();
                o4.stream = c4;
                o4.session = new SessionHook() {
                    @Override public void beforeSend(String tool, HttpService s, HttpMessage req) { }
                    @Override public boolean afterResponse(String tool, HttpService s, HttpMessage req, HttpMessage resp) { return false; }
                };   // says nothing of retrying: the safe answer is that it may
                new HttpClient().send(svc, ok, o4);
                Expect.equal(c4.begun.get(), 0, "a session hook that may send again keeps the response whole");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
