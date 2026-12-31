package osertsuite.ui;

import com.sun.net.httpserver.HttpServer;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The command palette lists every tool and inner tab by name, and a tool that
 * is loaded from a jar chooses its own name and tab titles. What it chooses is
 * shown, never obeyed: a name written as markup must not make the application
 * call an address of the extension's choosing.
 */
public final class CommandPaletteTest {

    private static void onEventThread(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("command palette");

        Harness.test("a tool or tab named as markup is shown as written and fetches nothing", () -> {
            Set<String> asked = Collections.synchronizedSet(new TreeSet<>());
            HttpServer server;
            try {
                server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/", x -> { asked.add(x.getRequestURI().getPath()); x.sendResponseHeaders(404, -1); x.close(); });
                server.start();
            } catch (Exception e) { throw new RuntimeException(e); }
            String at = "http://127.0.0.1:" + server.getAddress().getPort();
            String[] shown = new String[3];
            try { onEventThread(() -> {
                Theme.install();
                Graphics2D g = new BufferedImage(600, 200, BufferedImage.TYPE_INT_RGB).createGraphics();
                JList<CommandPalette.Entry> list = new JList<>();
                ListCellRenderer<? super CommandPalette.Entry> row = CommandPalette.rowRenderer();
                CommandPalette.Entry[] rows = {
                        new CommandPalette.Entry("Go to <img src='" + at + "/tool.png'>", false, () -> { }, null),
                        new CommandPalette.Entry("Go to Fine > <img src='" + at + "/tab.png'>", false, () -> { }, null),
                        new CommandPalette.Entry("Go to <html><img src='" + at + "/html.png'>", false, () -> { }, null) };
                for (int i = 0; i < rows.length; i++) {
                    Component c = row.getListCellRendererComponent(list, rows[i], i, false, false);
                    shown[i] = ((JLabel) c).getText();
                    c.setSize(400, 30);
                    c.paint(g);
                }
                g.dispose();
            });
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
            } finally { server.stop(0); }
            Expect.equal(asked.toString(), "[]", "nothing was fetched");
            for (String text : shown) Expect.isTrue(!text.contains("<img") && !text.contains("<html><img"), "the row holds no tag of the extension's: " + text);
        });

        Harness.test("an inner tab titled as markup is shown as written and fetches nothing", () -> {
            Set<String> asked = Collections.synchronizedSet(new TreeSet<>());
            HttpServer server;
            try {
                server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/", x -> { asked.add(x.getRequestURI().getPath()); x.sendResponseHeaders(404, -1); x.close(); });
                server.start();
            } catch (Exception e) { throw new RuntimeException(e); }
            String at = "http://127.0.0.1:" + server.getAddress().getPort();
            String[] titles = new String[1];
            try {
                onEventThread(() -> {
                    Theme.install();
                    JTabbedPane inner = SuiteFrame.innerTabs(new osertsuite.core.ToolModule.Tab[]{
                            new osertsuite.core.ToolModule.Tab("<html><img src='" + at + "/inner.png'>", new JLabel("one")),
                            new osertsuite.core.ToolModule.Tab("Plain", new JLabel("two")) });
                    inner.setSize(400, 200);
                    inner.doLayout();
                    Graphics2D g = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB).createGraphics();
                    inner.paint(g);
                    g.dispose();
                    titles[0] = inner.getTitleAt(0) + "|" + inner.getTitleAt(1);
                });
                try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
            } finally { server.stop(0); }
            Expect.equal(asked.toString(), "[]", "nothing was fetched");
            Expect.isTrue(titles[0].endsWith("|Plain") && titles[0].startsWith(" <html>"), "the title is set back, the plain one untouched: " + titles[0]);
        });

        Harness.test("an ordinary row keeps its bold tool name and its grey inner tab", () -> {
            String[] shown = new String[2];
            onEventThread(() -> {
                Theme.install();
                JList<CommandPalette.Entry> list = new JList<>();
                ListCellRenderer<? super CommandPalette.Entry> row = CommandPalette.rowRenderer();
                shown[0] = ((JLabel) row.getListCellRendererComponent(list, new CommandPalette.Entry("Go to Proxy", false, () -> { }, "Ctrl+1"), 0, false, false)).getText();
                shown[1] = ((JLabel) row.getListCellRendererComponent(list, new CommandPalette.Entry("Go to Proxy > History", false, () -> { }, null), 1, false, false)).getText();
            });
            Expect.isTrue(shown[0].contains("Go to <b>Proxy</b>") && shown[0].contains("Ctrl+1"), "the tool name is bold and the hotkey shows: " + shown[0]);
            Expect.isTrue(shown[1].contains("Go to <b>Proxy ") && shown[1].contains("&gt; History"), "the inner tab follows in grey: " + shown[1]);
        });

        Harness.test("a name with an ampersand or a quote reads as typed", () -> {
            String[] shown = new String[1];
            onEventThread(() -> {
                Theme.install();
                shown[0] = ((JLabel) CommandPalette.rowRenderer().getListCellRendererComponent(new JList<>(),
                        new CommandPalette.Entry("Go to R&D \"lab\"", false, () -> { }, null), 0, false, false)).getText();
            });
            Expect.isTrue(shown[0].contains("R&amp;D") && shown[0].contains("&quot;lab&quot;"), "escaped once: " + shown[0]);
        });
    }
}
