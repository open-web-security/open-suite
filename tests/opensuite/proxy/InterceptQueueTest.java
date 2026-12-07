package opensuite.proxy;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.*;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.*;

/**
 * Intercept lists every held message at once, HTTP and WebSocket together, as
 * one table (Time, Type, Direction, Method, URL, Status code,
 * Length), and any of them can be forwarded or dropped in any order.
 */
public final class InterceptQueueTest {

    private static final HttpService SVC = new HttpService("example.test", 80, false);

    private static InterceptQueue.Pending request(String path) {
        return new InterceptQueue.Pending(SVC, new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: example.test\r\n\r\n").getBytes()), true, null);
    }

    public void run() {
        Harness.suite("Intercept queue");

        Harness.test("every held message is listed, and each is released on its own, in any order", () -> {
            InterceptQueue q = new InterceptQueue();
            List<List<InterceptQueue.Pending>> told = new CopyOnWriteArrayList<>();
            q.setPresenter(told::add);
            ExecutorService pool = Executors.newFixedThreadPool(3);
            try {
                InterceptQueue.Pending a = request("/a"), b = request("/b"), c = request("/c");
                Future<InterceptQueue.Action> fa = pool.submit(() -> q.submit(a));
                Future<InterceptQueue.Action> fb = pool.submit(() -> q.submit(b));
                Future<InterceptQueue.Action> fc = pool.submit(() -> q.submit(c));
                long end = System.currentTimeMillis() + 5000;
                while (q.held().size() < 3 && System.currentTimeMillis() < end) Thread.sleep(10);
                Expect.equal(q.held().size(), 3, "all three held at once");
                b.resolve(InterceptQueue.Action.DROP, null);
                q.completed(b);
                Expect.equal(fb.get(5, TimeUnit.SECONDS), InterceptQueue.Action.DROP, "the middle one dropped first");
                Expect.isFalse(fa.isDone() || fc.isDone(), "the others still held");
                Expect.equal(q.held().size(), 2, "two left");
                q.resolveAll(InterceptQueue.Action.FORWARD);
                Expect.equal(fa.get(5, TimeUnit.SECONDS), InterceptQueue.Action.FORWARD, "a forwarded");
                Expect.equal(fc.get(5, TimeUnit.SECONDS), InterceptQueue.Action.FORWARD, "c forwarded");
                Expect.isTrue(q.held().isEmpty() && told.get(told.size() - 1).isEmpty(), "the presenter was told the queue is empty");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { pool.shutdownNow(); }
        });

        Harness.test("with nobody to show it to, a message goes straight through", () -> {
            Expect.equal(new InterceptQueue().submit(request("/x")), InterceptQueue.Action.FORWARD, "forwarded");
        });

        Harness.test("Drop all drops every held message", () -> {
            InterceptQueue q = new InterceptQueue();
            q.setPresenter(h -> { });
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<InterceptQueue.Action> f1 = pool.submit(() -> q.submit(request("/1")));
                Future<InterceptQueue.Action> f2 = pool.submit(() -> q.submit(request("/2")));
                long end = System.currentTimeMillis() + 5000;
                while (q.held().size() < 2 && System.currentTimeMillis() < end) Thread.sleep(10);
                q.resolveAll(InterceptQueue.Action.DROP);
                Expect.equal(f1.get(5, TimeUnit.SECONDS), InterceptQueue.Action.DROP, "first dropped");
                Expect.equal(f2.get(5, TimeUnit.SECONDS), InterceptQueue.Action.DROP, "second dropped");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { pool.shutdownNow(); }
        });

        Harness.test("the Intercept tab lists the held messages with their columns, and Forward acts on the chosen row", () -> {
            try {
                java.nio.file.Path dir = Files.createTempDirectory("ot-intercept-queue");
                SuiteContext ctx = new SuiteContext();
                ProxyServer server = new ProxyServer(ctx, dir);
                ProxyTool.InterceptPanel[] panel = new ProxyTool.InterceptPanel[1];
                SwingUtilities.invokeAndWait(() -> panel[0] = new ProxyTool.InterceptPanel(ctx, server));
                ExecutorService pool = Executors.newFixedThreadPool(2);
                InterceptQueue.Pending one = request("/one"), two = request("/two");
                Future<InterceptQueue.Action> f1 = pool.submit(() -> server.interceptQueue().submit(one));
                Future<InterceptQueue.Action> f2 = pool.submit(() -> server.interceptQueue().submit(two));
                JTable table = find(panel[0], JTable.class);
                // Both held, and both rows drawn: the table is told on the event thread, later.
                long end = System.currentTimeMillis() + 20000;
                int[] n = new int[1];
                while (System.currentTimeMillis() < end) {
                    SwingUtilities.invokeAndWait(() -> n[0] = server.interceptQueue().held().size() == 2 ? table.getRowCount() : -1);
                    if (n[0] == 2) break;
                    Thread.sleep(20);
                }
                Expect.equal(n[0], 2, "both held messages are listed");
                String[] cols = new String[7];
                String[] row = new String[7];
                SwingUtilities.invokeAndWait(() -> {
                    for (int i = 0; i < 7; i++) cols[i] = table.getColumnName(i);
                    int r = server.interceptQueue().held().indexOf(two);
                    for (int i = 0; i < 7; i++) row[i] = String.valueOf(table.getValueAt(r, i));
                    table.setRowSelectionInterval(r, r);
                });
                Expect.equal(String.join("|", cols), "Time|Type|Direction|Method|URL|Status code|Length", "the queue's columns");
                Expect.equal(row[1] + "|" + row[2] + "|" + row[3] + "|" + row[4], "HTTP|Request|GET|http://example.test/two", "the row: " + String.join("|", row));
                JButton forward = null;
                for (JButton b : all(panel[0], JButton.class)) if ("Forward".equals(b.getText())) forward = b;
                JButton f = forward;
                SwingUtilities.invokeAndWait(f::doClick);
                Expect.equal(f2.get(5, TimeUnit.SECONDS), InterceptQueue.Action.FORWARD, "the chosen row, the second, was forwarded");
                Expect.isFalse(f1.isDone(), "the first is still held");
                server.interceptQueue().releaseAll();
                f1.get(5, TimeUnit.SECONDS);
                pool.shutdownNow();
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static <T> T find(java.awt.Container c, Class<T> type) {
        List<T> found = all(c, type);
        return found.isEmpty() ? null : found.get(0);
    }

    private static <T> List<T> all(java.awt.Container c, Class<T> type) {
        List<T> out = new java.util.ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof java.awt.Container kc) out.addAll(all(kc, type));
        }
        return out;
    }
}
