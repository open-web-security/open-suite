package osertsuite.proxy;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * The Intercept tab shows every message the queue holds, even when two arrive
 * together.
 *
 * <p>The queue tells its presenter on every change, and the presenter applies
 * what it was told on the event thread. Two messages arriving together tell
 * twice, and the two runnables can run in either order: the older one carries a
 * list of one and, running last, put one row on screen while two were held.
 * Nothing told it again, so it stayed wrong. The presenter now reads the queue
 * itself instead of trusting the list it was told with.
 *
 * <p>The case calls the presenter with a stale list on purpose, which is the
 * same thing as that ordering, without depending on timing.
 */
public final class InterceptStaleSnapshotTest {

    private static final HttpService SVC = new HttpService("example.test", 80, false);

    public void run() {
        Harness.suite("intercept stale snapshot");

        Harness.test("a stale list applied last still leaves every held message listed", () -> {
            try { stale(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void stale() throws Exception {
        java.nio.file.Path dir = Files.createTempDirectory("ot-intercept-stale");
        dir.toFile().deleteOnExit();
        SuiteContext ctx = new SuiteContext();
        ProxyServer server = new ProxyServer(ctx, dir);
        ProxyTool.InterceptPanel[] panel = new ProxyTool.InterceptPanel[1];
        SwingUtilities.invokeAndWait(() -> panel[0] = new ProxyTool.InterceptPanel(ctx, server));

        InterceptQueue.Pending one = request("/one"), two = request("/two");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<InterceptQueue.Action> f1 = pool.submit(() -> server.interceptQueue().submit(one));
            Future<InterceptQueue.Action> f2 = pool.submit(() -> server.interceptQueue().submit(two));
            long end = System.currentTimeMillis() + 5000;
            while (server.interceptQueue().held().size() < 2 && System.currentTimeMillis() < end) Thread.sleep(10);
            Expect.equal(server.interceptQueue().held().size(), 2, "both held");

            // What the older of two queued runnables would apply: a list from before the second arrived.
            SwingUtilities.invokeAndWait(() -> panel[0].heldChanged(List.of(one)));

            JTable table = find(panel[0]);
            int[] rows = new int[1];
            SwingUtilities.invokeAndWait(() -> rows[0] = table.getRowCount());
            Expect.equal(rows[0], 2, "the tab lists both held messages, not the stale one");

            server.interceptQueue().resolveAll(InterceptQueue.Action.FORWARD);
            f1.get(5, TimeUnit.SECONDS);
            f2.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private static InterceptQueue.Pending request(String path) {
        return new InterceptQueue.Pending(SVC,
                new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: example.test\r\n\r\n").getBytes()), true, null);
    }

    private static JTable find(Component root) {
        if (root instanceof JTable t) return t;
        if (root instanceof Container c) {
            for (Component x : c.getComponents()) {
                JTable t = find(x);
                if (t != null) return t;
            }
        }
        return null;
    }
}
