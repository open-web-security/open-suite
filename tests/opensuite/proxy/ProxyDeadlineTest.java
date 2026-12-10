package opensuite.proxy;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * The proxy's socket timeout is per read, so a client that trickles a
 * head or a body a byte at a time, each byte just inside the idle
 * timeout, could hold its connection (and one of the listener's
 * permits) indefinitely. Each head and body gets an overall deadline
 * as well, after which the connection ends.
 */
public final class ProxyDeadlineTest {

    /** An endless stream delivering one byte every {@code pauseMs}. */
    private static InputStream trickle(byte[] first, long pauseMs) {
        return new InputStream() {
            private int at;
            @Override public int read() {
                try { Thread.sleep(pauseMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                int b = first[at % first.length] & 0xFF;
                at++;
                return b;
            }
            @Override public int read(byte[] b, int off, int len) {
                int one = read();
                b[off] = (byte) one;
                return 1;
            }
        };
    }

    public void run() {
        Harness.suite("proxy absolute deadlines");

        Harness.test("a head trickled past its deadline is abandoned, not read whole eventually", () -> {
            long before = ProxyServer.headDeadlineMs;
            ProxyServer.headDeadlineMs = 250;
            try {
                InputStream in = trickle("GET / HTTP/1.1\r\nHost: t\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1), 60);
                byte[] head = ProxyServer.readHead(in);
                Expect.equal(head.length, 0, "the trickled head is refused at the deadline");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { ProxyServer.headDeadlineMs = before; }
        });

        Harness.test("a body trickled past its deadline is refused instead of forwarded late", () -> {
            long before = ProxyServer.bodyDeadlineMs;
            ProxyServer.bodyDeadlineMs = 300;
            try {
                HttpMessage head = new HttpMessage(Bytes.bytes(
                        "POST /x HTTP/1.1\r\nHost: t\r\nContent-Length: 100000\r\n\r\n"));
                InputStream in = trickle("0123456789".getBytes(StandardCharsets.ISO_8859_1), 40);
                Method readBody = ProxyServer.class.getDeclaredMethod("readBody", InputStream.class, HttpMessage.class);
                readBody.setAccessible(true);
                boolean[] refused = new boolean[1];
                Thread t = new Thread(() -> {
                    try {
                        readBody.invoke(null, in, head);
                    } catch (Exception e) {
                        refused[0] = e.getCause() instanceof SocketTimeoutException;
                    }
                });
                t.setDaemon(true);
                long start = System.nanoTime();
                t.start();
                t.join(5000);
                long millis = (System.nanoTime() - start) / 1_000_000;
                Expect.isFalse(t.isAlive(), "the body read ended at the deadline instead of trickling on");
                Expect.isTrue(refused[0], "the trickled body is refused at the deadline");
                Expect.isTrue(millis < 5000, "refused promptly, took " + millis + " ms");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { ProxyServer.bodyDeadlineMs = before; }
        });

        Harness.test("an ordinary head and body inside the deadlines are read as before", () -> {
            try {
                byte[] head = ProxyServer.readHead(new ByteArrayInputStream(
                        "GET / HTTP/1.1\r\nHost: t\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)));
                Expect.isTrue(new String(head, StandardCharsets.ISO_8859_1).startsWith("GET /"), "head read whole");
                Method readBody = ProxyServer.class.getDeclaredMethod("readBody", InputStream.class, HttpMessage.class);
                readBody.setAccessible(true);
                HttpMessage msg = new HttpMessage(Bytes.bytes("POST /x HTTP/1.1\r\nHost: t\r\nContent-Length: 5\r\n\r\n"));
                byte[] body = (byte[]) readBody.invoke(null,
                        new ByteArrayInputStream("hello".getBytes(StandardCharsets.ISO_8859_1)), msg);
                Expect.equal(Bytes.str(body), "hello", "body read whole");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
