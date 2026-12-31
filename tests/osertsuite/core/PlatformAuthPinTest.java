package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

/** An NTLM login proves itself to one connection: its steps must not be split over connections, even with other sends to the host at the same time. */
public final class PlatformAuthPinTest {

    /** A server that, per connection, hands out a challenge, then lets in the login that answers it on that same connection. /open needs no login. */
    private static final class NtlmServer implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 100, InetAddress.getLoopbackAddress());
        final AtomicInteger connections = new AtomicInteger();

        NtlmServer() throws Exception {
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket s = server.accept();
                        connections.incrementAndGet();
                        Thread.startVirtualThread(() -> serve(s));
                    } catch (Exception e) { return; }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        private void serve(Socket s) {
            try (s) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();
                boolean challenged = false, loggedIn = false;
                while (true) {
                    String head = readHead(in);
                    if (head == null) return;
                    String path = head.substring(head.indexOf(' ') + 1, head.indexOf(' ', head.indexOf(' ') + 1));
                    String auth = null;
                    for (String line : head.split("\r\n")) if (line.regionMatches(true, 0, "Authorization: NTLM ", 0, 20)) auth = line.substring(20).trim();
                    String status;
                    String extra = "";
                    if (path.equals("/open") || loggedIn) status = "200 OK";
                    else if (auth != null && Base64.getDecoder().decode(auth)[8] == 1) {
                        challenged = true;
                        status = "401 Unauthorized";
                        extra = "WWW-Authenticate: NTLM " + Base64.getEncoder().encodeToString(challenge()) + "\r\n";
                    } else if (auth != null && Base64.getDecoder().decode(auth)[8] == 3 && challenged) {
                        loggedIn = true;
                        status = "200 OK";
                    } else {
                        challenged = false;
                        status = "401 Unauthorized";
                        extra = "WWW-Authenticate: NTLM\r\n";
                    }
                    String body = status.startsWith("200") ? "welcome" : "denied";
                    out.write(("HTTP/1.1 " + status + "\r\n" + extra + "Content-Length: " + body.length() + "\r\n\r\n" + body).getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                }
            } catch (Exception ignored) { }
        }

        int port() { return server.getLocalPort(); }

        @Override public void close() throws Exception { server.close(); }
    }

    /** A challenge message with a short target information block. */
    private static byte[] challenge() {
        byte[] targetInfo = {2, 0, 2, 0, 'D', 0, 0, 0, 0, 0};
        java.nio.ByteBuffer t2 = java.nio.ByteBuffer.allocate(48 + targetInfo.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        t2.put("NTLMSSP\0".getBytes(StandardCharsets.US_ASCII)).putInt(2);
        t2.putShort((short) 0).putShort((short) 0).putInt(48);
        t2.putInt(0x00088205).put(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}).putLong(0);
        t2.putShort((short) targetInfo.length).putShort((short) targetInfo.length).putInt(48);
        t2.put(targetInfo);
        return t2.array();
    }

    private static String readHead(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) return sb.toString();
        }
        return null;
    }

    public void run() {
        Harness.suite("platform login on one connection");

        Harness.test("NTLM logins from four threads, with other sends to the same host at the same time, all get in", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            boolean keptBefore = HttpClient.defaultKeepAlive;
            HttpClient.closeIdle();
            try (NtlmServer server = new NtlmServer()) {
                s.set(PlatformAuth.ROWS, "true\t127.0.0.1\tNTLMv2\talice\tpw\tCORP\tPC1\n");
                HttpClient.defaultKeepAlive = true;
                HttpService svc = new HttpService("127.0.0.1", server.port(), false);
                AtomicInteger failed = new AtomicInteger(), done = new AtomicInteger();
                java.util.List<Thread> threads = new java.util.ArrayList<>();
                for (int t = 0; t < 4; t++) {
                    threads.add(Thread.ofPlatform().start(() -> {
                        for (int i = 0; i < 12; i++) {
                            HttpClient.Result r = new HttpClient().send(svc, new HttpMessage("GET /private HTTP/1.1\r\nHost: x\r\n\r\n".getBytes()), new HttpClient.Options());
                            if (!r.ok() || r.response.statusCode() != 200) failed.incrementAndGet();
                            done.incrementAndGet();
                        }
                    }));
                    threads.add(Thread.ofPlatform().start(() -> {
                        for (int i = 0; i < 40; i++) {
                            HttpClient.Options o = new HttpClient.Options();
                            o.platformAuth = false;
                            new HttpClient().send(svc, new HttpMessage("GET /open HTTP/1.1\r\nHost: x\r\n\r\n".getBytes()), o);
                        }
                    }));
                }
                for (Thread t : threads) t.join(60_000);
                Expect.equal(done.get(), 48, "every login was tried");
                Expect.equal(failed.get(), 0, "and every one got in");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                HttpClient.defaultKeepAlive = keptBefore;
                HttpClient.closeIdle();
                s.remove(PlatformAuth.ROWS); HttpClient.setGate(null); PlatformAuth.bind(null); NetworkConfig.bind(null);
            }
        });

        Harness.test("a send that must not log in is never given a connection a platform login has logged in", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            boolean keptBefore = HttpClient.defaultKeepAlive;
            HttpClient.closeIdle();
            try (NtlmServer server = new NtlmServer()) {
                s.set(PlatformAuth.ROWS, "true\t127.0.0.1\tNTLMv2\talice\tpw\tCORP\tPC1\n");
                HttpClient.defaultKeepAlive = true;
                HttpService svc = new HttpService("127.0.0.1", server.port(), false);
                HttpClient.Result in = new HttpClient().send(svc, new HttpMessage("GET /private HTTP/1.1\r\nHost: x\r\n\r\n".getBytes()), new HttpClient.Options());
                Expect.equal(in.response.statusCode(), 200, "the platform login got in");
                HttpClient.Options unauthenticated = new HttpClient.Options();
                unauthenticated.platformAuth = false;
                HttpClient.Result out = new HttpClient().send(svc, new HttpMessage("GET /private HTTP/1.1\r\nHost: x\r\n\r\n".getBytes()), unauthenticated);
                Expect.equal(out.response.statusCode(), 401, "a send with platform authentication off is not let in over the login's connection");
                HttpClient.Result again = new HttpClient().send(svc, new HttpMessage("GET /private HTTP/1.1\r\nHost: x\r\n\r\n".getBytes()), new HttpClient.Options());
                Expect.equal(again.response.statusCode(), 200, "while a send that may log in still gets in");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                HttpClient.defaultKeepAlive = keptBefore;
                HttpClient.closeIdle();
                s.remove(PlatformAuth.ROWS); HttpClient.setGate(null); PlatformAuth.bind(null); NetworkConfig.bind(null);
            }
        });
    }
}
