package osertsuite.locator;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.util.ArrayList;
import java.util.List;

/** Locate > References: the window lists the responses that link to an address, and the menus offer it. */
public final class ReferencesWindowTest {

    private static LogEntry page(String path, String body) {
        HttpService svc = new HttpService("shop.test", 80, false);
        LogEntry e = new LogEntry("proxy", svc, new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: shop.test\r\n\r\n").getBytes()));
        e.setResponse(new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: " + body.length() + "\r\n\r\n" + body).getBytes()));
        return e;
    }

    private static List<String> texts(MenuElement m) {
        List<String> out = new ArrayList<>();
        for (MenuElement e : m.getSubElements()) {
            if (e instanceof JMenuItem mi) out.add(mi.getText());
            if (e instanceof JMenu || e instanceof JPopupMenu) for (String t : texts(e)) out.add(t);
        }
        return out;
    }

    public void run() {
        Harness.suite("locate references");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("the window lists the responses that link to the address or beneath it, and no others", () -> {
            SuiteContext ctx = new SuiteContext();
            ctx.store().add(page("/list", "<a href=\"/products/item?id=7\">seven</a> <a href='/other'>x</a>"));
            ctx.store().add(page("/home", "<a href=\"/products/item?id=7&amp;x=1\">deeper</a>"));
            ctx.store().add(page("/none", "<a href=\"/elsewhere\">no</a>"));
            ReferencesWindow[] w = new ReferencesWindow[1];
            try {
                SwingUtilities.invokeAndWait(() -> { w[0] = new ReferencesWindow(ctx, "http://shop.test/products/item?id=7"); w[0].run(); });
                long end = System.currentTimeMillis() + 10_000;
                while (System.currentTimeMillis() < end) {
                    int[] n = new int[1];
                    SwingUtilities.invokeAndWait(() -> n[0] = w[0].hits().size());
                    if (n[0] >= 2) break;
                    Thread.sleep(20);
                }
                SwingUtilities.invokeAndWait(() -> {
                    List<String> paths = new ArrayList<>();
                    for (LocatorSearch.Hit h : w[0].hits()) paths.add(h.entry().request().path());
                    Expect.equal(String.join(" ", paths), "/list /home", "the two that link there");
                    Expect.equal(w[0].getTitle(), "References | /products/item?id=7", "the title names the path");
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
            finally { if (w[0] != null) SwingUtilities.invokeLater(w[0]::dispose); }
        });

        Harness.test("Tools narrows the items searched, and the search can be handed to the Locator as a watch", () -> {
            LogEntry fromRepeater = new LogEntry("repeater", new HttpService("shop.test", 80, false), new HttpMessage("GET / HTTP/1.1\r\nHost: shop.test\r\n\r\n".getBytes()));
            Expect.isTrue(ReferencesWindow.fromTool(fromRepeater, "All"), "All takes everything");
            Expect.isTrue(ReferencesWindow.fromTool(fromRepeater, "Repeater"), "Repeater takes Repeater's");
            Expect.isFalse(ReferencesWindow.fromTool(fromRepeater, "Proxy"), "Proxy does not");
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    LocatorTool l = new LocatorTool();
                    l.init(ctx);
                    Expect.isTrue(LocatorTool.take(LocatorSearch.Type.REFERENCES, "http://shop.test/x", false, true), "taken");
                    Expect.equal(l.watches().size(), 1, "kept as a watch");
                    l.shutdown();
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("a WebSocket message's row menu offers Locate > References", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    ctx.wsStore().add(new osertsuite.core.WebSocketMessage(1, "shop.test", osertsuite.core.WebSocketMessage.Direction.C2S,
                            osertsuite.core.WebSocketMessage.Op.TEXT, "{}".getBytes(), false).from("http://shop.test/chat", false, 8080));
                    osertsuite.websocket.WebSocketsPanel p = new osertsuite.websocket.WebSocketsPanel(ctx);
                    p.table().setRowSelectionInterval(0, 0);
                    try {
                        java.lang.reflect.Method m = osertsuite.websocket.WebSocketsPanel.class.getDeclaredMethod("rowMenu");
                        m.setAccessible(true);
                        List<String> t = texts((JPopupMenu) m.invoke(p));
                        Expect.isTrue(t.contains("Locate") && t.contains("References"), "Locate in the menu: " + t);
                    } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("the history's row menu and a message editor's menu offer Locate > References", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    LogEntry e = page("/list", "<a href=\"/x\">x</a>");
                    JTable table = new JTable(1, 1);
                    table.setRowSelectionInterval(0, 0);
                    JPopupMenu rows = new osertsuite.proxy.HistoryContextMenu(ctx, table, r -> e, null).menuForSelection();
                    List<String> t = texts(rows);
                    Expect.isTrue(t.indexOf("Locate") > t.indexOf("Request in browser") && t.contains("References"), "in the row menu: " + t);
                    osertsuite.ui.MessageEditor ed = new osertsuite.ui.MessageEditor(ctx, osertsuite.ui.MessageEditor.REQUEST, true);
                    ed.setMessage(e.service(), e.request());
                    List<String> m = texts(ed.buildMenu());
                    Expect.isTrue(m.contains("Locate") && m.contains("References"), "in the editor's menu: " + m);
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
