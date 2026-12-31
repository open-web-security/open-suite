package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import java.util.concurrent.atomic.AtomicInteger;

/** Sending at once must change when bytes leave, never which bytes: the same exchanges come out whole with the switch on and off. */
public final class ProxyNoDelayTest {

    private static final String PROPERTY = "osertsuite.net.tcpNoDelay";

    private static String payload(int size) {
        StringBuilder sb = new StringBuilder(size);
        java.util.Random r = new java.util.Random(11);
        for (int i = 0; i < size; i++) sb.append((char) ('a' + r.nextInt(26)));
        return sb.toString();
    }

    public void run() {
        Harness.suite("proxy sends at once");

        for (boolean on : new boolean[]{true, false}) {
            Harness.test("a 6 MB request body and the 6 MB answer to it come through whole, and small exchanges after them are right (switch " + (on ? "on" : "off") + ")", () -> {
                String before = System.getProperty(PROPERTY);
                System.setProperty(PROPERTY, String.valueOf(on));
                HttpClient.closeIdle();
                try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin(); ProxyRig.Browser b = rig.browser()) {
                    String big = payload(6 << 20);
                    ProxyRig.Response r = b.send("POST", o.port(), "/echo/big", big);
                    Expect.equal(r.status(), 200, "answered");
                    Expect.isTrue(r.body().endsWith(big) && r.body().length() == big.length() + "POST /echo/big HTTP/1.1\r\n\r\n".length(), "whole and in order: " + r.body().length());
                    for (int i = 0; i < 5; i++) Expect.isTrue(b.send("GET", o.port(), "/echo/small" + i, "").body().startsWith("GET /echo/small" + i), "small " + i);
                    Expect.equal(o.requests.get(), 6, "each request once");
                } catch (Exception e) { throw new RuntimeException(e); }
                finally { if (before == null) System.clearProperty(PROPERTY); else System.setProperty(PROPERTY, before); }
            });
        }

        Harness.test("a request that arrives in small pieces with pauses between them is put together and answered, whatever the switch says", () -> {
            for (boolean on : new boolean[]{true, false}) {
                String before = System.getProperty(PROPERTY);
                System.setProperty(PROPERTY, String.valueOf(on));
                HttpClient.closeIdle();
                try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin()) {
                    java.net.Socket s = new java.net.Socket("127.0.0.1", rig.port);
                    s.setSoTimeout(10_000);
                    String req = "POST http://127.0.0.1:" + o.port() + "/echo/pieces HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\nContent-Length: 20\r\n\r\nabcdefghijklmnopqrst";
                    java.io.OutputStream out = s.getOutputStream();
                    for (int i = 0; i < req.length(); i += 9) {
                        out.write(req.substring(i, Math.min(req.length(), i + 9)).getBytes());
                        out.flush();
                        Thread.sleep(15);
                    }
                    byte[] buf = new byte[400];
                    int n = s.getInputStream().read(buf);
                    String answer = new String(buf, 0, Math.max(0, n), java.nio.charset.StandardCharsets.ISO_8859_1);
                    Expect.isTrue(answer.contains("200 OK"), "answered (switch " + on + ")");
                    s.close();
                    Expect.equal(o.seen.toString(), "[POST /echo/pieces]", "the server saw one request");
                } catch (Exception e) { throw new RuntimeException(e); }
                finally { if (before == null) System.clearProperty(PROPERTY); else System.setProperty(PROPERTY, before); }
            }
        });
    }
}
