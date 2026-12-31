package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * The Java HTTP/2 client refuses an answer carrying a header HTTP/2 does not
 * allow (issue 82: "Prohibited header name 'keep-alive'"). A request that is
 * safe to repeat is sent again over HTTP/1.1; any other is never sent twice.
 */
public final class Http2RefusedHeaderTest {

    public void run() {
        Harness.suite("HTTP/2 answer with a forbidden header");

        Harness.test("the refused header is read from the client's error", () -> {
            Expect.equal(HttpClient.refusedHeader("malformed response: Prohibited header name 'keep-alive'"), "keep-alive", "keep-alive");
            Expect.equal(HttpClient.refusedHeader("Prohibited header name 'transfer-encoding'"), "transfer-encoding", "transfer-encoding");
            Expect.isNull(HttpClient.refusedHeader("Connection refused"), "another error");
            Expect.isNull(HttpClient.refusedHeader(null), "no error");
        });

        Harness.test("a POST is not sent again, and the error says why and what to do", () -> {
            try (java.net.ServerSocket never = new java.net.ServerSocket(0)) {
                never.setSoTimeout(300);
                HttpService svc = new HttpService("127.0.0.1", never.getLocalPort(), false);
                HttpClient.Options opt = new HttpClient.Options();
                opt.mode = HttpMode.HTTP_2;
                HttpMessage post = new HttpMessage("POST /pay HTTP/1.1\r\nHost: x\r\nContent-Length: 1\r\n\r\na".getBytes());
                HttpClient.Result refused = new HttpClient.Result();
                refused.error = "malformed response: Prohibited header name 'keep-alive'";
                HttpClient.Result r = new HttpClient().overHttp1IfRefused(svc, post, opt, refused);
                Expect.isFalse(r.ok(), "no answer");
                Expect.isTrue(r.error.contains("'keep-alive'"), "names the header: " + r.error);
                Expect.isTrue(r.error.contains("did reach the server"), "says the request arrived");
                Expect.isTrue(r.error.contains("HTTP/1.1"), "says how to see the answer");
                boolean connected;
                try { never.accept().close(); connected = true; } catch (java.net.SocketTimeoutException e) { connected = false; }
                Expect.isFalse(connected, "nothing was sent again");
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
        });

        Harness.test("a GET is sent again over HTTP/1.1 and the answer carries a note", () -> {
            try (java.net.ServerSocket server = new java.net.ServerSocket(0)) {
                Thread t = new Thread(() -> {
                    try (java.net.Socket c = server.accept()) {
                        c.getInputStream().read(new byte[4096]);
                        c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".getBytes());
                    } catch (java.io.IOException ignore) { }
                });
                t.start();
                HttpService svc = new HttpService("127.0.0.1", server.getLocalPort(), false);
                HttpClient.Options opt = new HttpClient.Options();
                opt.mode = HttpMode.HTTP_2;
                HttpMessage get = new HttpMessage("GET / HTTP/1.1\r\nHost: x\r\n\r\n".getBytes());
                HttpClient.Result refused = new HttpClient.Result();
                refused.error = "malformed response: Prohibited header name 'keep-alive'";
                HttpClient.Result r = new HttpClient().overHttp1IfRefused(svc, get, opt, refused);
                t.join(5000);
                Expect.isTrue(r.ok(), "answered: " + r.error);
                Expect.isTrue(new String(r.response.raw()).endsWith("ok"), "the HTTP/1.1 answer");
                Expect.isTrue(r.note.contains("'keep-alive'") && r.note.contains("HTTP/1.1"), "note: " + r.note);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
