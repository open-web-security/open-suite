package osertsuite.proxy.h2;

import osertsuite.testkit.Cases;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The HTTP/2 session, driven over a loopback socket by a small browser: the preface and settings, requests and answers,
 * flow control both ways, concurrency, the limits, and every kind of connection and stream it has to refuse.
 */
public final class H2SessionTest {

    private static final long SECONDS = 10;

    private static byte[] text(String s) { return s.getBytes(StandardCharsets.ISO_8859_1); }

    /** An exchange that answers by returning the response, or null to drop the request. */
    @FunctionalInterface
    private interface Answerer { byte[] answer(byte[] head, byte[] body) throws Exception; }

    private static H2Session.Exchange exchange(Answerer a) {
        return (head, body, respond) -> {
            byte[] response = a.answer(head, body);
            if (response != null) respond.send(response);
        };
    }

    /** A session on the server end of a loopback connection, and the browser on the other. */
    private static final class Rig implements AutoCloseable {
        final H2Peer peer;
        final Socket client, server;
        final Thread thread;
        final List<String> heads = new CopyOnWriteArrayList<>();
        final List<String> reports = new CopyOnWriteArrayList<>();
        final CountDownLatch idleReads = new CountDownLatch(1);

        Rig(Answerer answerer, long limit, int serverTimeoutMillis) throws Exception {
            this(exchange(answerer), limit, serverTimeoutMillis, null, H2Session.WRITE_TIMEOUT_MILLIS);
        }

        Rig(H2Session.Exchange exchange, long limit, int serverTimeoutMillis, H2Session.Budget budget, long writeTimeoutMillis) throws Exception {
            try (ServerSocket listen = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                client = new Socket(InetAddress.getLoopbackAddress(), listen.getLocalPort());
                server = listen.accept();
            }
            client.setSoTimeout((int) (SECONDS * 1000));
            server.setSoTimeout(serverTimeoutMillis);
            InputStream seen = new InputStream() {
                private final InputStream raw = server.getInputStream();
                @Override public int read() throws IOException { return timed(() -> raw.read()); }
                @Override public int read(byte[] b, int off, int len) throws IOException { return timed(() -> raw.read(b, off, len)); }
                private int timed(java.util.concurrent.Callable<Integer> read) throws IOException {
                    try { return read.call(); }
                    catch (SocketTimeoutException e) { idleReads.countDown(); throw e; }
                    catch (IOException e) { throw e; }
                    catch (Exception e) { throw new IllegalStateException(e); }
                }
            };
            H2Session session = new H2Session(seen, server.getOutputStream(), server, exchange, limit,
                    budget != null ? budget : new H2Session.Budget(() -> 2 * limit), reports::add, writeTimeoutMillis);
            // The proxy closes the browser's socket when the session returns; so does the rig.
            thread = new Thread(() -> {
                try { session.run(); }
                finally { try { server.close(); } catch (IOException ignored) { } }
            }, "h2-session-test");
            thread.setDaemon(true);
            thread.start();
            peer = new H2Peer(client.getInputStream(), client.getOutputStream());
        }

        Rig(Answerer answerer) throws Exception { this(answerer, 1 << 20, 60_000); }

        Rig(H2Session.Exchange exchange) throws Exception { this(exchange, 1 << 20, 60_000, null, H2Session.WRITE_TIMEOUT_MILLIS); }

        /** Answers every request with its head and body, noting the head. */
        static Answerer echo(List<String> heads) {
            return (head, body) -> {
                heads.add(new String(head, StandardCharsets.ISO_8859_1));
                byte[] out = Arrays.copyOf(head, head.length + body.length);
                System.arraycopy(body, 0, out, head.length, body.length);
                return concat(text("HTTP/1.1 200 OK\r\nContent-Length: " + out.length + "\r\nContent-Type: text/plain\r\n\r\n"), out);
            };
        }

        @Override public void close() throws Exception {
            client.close();
            thread.join(SECONDS * 1000);
        }
    }

