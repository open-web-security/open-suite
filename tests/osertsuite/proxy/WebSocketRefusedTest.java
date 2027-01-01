package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** A server that answers a WebSocket upgrade with an ordinary response: the browser and the history get all of it. */
public final class WebSocketRefusedTest {

    private static final String WHY = "{\"error\":\"token expired\"}";

    public void run() {
        Harness.suite("websocket refused");

        test("a refusal with a Content-Length arrives with its body", () -> {
            Seen s = upgradeAnswered("HTTP/1.1 403 Forbidden\r\nContent-Length: " + WHY.length() + "\r\n\r\n", WHY, true);
            Expect.equal(s.status, 403, "the server's status");
            Expect.equal(s.body, WHY, "the body the browser got");
            Expect.equal(s.recorded, WHY, "the body in the history");
            Expect.isTrue(s.head.toLowerCase().contains("connection: close"), "the browser is told the connection ends: " + s.head);
            Expect.isFalse(s.recordedHead.toLowerCase().contains("connection: close"), "the history has the head as the server sent it: " + s.recordedHead);
        });

        test("a chunked refusal arrives whole", () -> {
            Seen s = upgradeAnswered("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n",
                    Integer.toHexString(WHY.length()) + "\r\n" + WHY + "\r\n0\r\n\r\n", true);
            Expect.equal(s.body, WHY, "the body the browser got");
            Expect.equal(s.recorded, WHY, "the body in the history");
        });

        test("a refusal that ends with the connection arrives whole", () -> {
            Seen s = upgradeAnswered("HTTP/1.1 400 Bad Request\r\n\r\n", WHY, false);
            Expect.equal(s.body, WHY, "the body the browser got");
            Expect.equal(s.recorded, WHY, "the body in the history");
        });

        test("a refusal larger than the body limit is not handed on as a whole one", () -> {
            long before = HttpClient.bodyLimitBytes;
            HttpClient.bodyLimitBytes = 10;
            try {
                Seen s = upgradeAnswered("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n",
                        Integer.toHexString(WHY.length()) + "\r\n" + WHY + "\r\n0\r\n\r\n", true);
                Expect.equal(s.body, "a\r\n" + WHY.substring(0, 10) + "\r\n", "what was kept as one chunk, and no last chunk");
                Expect.equal(s.recorded, WHY.substring(0, 10), "the part kept is in the history");
                Expect.isTrue(s.notes.contains("not whole"), "and the history says it is a part: " + s.notes);
            } finally { HttpClient.bodyLimitBytes = before; }
        });

        test("a server that leaves before its body ends the exchange, with what it did send", () -> {
            Seen s = upgradeAnswered("HTTP/1.1 403 Forbidden\r\nContent-Length: 100\r\n\r\n", "part", false);
            Expect.equal(s.status, 403, "the server's status");
            Expect.equal(s.body, "part", "what arrived is handed on");
        });

        test("a body that stops coming, or an event stream that never stops, ends in time and as unfinished", () -> {
            long before = ProxyServer.refusalMs;
            ProxyServer.refusalMs = 300;
            try {
                Seen s = upgradeAnswered("HTTP/1.1 403 Forbidden\r\nContent-Length: 100\r\n\r\n", "part", true);
                Expect.equal(s.body, "4\r\npart\r\n", "one chunk and no last chunk, so it is not taken for the whole");
                Expect.equal(s.recorded, "part", "what arrived is in the history");
                Expect.isTrue(s.notes.contains("not whole"), "which says so: " + s.notes);

                Seen stream = upgradeAnswered("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n", null, true);
                Expect.isTrue(stream.recorded.startsWith("data: x"), "the events that came in time are in the history");
                Expect.isTrue(stream.notes.contains("not whole"), "which says there were more: " + stream.notes);
            } finally { ProxyServer.refusalMs = before; }
        });

        test("a malformed body still leaves the server's status and headers", () -> {
            Seen s = upgradeAnswered("HTTP/1.1 403 Forbidden\r\nX-Why: expired\r\nTransfer-Encoding: chunked\r\n\r\n", "1".repeat(9000), true);
            Expect.isTrue(s.status == 403 && s.head.contains("X-Why: expired"), "the head arrives: " + s.head);
            Expect.isTrue(s.notes.contains("not whole"), "and the history says the body did not: " + s.notes);
        });

        test("a browser that leaves before the answer does not keep it out of the history", () -> {
            try (ServerSocket origin = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()); ProxyRig rig = new ProxyRig();
                 Socket c = new Socket(InetAddress.getLoopbackAddress(), rig.port)) {
                c.getOutputStream().write(upgradeTo(origin.getLocalPort()));
                try (Socket s = origin.accept()) {
                    untilBlankLine(s.getInputStream());
                    c.setSoLinger(true, 0);
                    c.close();   // reset, so the proxy's write to it fails
                    s.getOutputStream().write(("HTTP/1.1 403 Forbidden\r\nContent-Length: " + WHY.length() + "\r\n\r\n" + WHY)
                            .getBytes(StandardCharsets.ISO_8859_1));
                    Expect.isTrue(rig.awaitLogged(1), "the refusal is in the history");
                }
            }
        });

