package osertsuite.oast;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * Restarting the collaborator (start() again, as the Collaborator tab does when
 * the server is changed) must leave one poller running. stop() interrupts the
 * old poller, but if that interrupt lands while a poll request is in flight the
 * HttpClient turns it into an InterruptedException, which the poll loop catches
 * as an ordinary Exception: the interrupt is swallowed, the loop waits out its
 * interval, sees running == true (set by the new session) and keeps polling.
 */
public final class CollaboratorRestartTest {

    public void run() {
        Harness.suite("collaborator restart");

        Harness.test("restarting while a poll is in flight leaves a single poller thread", () -> {
            HttpServer srv;
            try { srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); }
            catch (Exception e) { throw new RuntimeException(e); }
            srv.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            srv.createContext("/register", ex -> {
                byte[] b = "{}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            srv.createContext("/poll", ex -> {
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}   // a slow server
                byte[] b = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
                try {
                    ex.sendResponseHeaders(200, b.length);
                    ex.getResponseBody().write(b);
                } catch (Exception ignored) {}
                ex.close();
            });
            srv.start();
            Collaborator c = null;
            try {
                Settings s = new Settings();
                s.set(Collaborator.SERVER_KEY, "http://127.0.0.1:" + srv.getAddress().getPort());
                c = new Collaborator(s);
                Expect.isNull(c.start(), "first registration");
                sleep(400);                          // the first poll is now in flight
                Expect.isNull(c.start(), "restart");
                sleep(400);
                Expect.isNull(c.start(), "restart again");
                sleep(7000);                         // past the poll interval of the interrupted pollers
                Expect.equal(pollers(), 1, "live oast-poller threads after two restarts");
            } finally {
                if (c != null) c.stop();
                srv.stop(0);
            }
        });
    }

    private static int pollers() {
        int n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && "oast-poller".equals(t.getName())) n++;
        }
        return n;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
