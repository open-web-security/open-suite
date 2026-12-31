package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * The proxy's socket timeout is per read, so a client that trickles a
 * head or a body a byte at a time, each byte just inside the idle
 * timeout, could hold its connection (and one of the listener's
 * permits) indefinitely. Each head gets an overall deadline as well,
 * counted from its first byte. Bodies do not: a slow but steady upload
 * is real traffic, and the idle timeout still ends one that stops.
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

        Harness.test("a head's clock starts at its first byte, not while the connection waits", () -> {
            long before = ProxyServer.headDeadlineMs;
            ProxyServer.headDeadlineMs = 250;
            try {
                byte[] req = "GET / HTTP/1.1\r\nHost: t\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
                InputStream in = new InputStream() {
                    private int at;
                    @Override public int read() {
                        if (at == 0) { try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
                        return at < req.length ? req[at++] & 0xFF : -1;
                    }
                };
                byte[] head = ProxyServer.readHead(in);
                Expect.isTrue(new String(head, StandardCharsets.ISO_8859_1).startsWith("GET /"),
                        "a head sent after a quiet spell longer than the deadline is read whole");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { ProxyServer.headDeadlineMs = before; }
        });

        Harness.test("a slow upload that keeps arriving is read whole: bodies have no overall deadline", () -> {
            long before = ProxyServer.headDeadlineMs;
            ProxyServer.headDeadlineMs = 100;
            try {
                HttpMessage head = new HttpMessage(Bytes.bytes(
                        "POST /x HTTP/1.1\r\nHost: t\r\nContent-Length: 20\r\n\r\n"));
                InputStream in = trickle("0123456789".getBytes(StandardCharsets.ISO_8859_1), 25);
                Method readBody = ProxyServer.class.getDeclaredMethod("readBody", InputStream.class, HttpMessage.class);
                readBody.setAccessible(true);
                byte[] body = (byte[]) readBody.invoke(null, in, head);
                Expect.equal(Bytes.str(body), "01234567890123456789", "the whole body arrives, however long it took");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { ProxyServer.headDeadlineMs = before; }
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