    /** What a test makes the browser do. */
    @FunctionalInterface
    private interface Act { void run(H2Peer peer) throws Exception; }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] filled(int n, char c) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) c);
        return b;
    }

    public void run() {
        Harness.suite("h2 session");

        Cases.test("a request is handed over as HTTP/1.1 and its answer comes back on its stream", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads))) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/a?x=1", "example.test", "accept", "*/*"));
                H2Peer.Answer a = r.peer.await(1);
                Expect.equal(a.status, 200, "status");
                Expect.equal(a.header("content-type"), "text/plain", "a field, in lower case");
                Expect.equal(a.text(), "GET /a?x=1 HTTP/1.1\r\nHost: example.test\r\naccept: */*\r\n\r\n", "the exchange saw HTTP/1.1");
                Expect.isNull(a.header("connection"), "no connection field on HTTP/2");
            }
        });

        Cases.test("a request body arrives whole from several DATA frames, with its length announced", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads))) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("POST", "/p", "example.test"), text("0123456789"), 3, 0);
                H2Peer.Answer a = r.peer.await(1);
                Expect.isTrue(a.text().contains("Content-Length: 10\r\n\r\n0123456789"), a.text());
            }
        });

        Cases.test("a request with trailers is passed on with its body, the trailers dropped", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads))) {
                r.peer.handshake();
                r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, 1, headerBlock("/t"));
                r.peer.send(H2Frames.DATA, 0, 1, text("abc"));
                r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS | H2Frames.END_STREAM, 1,
                        new osertsuite.race.h2.Hpack.Encoder(4096).encode(List.<String[]>of(new String[]{"x-trailer", "1"})));
                H2Peer.Answer a = r.peer.await(1);
                Expect.isTrue(a.text().contains("Content-Length: 3\r\n\r\nabc"), a.text());
                Expect.isFalse(a.text().contains("x-trailer"), "the trailer stays behind");
            }
        });

        Cases.test("a header block split into CONTINUATION frames is read as one", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads))) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/c", "example.test", "x-long", "v".repeat(500)), null, 16384, 40);
                H2Peer.Answer a = r.peer.await(1);
                Expect.isTrue(a.text().contains("x-long: " + "v".repeat(500)), "the whole field arrived");
            }
        });

        Cases.test("requests run at once: one held by its exchange does not hold another", () -> {
            CountDownLatch firstHeld = new CountDownLatch(1), secondDone = new CountDownLatch(1);
            Answerer exchange = (head, body) -> {
                String h = new String(head, StandardCharsets.ISO_8859_1);
                if (h.startsWith("GET /slow")) {
                    firstHeld.countDown();
                    if (!secondDone.await(SECONDS, TimeUnit.SECONDS)) throw new IllegalStateException("never released");
                    return text("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nslow");
                }
                return text("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nfast");
            };
            try (Rig r = new Rig(exchange)) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/slow", "example.test"));
                Expect.isTrue(firstHeld.await(SECONDS, TimeUnit.SECONDS), "the first request reached its exchange");
                r.peer.open(3, H2Peer.request("GET", "/fast", "example.test"));
                Expect.equal(r.peer.await(3).text(), "fast", "the second is answered while the first is held");
                secondDone.countDown();
                Expect.equal(r.peer.await(1).text(), "slow", "then the first");
            }
        });

        Cases.test("a response waits for the browser's window and never sends more than it allows", () -> {
            try (Rig r = new Rig((head, body) -> concat(text("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n"), filled(100, 'z')))) {
                r.peer.handshake(H2Frames.SETTINGS_INITIAL_WINDOW_SIZE, 10);
                r.peer.open(1, H2Peer.request("GET", "/w", "example.test"));
                H2Peer.Answer a = r.peer.await(1, (stream, n) -> {
                    try { r.peer.windowUpdate(stream, n); } catch (IOException e) { throw new RuntimeException(e); }
                });
                Expect.equal(a.text(), "z".repeat(100), "all of it arrived");
                for (int n : a.dataFrames) Expect.isTrue(n <= 10, "a frame of " + n + " bytes in a window of 10");
                Expect.equal(a.dataFrames.size(), 10, "ten frames of ten");
            }
        });

        Cases.test("a larger initial window from the browser releases a response already waiting for room", () -> {
            try (Rig r = new Rig((head, body) -> concat(text("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n"), filled(100, 'z')))) {
                r.peer.handshake(H2Frames.SETTINGS_INITIAL_WINDOW_SIZE, 0);
                r.peer.open(1, H2Peer.request("GET", "/w", "example.test"));
                H2Frames.Frame f = r.peer.next();
                while (f.type() != H2Frames.HEADERS) f = r.peer.next();   // the headers came, and the body is waiting
                r.peer.send(H2Frames.SETTINGS, 0, 0, new byte[]{0, (byte) H2Frames.SETTINGS_INITIAL_WINDOW_SIZE, 0, 0, 0, 100});
                Expect.equal(r.peer.await(1).text(), "z".repeat(100), "the new window reached the stream already open");
            }
        });

        Cases.test("a smaller initial window takes room back from streams, and updates restore it", () -> {
            try (Rig r = new Rig((head, body) -> concat(text("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n"), filled(100, 'z')))) {
                r.peer.handshake(H2Frames.SETTINGS_INITIAL_WINDOW_SIZE, 50);
                r.peer.send(H2Frames.SETTINGS, 0, 0, new byte[]{0, (byte) H2Frames.SETTINGS_INITIAL_WINDOW_SIZE, 0, 0, 0, 10});
                r.peer.open(1, H2Peer.request("GET", "/w", "example.test"));
                H2Peer.Answer a = r.peer.await(1, (stream, n) -> {
                    try { r.peer.windowUpdate(stream, n); } catch (IOException e) { throw new RuntimeException(e); }
                });
                for (int n : a.dataFrames) Expect.isTrue(n <= 10, "a frame of " + n + " after the window was lowered to 10");
                Expect.equal(a.body.size(), 100, "all of it still arrives");
            }
        });

        Cases.test("a response is cut into frames no larger than the browser's frame size", () -> {
            try (Rig r = new Rig((head, body) -> concat(text("HTTP/1.1 200 OK\r\nContent-Length: 40000\r\n\r\n"), filled(40000, 'q')))) {
                r.peer.handshake();
                r.peer.windowUpdate(0, 1 << 20);
                r.peer.open(1, H2Peer.request("GET", "/big", "example.test"));
                H2Peer.Answer a = r.peer.await(1);
                Expect.equal(a.body.size(), 40000, "all of it");
                for (int n : a.dataFrames) Expect.isTrue(n <= H2Frames.DEFAULT_MAX_FRAME, "a frame of " + n);
            }
        });

        Cases.test("a response header block longer than a frame goes in CONTINUATION frames", () -> {
            String big = "h".repeat(40000);
            try (Rig r = new Rig((head, body) -> text("HTTP/1.1 200 OK\r\nX-Big: " + big + "\r\nContent-Length: 0\r\n\r\n"))) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/h", "example.test"));
                H2Peer.Answer a = r.peer.await(1);
                Expect.equal(a.header("x-big"), big, "the field came whole");
            }
        });

        Cases.test("a HEAD request is answered with no body", () -> {
            try (Rig r = new Rig((head, body) -> text("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nbody"))) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("HEAD", "/", "example.test"));
                H2Peer.Answer a = r.peer.await(1);
                Expect.equal(a.status, 200, "status");
                Expect.equal(a.body.size(), 0, "no body");
                Expect.equal(a.header("content-length"), "4", "the length the body would have");
            }
        });

        Cases.test("a request body past the limit is answered 413 and its stream reset, without reaching the exchange", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads), 10, 60_000)) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("POST", "/exact", "example.test"), filled(10, 'x'), 4, 0);
                Expect.equal(r.peer.await(1).status, 200, "a body of exactly the limit is accepted");
                r.peer.open(3, H2Peer.request("POST", "/up", "example.test"), filled(11, 'x'), 4, 0);
                H2Peer.Answer a = r.peer.await(3);
                Expect.equal(a.status, 413, "refused for its size");
                Expect.equal(heads.size(), 1, "only the one inside the limit reached the exchange");
                Expect.equal(r.reports.size(), 1, "the user is told");
                // The connection is still good.
                r.peer.open(5, H2Peer.request("GET", "/ok", "example.test"));
                Expect.equal(r.peer.await(5).status, 200, "the next request is answered");
            }
        });

        Cases.test("bodies held on one connection are capped together, though each is inside the limit", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads), 10, 60_000)) {
                r.peer.handshake();
                // Three requests of eight bytes each, none finished: 24 held is past twice the limit of 10.
                for (int id = 1; id <= 5; id += 2) {
                    r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, id, headerBlock("/h" + id));
                    r.peer.send(H2Frames.DATA, 0, id, filled(8, 'x'));
                }
                Expect.equal(r.peer.await(5).status, 503, "the third is refused");
                Expect.equal(r.reports.size(), 1, "and said so");
                r.peer.send(H2Frames.DATA, H2Frames.END_STREAM, 1, new byte[0]);
                Expect.equal(r.peer.await(1).status, 200, "the others are served");
            }
        });

        Cases.test("bodies are given back when their requests are done or reset, so a long connection is never refused for what it has already finished", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads), 10, 60_000)) {
                r.peer.handshake();
                for (int id = 1; id <= 9; id += 2) {
                    r.peer.open(id, H2Peer.request("POST", "/done" + id, "example.test"), filled(8, 'x'), 8, 0);
                    Expect.equal(r.peer.await(id).status, 200, "request " + id + " is served though 8 bytes each were held before it");
                }
                for (int id = 11; id <= 19; id += 2) {
                    r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, id, headerBlock("/reset" + id));
                    r.peer.send(H2Frames.DATA, 0, id, filled(8, 'x'));
                    r.peer.reset(id, H2Frames.CANCEL);
                }
                r.peer.open(21, H2Peer.request("POST", "/after", "example.test"), filled(8, 'x'), 8, 0);
                Expect.equal(r.peer.await(21).status, 200, "and after five resets");
                Expect.isTrue(r.reports.isEmpty(), "nothing was refused");
            }
        });

        Cases.test("a malformed request resets its stream and leaves the connection and its other streams alone", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads))) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/a b", "example.test"));
                H2Peer.Answer bad = r.peer.await(1);
                Expect.equal(bad.resetCode, H2Frames.PROTOCOL_ERROR, "reset with a protocol error");
                Expect.isTrue(heads.isEmpty(), "never reached the exchange");
                r.peer.open(3, H2Peer.request("GET", "/fine", "example.test"));
                Expect.equal(r.peer.await(3).status, 200, "the next one is answered");
            }
        });

        Cases.test("a dropped request ends its stream with CANCEL", () -> {
            try (Rig r = new Rig((head, body) -> null)) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/drop", "example.test"));
                Expect.equal(r.peer.await(1).resetCode, H2Frames.CANCEL, "cancelled");
            }
        });

        Cases.test("an exchange that fails ends its stream with INTERNAL_ERROR and the connection goes on", () -> {
            Answerer exchange = (head, body) -> {
                if (new String(head, StandardCharsets.ISO_8859_1).startsWith("GET /boom")) throw new IllegalStateException("boom");
                return text("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
            };
            try (Rig r = new Rig(exchange)) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/boom", "example.test"));
                Expect.equal(r.peer.await(1).resetCode, H2Frames.INTERNAL_ERROR, "failed");
                r.peer.open(3, H2Peer.request("GET", "/ok", "example.test"));
                Expect.equal(r.peer.await(3).status, 200, "the next one is answered");
            }
        });

        Cases.test("an answer that is not HTTP ends its stream rather than being sent", () -> {
            try (Rig r = new Rig((head, body) -> text("this is not a response"))) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/x", "example.test"));
                Expect.equal(r.peer.await(1).resetCode, H2Frames.INTERNAL_ERROR, "reset");
            }
        });

        Cases.test("SETTINGS and PING are acknowledged", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.peer.handshake();
                r.peer.send(H2Frames.PING, 0, 0, text("12345678"));
                r.peer.send(H2Frames.SETTINGS, 0, 0, new byte[0]);
                boolean ping = false, settings = false;
                while (!(ping && settings)) {
                    H2Frames.Frame f = r.peer.next();
                    if (f.type() == H2Frames.PING && f.has(H2Frames.ACK)) { ping = true; Expect.equal(new String(f.payload(), StandardCharsets.ISO_8859_1), "12345678", "the same eight bytes"); }
                    if (f.type() == H2Frames.SETTINGS && f.has(H2Frames.ACK)) settings = true;
                }
            }
        });

        Cases.test("a connection that does not begin with the preface is refused and closed", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.client.getOutputStream().write(text("GET / HTTP/1.1\r\nHost: \r\n"));   // 24 bytes: all of them read before the refusal
                Expect.equal(r.peer.awaitGoAway(), H2Frames.PROTOCOL_ERROR, "GOAWAY with a protocol error");
                Expect.isTrue(r.peer.awaitClose(), "then the connection ends");
            }
        });

        Cases.test("every breach of the connection's rules ends it with the error that names it", () -> {
            record Breach(String what, int code, Act act) {}
            List<Breach> breaches = List.of(
                new Breach("a frame larger than the size agreed", H2Frames.FRAME_SIZE_ERROR, p -> p.sendRaw(Arrays.copyOf(H2Frames.encode(H2Frames.DATA, 0, 1, new byte[H2Frames.DEFAULT_MAX_FRAME + 1]), 9))),
                new Breach("a request on an even stream", H2Frames.PROTOCOL_ERROR, p -> p.open(2, H2Peer.request("GET", "/", "e"))),
                new Breach("DATA on stream 0", H2Frames.PROTOCOL_ERROR, p -> p.send(H2Frames.DATA, 0, 0, new byte[1])),
                new Breach("DATA on a stream never opened", H2Frames.PROTOCOL_ERROR, p -> p.send(H2Frames.DATA, 0, 7, new byte[1])),
                new Breach("a PUSH_PROMISE from a browser", H2Frames.PROTOCOL_ERROR, p -> p.send(H2Frames.PUSH_PROMISE, H2Frames.END_HEADERS, 1, new byte[4])),
                new Breach("a CONTINUATION with nothing to continue", H2Frames.PROTOCOL_ERROR, p -> p.send(H2Frames.CONTINUATION, H2Frames.END_HEADERS, 1, new byte[1])),
                new Breach("a window increment of 0 on the connection", H2Frames.PROTOCOL_ERROR, p -> p.windowUpdate(0, 0)),
                new Breach("a connection window past 2^31-1", H2Frames.FLOW_CONTROL_ERROR, p -> p.windowUpdate(0, Integer.MAX_VALUE)),
                new Breach("SETTINGS on a stream", H2Frames.PROTOCOL_ERROR, p -> p.send(H2Frames.SETTINGS, 0, 1, new byte[0])),
                new Breach("SETTINGS that are not a multiple of six bytes", H2Frames.FRAME_SIZE_ERROR, p -> p.send(H2Frames.SETTINGS, 0, 0, new byte[5])),
                new Breach("an initial window past 2^31-1", H2Frames.FLOW_CONTROL_ERROR, p -> p.send(H2Frames.SETTINGS, 0, 0, new byte[]{0, 4, (byte) 0x80, 0, 0, 0})),
                new Breach("a frame size below 16384", H2Frames.PROTOCOL_ERROR, p -> p.send(H2Frames.SETTINGS, 0, 0, new byte[]{0, 5, 0, 0, 0, 100})),
                new Breach("a PING of the wrong size", H2Frames.FRAME_SIZE_ERROR, p -> p.send(H2Frames.PING, 0, 0, new byte[3])),
                new Breach("a reset of a stream never opened", H2Frames.PROTOCOL_ERROR, p -> p.reset(9, 0)),
                new Breach("a block of HPACK that does not decode", H2Frames.COMPRESSION_ERROR, p -> p.send(H2Frames.HEADERS, H2Frames.END_HEADERS, 1, new byte[]{(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0x7f})),
                new Breach("padding longer than the frame", H2Frames.PROTOCOL_ERROR, p -> p.send(H2Frames.HEADERS, H2Frames.END_HEADERS | H2Frames.PADDED, 1, new byte[]{(byte) 200, (byte) 0x82})));
            for (Breach b : breaches) {
                try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                    r.peer.handshake();
                    b.act().run(r.peer);
                    Expect.equal(r.peer.awaitGoAway(), b.code(), b.what());
                    Expect.isTrue(r.peer.awaitClose(), b.what() + ": then the connection ends");
                }
            }
        });

        Cases.test("a frame in the middle of a header block ends the connection, and a stream number that goes back refuses only that stream", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.peer.handshake();
                r.peer.send(H2Frames.HEADERS, 0, 1, new byte[]{(byte) 0x82});
                r.peer.send(H2Frames.PING, 0, 0, new byte[8]);
                Expect.equal(r.peer.awaitGoAway(), H2Frames.PROTOCOL_ERROR, "a PING between HEADERS and CONTINUATION");
            }
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.peer.handshake();
                r.peer.open(5, H2Peer.request("GET", "/", "e"));
                r.peer.await(5);
                r.peer.open(3, H2Peer.request("GET", "/", "e"));
                Expect.equal(r.peer.await(3).resetCode, H2Frames.STREAM_CLOSED, "stream 3 after stream 5 is a closed stream: only it is refused");
                r.peer.open(7, H2Peer.request("GET", "/", "e"));
                Expect.equal(r.peer.await(7).status, 200, "and the connection goes on");
            }
        });

        Cases.test("a header block above the limit ends the connection", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.peer.handshake();
                r.peer.send(H2Frames.HEADERS, 0, 1, new byte[1]);
                int sent = 0;
                while (sent <= H2Session.MAX_HEADER_BYTES) {
                    r.peer.send(H2Frames.CONTINUATION, 0, 1, new byte[H2Frames.DEFAULT_MAX_FRAME]);
                    sent += H2Frames.DEFAULT_MAX_FRAME;
                }
                Expect.equal(r.peer.awaitGoAway(), H2Frames.ENHANCE_YOUR_CALM, "told to calm down");
            }
        });

        Cases.test("a header list that decodes past the limit is answered 431 and the connection goes on", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads))) {
                r.peer.handshake();
                // One field of 4000 bytes goes into the table and is then named seventy times, one byte each:
                // a small block that decodes to far more than the limit.
                java.io.ByteArrayOutputStream block = new java.io.ByteArrayOutputStream();
                block.writeBytes(new osertsuite.race.h2.Hpack.Encoder(4096).encode(H2Peer.request("GET", "/", "example.test")));
                block.writeBytes(new byte[]{0x40, 3, 'x', '-', 'a', 0x7f, (byte) 0xA1, 0x1E});
                block.writeBytes(filled(4000, 'a'));
                for (int i = 0; i < 70; i++) block.write(0xBE);
                r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS | H2Frames.END_STREAM, 1, block.toByteArray());
                Expect.equal(r.peer.await(1).status, 431, "refused for its headers");
                Expect.isTrue(heads.isEmpty(), "never reached the exchange");
                Expect.equal(r.reports.size(), 1, "and said so");
                r.peer.open(3, H2Peer.request("GET", "/next", "example.test"));
                Expect.equal(r.peer.await(3).status, 200, "the next request is answered");
            }
        });

        Cases.test("a stream past the open-stream limit is refused, and the connection goes on", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.peer.handshake();
                // Open the limit's worth of streams and leave each waiting for a body.
                for (int i = 0; i < H2Session.MAX_CONCURRENT_STREAMS; i++) {
                    r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, 1 + 2 * i, headerBlock("/open" + i));
                }
                int extra = 1 + 2 * H2Session.MAX_CONCURRENT_STREAMS;
                r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, extra, headerBlock("/extra"));
                H2Peer.Answer a = r.peer.await(extra);
                Expect.equal(a.resetCode, H2Frames.REFUSED_STREAM, "refused");
                // Finish one of the open ones: it is answered, which also shows the table survived.
                r.peer.send(H2Frames.DATA, H2Frames.END_STREAM, 1, new byte[0]);
                Expect.equal(r.peer.await(1).status, 200, "an open stream is still served");
            }
        });

        Cases.test("a reset from the browser frees the slot of a request not yet whole", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.peer.handshake();
                for (int i = 0; i < H2Session.MAX_CONCURRENT_STREAMS; i++) {
                    r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, 1 + 2 * i, headerBlock("/open" + i));
                }
                r.peer.reset(1, H2Frames.CANCEL);
                int next = 1 + 2 * H2Session.MAX_CONCURRENT_STREAMS;
                r.peer.open(next, H2Peer.request("GET", "/after", "example.test"));
                Expect.equal(r.peer.await(next).status, 200, "the freed slot is used");
            }
        });

        Cases.test("a reset from the browser while a response waits for window ends that response only", () -> {
            Answerer exchange = (head, body) -> new String(head, StandardCharsets.ISO_8859_1).startsWith("GET /w")
                    ? concat(text("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n"), filled(100, 'z'))
                    : text("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
            try (Rig r = new Rig(exchange)) {
                r.peer.handshake(H2Frames.SETTINGS_INITIAL_WINDOW_SIZE, 0);
                r.peer.open(1, H2Peer.request("GET", "/w", "example.test"));
                H2Frames.Frame f = r.peer.next();
                while (f.type() != H2Frames.HEADERS) f = r.peer.next();   // the headers came; the body waits for window that never comes
                r.peer.reset(1, H2Frames.CANCEL);
                r.peer.open(3, H2Peer.request("GET", "/other", "example.test"));
                Expect.equal(r.peer.await(3).status, 200, "the connection still works");
            }
        });

        Cases.test("an answer is sent as soon as the exchange gives it, not when the exchange returns", () -> {
            CountDownLatch release = new CountDownLatch(1);
            H2Session.Exchange exchange = (head, body, respond) -> {
                respond.send(text("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"));
                // What the proxy does after answering (telling its listeners) goes on here, and must not hold the browser.
                if (!release.await(SECONDS, TimeUnit.SECONDS)) throw new IllegalStateException("never released");
            };
            try (Rig r = new Rig(exchange)) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/first", "example.test"));
                Expect.equal(r.peer.await(1).text(), "ok", "the browser has its answer while the exchange is still running");
                release.countDown();
            }
        });

        Cases.test("a GOAWAY from the browser lets the streams already open be answered, refuses new ones, and then ends the session", () -> {
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            Answerer exchange = (head, body) -> {
                entered.countDown();
                if (!release.await(SECONDS, TimeUnit.SECONDS)) throw new IllegalStateException("never released");
                return text("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\ndone");
            };
            try (Rig r = new Rig(exchange)) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/open", "example.test"));
                Expect.isTrue(entered.await(SECONDS, TimeUnit.SECONDS), "held by its exchange");
                r.peer.send(H2Frames.GOAWAY, 0, 0, new byte[8]);
                r.peer.open(3, H2Peer.request("GET", "/late", "example.test"));
                Expect.equal(r.peer.await(3).resetCode, H2Frames.REFUSED_STREAM, "a stream opened after the GOAWAY is refused");
                Expect.isTrue(r.thread.isAlive(), "the session waits for the stream that is open");
                release.countDown();
                Expect.equal(r.peer.await(1).text(), "done", "which is answered");
                r.thread.join(SECONDS * 1000);
                Expect.isFalse(r.thread.isAlive(), "and then the session ends");
            }
        });

        Cases.test("a connection with no streams open ends at once on the browser's GOAWAY", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.peer.handshake();
                r.peer.send(H2Frames.GOAWAY, 0, 0, new byte[8]);
                r.thread.join(SECONDS * 1000);
                Expect.isFalse(r.thread.isAlive(), "the session returned");
            }
        });

        Cases.test("the bodies held are counted across connections: a second connection is refused what the first has used", () -> {
            H2Session.Budget shared = new H2Session.Budget(() -> 20);
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig a = new Rig(exchange(Rig.echo(heads)), 1 << 20, 60_000, shared, H2Session.WRITE_TIMEOUT_MILLIS);
                 Rig b = new Rig(exchange(Rig.echo(heads)), 1 << 20, 60_000, shared, H2Session.WRITE_TIMEOUT_MILLIS)) {
                a.peer.handshake();
                b.peer.handshake();
                a.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, 1, headerBlock("/a"));
                a.peer.send(H2Frames.DATA, 0, 1, filled(12, 'x'));
                // A's frames are read in order: once its PING is answered, its 12 bytes have been taken from the budget.
                a.peer.send(H2Frames.PING, 0, 0, new byte[8]);
                H2Frames.Frame f = a.peer.next();
                while (!(f.type() == H2Frames.PING && f.has(H2Frames.ACK))) f = a.peer.next();
                b.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, 1, headerBlock("/b"));
                b.peer.send(H2Frames.DATA, 0, 1, filled(12, 'y'));
                Expect.equal(b.peer.await(1).status, 503, "the second connection is turned away: 24 is past the 20 they share");
                Expect.equal(b.reports.size(), 1, "and the user is told");
                a.peer.send(H2Frames.DATA, H2Frames.END_STREAM, 1, new byte[0]);
                Expect.equal(a.peer.await(1).status, 200, "the first finishes");
                b.peer.open(3, H2Peer.request("POST", "/b2", "example.test"), filled(12, 'y'), 12, 0);
                Expect.equal(b.peer.await(3).status, 200, "and what it held is there for the second to use");
                // The session gives a stream's bytes back just after it writes the answer, so the peer can read the
                // answer first: wait for the release instead of reading the count in that gap.
                long limit = System.nanoTime() + SECONDS * 1_000_000_000L;
                while (shared.held() != 0L && System.nanoTime() < limit) Thread.sleep(10);
                Expect.equal(shared.held(), 0L, "everything is given back");
            }
        });

        Cases.test("a browser that stops reading is given up on, which ends the session and wakes everything waiting on it", () -> {
            byte[] huge = new byte[32 << 20];
            Arrays.fill(huge, (byte) 'h');
            byte[] head = text("HTTP/1.1 200 OK\r\nContent-Length: " + huge.length + "\r\n\r\n");
            try (Rig r = new Rig(exchange((h, b) -> concat(head, huge)), 1 << 20, 60_000, null, 300)) {
                r.peer.handshake(H2Frames.SETTINGS_INITIAL_WINDOW_SIZE, 1 << 30);
                r.peer.windowUpdate(0, 1 << 30);
                r.peer.open(1, H2Peer.request("GET", "/huge", "example.test"));
                // The browser reads nothing: the socket buffers fill, the write stops, and after 300 ms the watchdog ends the connection.
                r.thread.join(SECONDS * 1000);
                Expect.isFalse(r.thread.isAlive(), "the session ended though the browser never read or closed");
            }
        });

        Cases.test("a GOAWAY from the browser ends the session", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()))) {
                r.peer.handshake();
                r.peer.send(H2Frames.GOAWAY, 0, 0, new byte[8]);
                r.thread.join(SECONDS * 1000);
                Expect.isFalse(r.thread.isAlive(), "the session returned");
            }
        });

        Cases.test("a browser that vanishes ends the session with its exchanges still running, and they cannot write", () -> {
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            Answerer exchange = (head, body) -> {
                entered.countDown();
                release.await(SECONDS, TimeUnit.SECONDS);
                return text("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
            };
            Rig r = new Rig(exchange);
            r.peer.handshake();
            r.peer.open(1, H2Peer.request("GET", "/held", "example.test"));
            Expect.isTrue(entered.await(SECONDS, TimeUnit.SECONDS), "held");
            r.client.close();
            r.thread.join(SECONDS * 1000);
            release.countDown();
            Expect.isFalse(r.thread.isAlive(), "the session ended with the connection");
            r.server.close();
        });

        Cases.test("a connection with nothing in hand ends when it goes quiet", () -> {
            try (Rig r = new Rig(Rig.echo(new ArrayList<>()), 1 << 20, 50)) {
                r.peer.handshake();
                r.thread.join(SECONDS * 1000);
                Expect.isFalse(r.thread.isAlive(), "ended on its own");
            }
        });

        Cases.test("a connection waiting on an exchange is not ended by its own quiet", () -> {
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            Answerer exchange = (head, body) -> {
                entered.countDown();
                if (!release.await(SECONDS, TimeUnit.SECONDS)) throw new IllegalStateException("never released");
                return text("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok");
            };
            try (Rig r = new Rig(exchange, 1 << 20, 50)) {
                r.peer.handshake();
                r.peer.open(1, H2Peer.request("GET", "/held", "example.test"));
                Expect.isTrue(entered.await(SECONDS, TimeUnit.SECONDS), "held by its exchange");
                Expect.isTrue(r.idleReads.await(SECONDS, TimeUnit.SECONDS), "the server's read timed out while it waited");
                Expect.isTrue(r.thread.isAlive(), "and the session carried on");
                release.countDown();
                Expect.equal(r.peer.await(1).text(), "ok", "the answer still reaches the browser");
            }
        });

        Cases.test("a padded DATA frame is read without its padding, and all of it counted against the window", () -> {
            List<String> heads = new CopyOnWriteArrayList<>();
            try (Rig r = new Rig(Rig.echo(heads))) {
                r.peer.handshake();
                r.peer.send(H2Frames.HEADERS, H2Frames.END_HEADERS, 1, headerBlock("/pad"));
                byte[] data = new byte[1 + 3 + 4];
                data[0] = 4;
                System.arraycopy(text("abc"), 0, data, 1, 3);
                r.peer.send(H2Frames.DATA, H2Frames.END_STREAM | H2Frames.PADDED, 1, data);
                H2Peer.Answer a = r.peer.await(1);
                Expect.isTrue(a.text().endsWith("\r\n\r\nabc"), a.text());
                int credit = 0;
                for (H2Frames.Frame f : r.peer.sideFrames()) if (f.type() == H2Frames.WINDOW_UPDATE && f.stream() == 0) credit += H2Frames.readInt32(f.payload(), 0);
                Expect.equal(credit, H2Session.CONNECTION_WINDOW_BONUS + data.length, "the connection window gets the whole frame back, padding too");
            }
        });
    }

    /** A request's header block for a POST to {@code path}, as the HPACK a browser would send it. */
    private static byte[] headerBlock(String path) throws Exception {
        return new osertsuite.race.h2.Hpack.Encoder(4096).encode(H2Peer.request("POST", path, "example.test"));
    }
}