        test("an interim answer is passed over for the one that counts", () -> {
            Seen s = upgradeAnswered("HTTP/1.1 103 Early Hints\r\nLink: </a.css>\r\n\r\nHTTP/1.1 403 Forbidden\r\nContent-Length: " + WHY.length() + "\r\n\r\n", WHY, true);
            Expect.equal(s.status + " " + s.body, "403 " + WHY, "the refusal behind it");
            Expect.equal(upgradeAnswered("HTTP/1.1 103 Early Hints\r\n\r\nHTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n", "", false).status,
                    101, "the upgrade behind it");
        });
    }

    /** What the browser received and what the history kept. */
    private record Seen(int status, String head, String body, String recordedHead, String recorded, String notes) {}

    /** {@code body} null: events without end. */
    private static Seen upgradeAnswered(String head, String body, boolean stayOpen) throws Exception {
        try (ServerSocket origin = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()); ProxyRig rig = new ProxyRig()) {
            Thread.ofVirtual().start(() -> {
                try (Socket s = origin.accept()) {
                    untilBlankLine(s.getInputStream());
                    s.getOutputStream().write((head + (body == null ? "" : body)).getBytes(StandardCharsets.ISO_8859_1));
                    while (body == null) { s.getOutputStream().write("data: x\n\n".getBytes(StandardCharsets.ISO_8859_1)); Thread.sleep(5); }
                    s.getOutputStream().flush();
                    if (stayOpen) s.getInputStream().read();   // a kept connection: its end does not end the body
                } catch (Exception ignored) { }
            });
            try (Socket c = new Socket(InetAddress.getLoopbackAddress(), rig.port)) {
                c.setSoTimeout(10_000);
                c.getOutputStream().write(upgradeTo(origin.getLocalPort()));
                c.getOutputStream().flush();
                String gotHead = untilBlankLine(c.getInputStream());
                String raw = new String(c.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
                Expect.isTrue(rig.awaitLogged(1), "the exchange is in the history");
                LogEntry e = rig.ctx.store().all().get(0);
                String recorded = new String(e.response().body(), StandardCharsets.ISO_8859_1);
                String whole = new String(e.response().raw(), StandardCharsets.ISO_8859_1);
                return new Seen(Integer.parseInt(gotHead.substring(9, 12)), gotHead, raw,
                        whole.substring(0, whole.length() - recorded.length()), recorded, e.notes());
            }
        }
    }

    private static byte[] upgradeTo(int port) {
        String host = "127.0.0.1:" + port;
        return ("GET http://" + host + "/ws HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\n"
                + "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String untilBlankLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) break;
        }
        return sb.toString();
    }

    private interface Body { void run() throws Exception; }

    private static void test(String name, Body body) {
        Harness.test(name, () -> {
            try { body.run(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
