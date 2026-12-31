package osertsuite.proxy;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.TargetDetails;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * A held request in Intercept: the pencil beside its status line, the window it opens, and the row's menu with "Do intercept",
 * built, painted and pressed.
 */
public final class InterceptMenuTest {

    private static <T> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container cc) out.addAll(all(cc, type));
        }
        return out;
    }

    private static JMenuItem item(MenuElement menu, String text) {
        for (MenuElement e : menu.getSubElements()) {
            if (e instanceof JMenuItem mi && text.equals(mi.getText())) return mi;
            if (e instanceof JPopupMenu || e instanceof JMenu) {
                JMenuItem inner = item(e, text);
                if (inner != null) return inner;
            }
        }
        return null;
    }

    private static List<String> texts(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem mi) out.add(mi.getText());
        return out;
    }

    private static BufferedImage paint(Component c, int w, int h) {
        c.setSize(w, h);
        if (c instanceof Container k) layout(k);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.paint(g);
        g.dispose();
        return img;
    }

    private static void layout(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container cc) layout(cc);
    }

    private static boolean inked(BufferedImage img) {
        int first = img.getRGB(0, 0);
        for (int y = 0; y < img.getHeight(); y += 3) for (int x = 0; x < img.getWidth(); x += 3) if (img.getRGB(x, y) != first) return true;
        return false;
    }

    public void run() {
        Harness.suite("intercept: the pencil and the row menu");

        Harness.test("the target window is built with Host, Port and Use HTTPS, and Use HTTPS moves the port between 80 and 443", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    TargetDetails.Form f = TargetDetails.form("a.test", "80", false, null, null);
                    Expect.isTrue(f.sni == null, "no SNI override in Intercept's window");
                    Expect.equal(f.about.getText(), TargetDetails.ABOUT, "the usual line");
                    Expect.isTrue(inked(paint(f.panel, 320, 200)), "it paints");
                    f.https.doClick();
                    Expect.equal(f.port.getText(), "443", "ticked: 443");
                    f.https.doClick();
                    Expect.equal(f.port.getText(), "80", "unticked: 80 again");
                    f.port.setText("8080");
                    f.https.doClick();
                    Expect.equal(f.port.getText(), "8080", "another port is left as typed");
                    Expect.equal(f.choice(), new TargetDetails.Choice("a.test", "8080", true, null), "what is chosen");
                    TargetDetails.Form again = TargetDetails.form("a b", "80", false, null, "'a b' is not a host name.");
                    Expect.equal(again.about.getText(), "'a b' is not a host name.", "a refused target is said in the window that opens again");
                    TargetDetails.Form repeater = TargetDetails.form("a.test", "443", true, Boolean.TRUE, null);
                    Expect.isTrue(repeater.sni != null && repeater.sni.isSelected(), "Repeater's window keeps its SNI override");
                    Expect.isTrue(inked(paint(repeater.panel, 320, 230)), "and paints");
                });
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof Error err) throw err;
                throw new RuntimeException(e.getCause());
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a held request shows its pencil, and its row menu holds the response to it", () -> {
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                java.nio.file.Path dir = Files.createTempDirectory("ot-intercept-menu");
                SuiteContext ctx = new SuiteContext();
                ctx.registerSink("repeater", (svc, req, resp, caption) -> { });
                ProxyServer server = new ProxyServer(ctx, dir);
                ProxyTool.InterceptPanel[] panel = new ProxyTool.InterceptPanel[1];
                SwingUtilities.invokeAndWait(() -> panel[0] = new ProxyTool.InterceptPanel(ctx, server));
                InterceptQueue.Pending held = new InterceptQueue.Pending(new HttpService("example.test", 80, false),
                        new HttpMessage("GET /one?x=1 HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes()), true, null);
                Future<InterceptQueue.Action> answer = pool.submit(() -> server.interceptQueue().submit(held));
                long end = System.currentTimeMillis() + 20000;
                boolean[] shown = new boolean[1];
                while (System.currentTimeMillis() < end && !shown[0]) {
                    SwingUtilities.invokeAndWait(() -> {
                        for (JLabel l : all(panel[0], JLabel.class)) if (l.getText() != null && l.getText().startsWith("Request to")) shown[0] = true;
                    });
                    Thread.sleep(20);
                }
                Expect.isTrue(shown[0], "the status line names the held request");
                SwingUtilities.invokeAndWait(() -> {
                    JButton pencil = null;
                    for (JButton b : all(panel[0], JButton.class)) if ("Configure target details".equals(b.getToolTipText())) pencil = b;
                    Expect.isTrue(pencil != null && pencil.isVisible(), "the pencil is beside it");
                    String status = null;
                    for (JLabel l : all(panel[0], JLabel.class)) if (l.getText() != null && l.getText().startsWith("Request to")) status = l.getText();
                    Expect.equal(status, "Request to http://example.test", "where it is sent");
                    Expect.isTrue(inked(paint(panel[0], 1100, 600)), "the tab paints with a held request");

                    JPopupMenu m = panel[0].heldMenu(held);
                    List<String> top = texts(m);
                    Expect.equal(String.join("|", top.subList(0, 5)), "http://example.test/one?x=1|Forward|Drop|Don't intercept requests|Do intercept",
                            "the menu begins as the held message's own: " + top);
                    Expect.isTrue(top.contains("Send to Repeater"), "and goes on with what the editor offers: " + top);
                    Expect.isTrue(top.contains("Add to scope") && top.indexOf("Add to scope") < top.indexOf("Send to Repeater"), "with the request's scope first: " + top);
                    for (String editing : List.of("Cut", "Paste", "Convert selection", "Change request method", "Paste from history"))
                        Expect.isFalse(top.contains(editing), "but not the editor's text items (" + editing + "): " + top);
                    for (int k = 1; k < m.getComponentCount(); k++)
                        Expect.isFalse(m.getComponent(k) instanceof JSeparator && m.getComponent(k - 1) instanceof JSeparator, "no two rules in a row");
                    JMenuItem response = item(m, "Response to this request");
                    Expect.isTrue(response != null && response.isEnabled(), "Do intercept offers the response");
                    response.doClick();
                    Expect.isTrue(held.holdsResponse(), "chosen: the response will be held");
                    JMenuItem again = item(panel[0].heldMenu(held), "Response to this request");
                    Expect.isFalse(again.isEnabled(), "and it is not offered twice");
                    Expect.equal(ProxyTool.InterceptPanel.statusFor(held), "Request to http://example.test", "the status line stays as it was");
                });
                server.interceptQueue().releaseAll();
                answer.get(5, TimeUnit.SECONDS);
                SwingUtilities.invokeAndWait(() -> {});
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof Error err) throw err;
                throw new RuntimeException(e.getCause());
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { pool.shutdownNow(); }
        });

        Harness.test("Forward is filled with the accent while a message is held, and grey when there is none", () -> {
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                java.nio.file.Path dir = Files.createTempDirectory("ot-intercept-forward");
                SuiteContext ctx = new SuiteContext();
                ProxyServer server = new ProxyServer(ctx, dir);
                ProxyTool.InterceptPanel[] panel = new ProxyTool.InterceptPanel[1];
                SwingUtilities.invokeAndWait(() -> panel[0] = new ProxyTool.InterceptPanel(ctx, server));
                java.util.function.Supplier<Integer> fill = () -> {
                    JButton forward = null;
                    for (JButton b : all(panel[0], JButton.class)) if ("Forward".equals(b.getText())) forward = b;
                    Component split = forward.getParent();
                    BufferedImage img = paint(split, split.getPreferredSize().width, split.getPreferredSize().height);
                    return img.getRGB(4, img.getHeight() / 2) & 0xFFFFFF;
                };
                int[] before = new int[1];
                SwingUtilities.invokeAndWait(() -> before[0] = fill.get());
                Expect.isTrue(before[0] != (osertsuite.ui.Theme.ACCENT.getRGB() & 0xFFFFFF), "nothing held: not the accent");
                InterceptQueue.Pending held = new InterceptQueue.Pending(new HttpService("example.test", 80, false),
                        new HttpMessage("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes()), true, null);
                Future<InterceptQueue.Action> answer = pool.submit(() -> server.interceptQueue().submit(held));
                long end = System.currentTimeMillis() + 20000;
                int[] during = new int[1];
                while (System.currentTimeMillis() < end) {
                    SwingUtilities.invokeAndWait(() -> during[0] = fill.get());
                    if (during[0] == (osertsuite.ui.Theme.ACCENT.getRGB() & 0xFFFFFF)) break;
                    Thread.sleep(20);
                }
                Expect.equal(Integer.toHexString(during[0]), Integer.toHexString(osertsuite.ui.Theme.ACCENT.getRGB() & 0xFFFFFF), "held: the accent");
                server.interceptQueue().releaseAll();
                answer.get(5, TimeUnit.SECONDS);
                int[] after = new int[1];
                end = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < end) {
                    SwingUtilities.invokeAndWait(() -> after[0] = fill.get());
                    if (after[0] == before[0]) break;
                    Thread.sleep(20);
                }
                Expect.equal(Integer.toHexString(after[0]), Integer.toHexString(before[0]), "let go: grey again");
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof Error err) throw err;
                throw new RuntimeException(e.getCause());
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { pool.shutdownNow(); }
        });

        Harness.test("while a message is held the Intercept tab and the Proxy's tab are marked, and the marks go when it is let go", () -> {
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                java.nio.file.Path dir = Files.createTempDirectory("ot-intercept-dot");
                SuiteContext ctx = new SuiteContext();
                List<String> told = new java.util.concurrent.CopyOnWriteArrayList<>();
                ctx.addWaitingListener((tool, on) -> told.add(tool + "=" + on));
                ProxyServer server = new ProxyServer(ctx, dir);
                ProxyTool.InterceptPanel[] panel = new ProxyTool.InterceptPanel[1];
                JTabbedPane[] tabs = new JTabbedPane[1];
                SwingUtilities.invokeAndWait(() -> {
                    panel[0] = new ProxyTool.InterceptPanel(ctx, server);
                    tabs[0] = new JTabbedPane();
                    tabs[0].addTab("Intercept", panel[0]);
                    tabs[0].addTab("HTTP history", new JPanel());
                    tabs[0].setSelectedIndex(1);
                });
                InterceptQueue.Pending held = new InterceptQueue.Pending(new HttpService("example.test", 80, false),
                        new HttpMessage("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes()), true, null);
                Future<InterceptQueue.Action> answer = pool.submit(() -> server.interceptQueue().submit(held));
                long end = System.currentTimeMillis() + 20000;
                String[] title = new String[1];
                while (System.currentTimeMillis() < end) {
                    SwingUtilities.invokeAndWait(() -> title[0] = tabs[0].getTitleAt(0));
                    if (title[0].endsWith("\u2022")) break;
                    Thread.sleep(20);
                }
                Expect.equal(title[0], "Intercept \u2022", "held: the Intercept tab is marked, though another tab is on screen");
                String[] length = new String[1];
                SwingUtilities.invokeAndWait(() -> {
                    for (JTable t : all(panel[0], JTable.class))
                        if (t.getColumnCount() == 7 && "Length".equals(t.getColumnName(6)) && t.getRowCount() > 0) length[0] = String.valueOf(t.getValueAt(0, 6));
                });
                Expect.equal(length[0], "", "a held request has no length yet: Length is the response's");
                Expect.isTrue(told.contains("proxy=true"), "and the Proxy's tab is told: " + told);
                server.interceptQueue().releaseAll();
                answer.get(5, TimeUnit.SECONDS);
                end = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < end) {
                    SwingUtilities.invokeAndWait(() -> title[0] = tabs[0].getTitleAt(0));
                    if (title[0].equals("Intercept")) break;
                    Thread.sleep(20);
                }
                Expect.equal(title[0], "Intercept", "let go: no mark");
                Expect.equal(told.get(told.size() - 1), "proxy=false", "and the Proxy's tab is told");
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof Error err) throw err;
                throw new RuntimeException(e.getCause());
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { pool.shutdownNow(); }
        });

        Harness.test("a WebSocket upgrade's response cannot be held from the menu", () -> {
            try {
                java.nio.file.Path dir = Files.createTempDirectory("ot-intercept-menu-ws");
                SuiteContext ctx = new SuiteContext();
                ProxyServer server = new ProxyServer(ctx, dir);
                ProxyTool.InterceptPanel[] panel = new ProxyTool.InterceptPanel[1];
                SwingUtilities.invokeAndWait(() -> panel[0] = new ProxyTool.InterceptPanel(ctx, server));
                InterceptQueue.Pending upgrade = new InterceptQueue.Pending(new HttpService("example.test", 80, false),
                        new HttpMessage(("GET /ws HTTP/1.1\r\nHost: example.test\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                                + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes()), true, null);
                SwingUtilities.invokeAndWait(() -> {
                    JMenuItem response = item(panel[0].heldMenu(upgrade), "Response to this request");
                    Expect.isTrue(response != null && !response.isEnabled(), "greyed for an upgrade");
                });
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof Error err) throw err;
                throw new RuntimeException(e.getCause());
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
