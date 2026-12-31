package osertsuite.ui;

import com.sun.net.httpserver.HttpServer;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/**
 * Text and pages from a website are shown, never obeyed: nothing the
 * application draws makes it call an address the site chose.
 */
public final class UntrustedTest {

    /** A server on this machine that notes what it is asked for. */
    private static HttpServer listen(Set<String> asked) throws Exception {
        HttpServer s = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> { asked.add(x.getRequestURI().getPath()); x.sendResponseHeaders(404, -1); x.close(); });
        s.start();
        return s;
    }

    private static void onEventThread(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void pause() {
        try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
    }

    public void run() {
        Harness.suite("text and pages from elsewhere");

        Harness.test("a title that begins with markup is shown as written in every kind of cell and label", () -> {
            Set<String> asked = Collections.synchronizedSet(new TreeSet<>());
            HttpServer server;
            try { server = listen(asked); } catch (Exception e) { throw new RuntimeException(e); }
            String at = "http://127.0.0.1:" + server.getAddress().getPort();
            boolean[] drawnAsPage = new boolean[1];
            onEventThread(() -> {
                Theme.install();
                Graphics2D g = new BufferedImage(600, 200, BufferedImage.TYPE_INT_RGB).createGraphics();
                String title = "<html><img src='" + at + "/NAME.png'>Legit";
                JTable table = new JTable(new Object[][]{{ title.replace("NAME", "table") }}, new Object[]{ "Title" });
                Ui.styleTable(table);
                table.setSize(400, 60); table.doLayout(); table.paint(g);
                JList<String> list = new JList<>(new String[]{ title.replace("NAME", "list") });
                list.setSize(300, 60); list.paint(g);
                JComboBox<String> combo = new JComboBox<>(new String[]{ title.replace("NAME", "combo") });
                combo.setSize(300, 30); combo.doLayout(); combo.paint(g);
                JTree tree = new JTree(new javax.swing.tree.DefaultMutableTreeNode(title.replace("NAME", "tree")));
                tree.setSize(300, 60); tree.paint(g);
                JLabel label = new JLabel("plain words");
                label.setText(title.replace("NAME", "label"));
                label.setSize(300, 30); label.paint(g);
                drawnAsPage[0] = label.getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey) != null;
                g.dispose();
            });
            pause();
            server.stop(0);
            Expect.equal(asked.toString(), "[]", "nothing was fetched");
            Expect.isTrue(!drawnAsPage[0], "a label given such text later shows it as written");
        });

        Harness.test("markup of the application's own is still drawn", () -> {
            boolean[] made = new boolean[2];
            onEventThread(() -> {
                Theme.install();
                made[0] = new JLabel("<html><b>ours</b></html>").getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey) != null;
                JLabel later = Untrusted.markup(new JLabel("plain"));
                later.setText("<html><i>ours</i></html>");
                made[1] = later.getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey) != null;
            });
            Expect.isTrue(made[0], "a label made with markup");
            Expect.isTrue(made[1], "a label marked to take markup later");
        });

        Harness.test("a tip or menu row that begins with markup is set back so it shows as written", () -> {
            Expect.equal(Untrusted.text("<html><img src=x>"), " <html><img src=x>", "set back by a space");
            Expect.equal(Untrusted.text("<HTML>x"), " <HTML>x", "in any case");
            Expect.equal(Untrusted.text("example.com"), "example.com", "ordinary text is untouched");
            Expect.isNull(Untrusted.text(null), "nothing stays nothing");
        });

        Harness.test("a rendered page and an advisory load nothing, however the address is written", () -> {
            Set<String> asked = Collections.synchronizedSet(new TreeSet<>());
            HttpServer server;
            try { server = listen(asked); } catch (Exception e) { throw new RuntimeException(e); }
            String u = "http://127.0.0.1:" + server.getAddress().getPort();
            String page = "<html><head><link rel=stylesheet href='" + u + "/link.css'><style>@import url(" + u + "/import.css); "
                    + "li{list-style-image:url(" + u + "/liststyle.png)} p{background:url(" + u + "/bgshort.png)}</style></head>"
                    + "<body background='" + u + "/bodybg.png'><img src='" + u + "/single.png'><img src=" + u + "/unquoted.png>"
                    + "<img src=\"" + u + "/double.png\"><IMG SRC = \"" + u + "/upper.png\">"
                    + "<div style=\"background-image:url(" + u + "/css.png)\">x</div><p>para</p><ul><li>one</li></ul>"
                    + "<table background='" + u + "/tablebg.png'><tr><td background='" + u + "/tdbg.png'>c</td></tr></table>"
                    + "<form action='" + u + "/form'><input type=image src='" + u + "/inputimage.png'><input type=text name=q></form>"
                    + "<object classid='javax.swing.JButton' data='" + u + "/object'></object><iframe src='" + u + "/iframe.html'></iframe>"
                    + "<a href='" + u + "/link'>l</a></body></html>";
            String[] shown = new String[2];
            onEventThread(() -> {
                Theme.install();
                Graphics2D g = new BufferedImage(500, 300, BufferedImage.TYPE_INT_RGB).createGraphics();
                JEditorPane render = new JEditorPane();
                render.setEditorKit(Untrusted.kit());
                JEditorPane[] panes = { render, Advisory.pane() };
                for (int i = 0; i < panes.length; i++) {
                    JEditorPane p = panes[i];
                    p.setEditable(false);
                    p.setDocument(p.getEditorKit().createDefaultDocument());
                    p.setText(page);
                    p.setSize(500, 300);
                    p.paint(g);
                    try { shown[i] = p.getDocument().getText(0, p.getDocument().getLength()).replaceAll("\\s+", " ").trim(); }
                    catch (javax.swing.text.BadLocationException e) { shown[i] = "?"; }
                }
                g.dispose();
            });
            pause();
            server.stop(0);
            Expect.equal(asked.toString(), "[]", "nothing was fetched");
            Expect.equal(shown[0], "x para one c l", "the page's words are still shown in the Render view");
            Expect.equal(shown[1], "x para one c l", "and in an advisory");
        });
    }
}
