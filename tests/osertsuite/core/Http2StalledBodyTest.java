package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * The HTTP/2 path hands the body to the JDK client, whose request timeout ends
 * once the headers have arrived. A server that sends its headers and then goes
 * quiet must still be given up on after the read timeout, as over HTTP/1,
 * rather than holding the sending thread for good.
 */
public final class Http2StalledBodyTest {

    public void run() {
        Harness.suite("HTTP/2 path, a body that stops arriving");

        Harness.test("a send whose body stalls ends after the read timeout", () -> {
            try (java.net.ServerSocket server = new java.net.ServerSocket(0)) {
                java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                Thread srv = new Thread(() -> {
                    try (java.net.Socket c = server.accept()) {
                        c.getInputStream().read(new byte[8192]);
                        // Ten bytes promised, three sent, then silence with the connection held open.
                        c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabc".getBytes());
                        c.getOutputStream().flush();
                        done.await(20, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Exception ignore) { }
                });
                srv.setDaemon(true);
                srv.start();

                HttpService svc = new HttpService("127.0.0.1", server.getLocalPort(), false);
                HttpClient.Options opt = new HttpClient.Options();
                opt.mode = HttpMode.HTTP_2;
                opt.h2Reuse = false;
                opt.readTimeoutMs = 1000;
                HttpMessage get = new HttpMessage("GET / HTTP/1.1\r\nHost: x\r\n\r\n".getBytes());
                HttpClient.Result[] out = new HttpClient.Result[1];
                Thread send = new Thread(() -> out[0] = Http2Client.send(svc, get, opt), "h2-send");
                send.setDaemon(true);
                send.start();
                send.join(8000);
                boolean hung = send.isAlive();
                send.interrupt();
                done.countDown();
                Expect.isFalse(hung, "the send returned within the read timeout; it was still waiting after 8 s");
                Expect.isFalse(out[0].ok(), "a stalled body is an error, not an answer");
                Expect.equal(out[0].error, "timeout", "says it timed out, as over HTTP/1");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
