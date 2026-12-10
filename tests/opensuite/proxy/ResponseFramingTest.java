package opensuite.proxy;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/**
 * When the browser's connection may carry another exchange.
 *
 * <p>A response with no Content-Length and no chunked encoding is delimited by
 * the connection closing. The proxy relayed such a response and then kept the
 * connection, so the browser had no way to tell where the body ended and read
 * the next response as part of it. A 200 that says nothing about its length is
 * the case that broke; the framed cases and the bodiless ones must keep the
 * connection as they did.
 */
public final class ResponseFramingTest {

    public void run() {
        Harness.suite("response framing");

        Harness.test("an unframed response ends the connection; a framed one keeps it", () -> {
            HttpMessage get = req("GET", "/");
            HttpMessage head = req("HEAD", "/");

            // Unframed: no Content-Length, no chunked. Only the close ends it.
            Expect.isFalse(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nhello")),
                    "a 200 with neither Content-Length nor chunked ends the connection");

            // Framed by Content-Length.
            Expect.isTrue(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello")),
                    "a Content-Length response may be followed by another");

            // Framed by chunked encoding, even when the proxy kept the framing.
            Expect.isTrue(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n")),
                    "a chunked response may be followed by another");

            // Bodiless statuses, and a HEAD whose body was never going to come.
            Expect.isTrue(ProxyServer.keepConnectionAfter(get, resp("HTTP/1.1 204 No Content\r\n\r\n")),
                    "204 carries no body");
            Expect.isTrue(ProxyServer.keepConnectionAfter(get, resp("HTTP/1.1 304 Not Modified\r\n\r\n")),
                    "304 carries no body");
            Expect.isTrue(ProxyServer.keepConnectionAfter(head, resp("HTTP/1.1 200 OK\r\n\r\n")),
                    "a HEAD response has no body to end");

            // The server asking to close wins over any framing.
            Expect.isFalse(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nConnection: close\r\n\r\nhello")),
                    "Connection: close is obeyed");
            Expect.isFalse(ProxyServer.keepConnectionAfter(get,
                    resp("HTTP/1.1 200 OK\r\nContent-Length: 5\r\nConnection: Close\r\n\r\nhello")),
                    "and it is matched without regard to case");
        });
    }

    private static HttpMessage req(String method, String path) {
        return new HttpMessage(Bytes.bytes(method + " " + path + " HTTP/1.1\r\nHost: example.test\r\n\r\n"));
    }

    private static HttpMessage resp(String raw) {
        return new HttpMessage(Bytes.bytes(raw));
    }
}
