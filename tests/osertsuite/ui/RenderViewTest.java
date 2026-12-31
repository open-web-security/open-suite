package osertsuite.ui;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The response editor's Render view, built and painted. The view only asks the browser for a page
 * while it is on screen, so nothing here starts one: these cases cover when the tab can be chosen,
 * and that the view lays out and paints in the theme's colours.
 */
public final class RenderViewTest {

    private static <T extends Component> List<T> find(Container root, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component c : root.getComponents()) {
            if (type.isInstance(c)) out.add(type.cast(c));
            if (c instanceof Container k) out.addAll(find(k, type));
        }
        return out;
    }

    private static void edt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            // What failed on the event thread, as itself: an expectation's own message, not the wrapper's.
            if (e.getCause() instanceof RuntimeException re) throw re;
            if (e.getCause() instanceof Error er) throw er;
            throw new AssertionError(e.getCause());
        }
        catch (InterruptedException e) { throw new AssertionError(e); }
    }

    private static HttpMessage response(String type, String body) {
        return new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length() + "\r\n\r\n" + body)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static void paint(Component c, int w, int h) {
        c.setSize(w, h);
        if (c instanceof Container k) { k.doLayout(); for (Component in : find(k, Component.class)) in.doLayout(); }
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try { c.paint(g); } finally { g.dispose(); }
    }

    public void run() {
        Harness.suite("render view");

        Harness.test("Render can be chosen for a page, and not for JSON", () -> edt(() -> {
            SuiteContext ctx = new SuiteContext();
            MessageEditor ed = new MessageEditor(ctx, MessageEditor.RESPONSE, false);
            HttpService svc = new HttpService("app.example", 443, true);
            JTabbedPane views = null;
            for (JTabbedPane p : find(ed, JTabbedPane.class)) if (p.indexOfTab("Render") >= 0) views = p;
            Expect.notNull(views, "the response editor has a Render tab");
            int render = views.indexOfTab("Render");
            ed.setMessage(svc, response("application/json", "{\"a\":1}"));
            Expect.isFalse(views.isEnabledAt(render), "greyed out for JSON");
            ed.setMessage(svc, response("text/html", "<p>hello</p>"));
            Expect.isTrue(views.isEnabledAt(render), "open to a page");
            views.setSelectedIndex(render);
            paint(ed, 700, 420);
        }));

        Harness.test("the view builds and paints, its backdrop in the theme's colour", () -> edt(() -> {
            RenderView v = new RenderView();
            paint(v, 600, 400);
            List<JViewport> ports = find(v, JViewport.class);
            Expect.isFalse(ports.isEmpty(), "the picture sits in a scroll pane");
            for (JViewport p : ports) Expect.equal(p.getBackground(), Theme.CONTENT, "the backdrop is the theme's content colour");
            v.clear();
            paint(v, 600, 400);
        }));

        Harness.test("a page drawn without what it names says so, and fetches it for this view only when asked", () -> {
            java.util.List<Boolean> asked = java.util.Collections.synchronizedList(new ArrayList<>());
            RenderView.Drawer was = RenderView.drawer;
            RenderView.drawer = (page, settings) -> {
                asked.add(page.fetch);
                return shot(600, page.fetch ? 0 : 3);
            };
            osertsuite.core.Settings settings = new SuiteContext().settings();
            JFrame[] f = new JFrame[1];
            RenderView[] v = new RenderView[1];
            try {
                edt(() -> {
                    v[0] = new RenderView();
                    f[0] = new JFrame("render notice test");
                    f[0].getContentPane().add(v[0]);
                    f[0].setSize(640, 480);
                    f[0].setVisible(true);
                });
                settle();
                HttpMessage page = response("text/html", "<img src=\"http://example.invalid/a.png\">");
                edt(() -> v[0].show(settings, null, null, page));
                until(() -> asked.size() == 1 && button(v[0], "Load them") != null && button(v[0], "Load them").isShowing(), "the notice is shown");
                edt(() -> Expect.isTrue(texts(v[0]).contains("3 resources were not loaded."), "it says how many: " + texts(v[0])));
                edt(() -> Expect.isFalse(Theme.SURFACE.equals(button(v[0], "Load them").getParent().getParent().getBackground()),
                        "the bar is not the colour its buttons are drawn in, so they show as buttons in either theme"));

                edt(() -> button(v[0], "Load them").doClick());
                until(() -> asked.size() == 2, "the page is drawn again");
                Expect.equal(asked.get(1), Boolean.TRUE, "this time with additional requests on");
                until(() -> !button(v[0], "Load them").isShowing(), "and the notice goes");
                Expect.equal(settings.getBool("render.allowHttp", false), false, "the setting is not changed");

                // Another response starts as the setting says.
                HttpMessage other = response("text/html", "<p>other</p>");
                edt(() -> v[0].show(settings, null, null, other));
                until(() -> asked.size() == 3 && !asked.get(2) && button(v[0], "Load them").isShowing(), "another response is drawn without, and has the notice");

                edt(() -> button(v[0], "Dismiss").doClick());
                until(() -> !button(v[0], "Load them").isShowing(), "the notice can be put away");
                settle();
                Expect.equal(asked.size(), 3, "without drawing again");
            } finally {
                RenderView.drawer = was;
                edt(() -> { if (f[0] != null) f[0].dispose(); });
            }
        });

        Harness.test("going back to a view shows the picture it had, without drawing the page again", () -> {
            java.util.concurrent.atomic.AtomicInteger drawn = new java.util.concurrent.atomic.AtomicInteger();
            RenderView.Drawer was = RenderView.drawer;
            RenderView.drawer = (page, settings) -> {
                drawn.incrementAndGet();
                return shot(600);
            };
            JFrame[] f = new JFrame[1];
            RenderView[] v = new RenderView[2];
            JTabbedPane[] tabs = new JTabbedPane[1];
            try {
                edt(() -> {
                    v[0] = new RenderView();
                    v[1] = new RenderView();
                    tabs[0] = new JTabbedPane();
                    tabs[0].addTab("one", v[0]);
                    tabs[0].addTab("two", v[1]);
                    f[0] = new JFrame("render view test");
                    f[0].getContentPane().add(tabs[0]);
                    f[0].setSize(640, 480);
                    f[0].setVisible(true);
                });
                // The window is laid out before anything is shown in it: a view still changing size is drawn again.
                settle();
                HttpMessage first = response("text/html", "<p>one</p>"), second = response("text/html", "<p>two</p>");
                edt(() -> v[0].show(null, null, null, first));
                until(() -> drawn.get() >= 1 && v[0].hasKept(), "the first view is drawn and its picture kept");
                settle();
                int firstDone = drawn.get();

                edt(() -> { tabs[0].setSelectedIndex(1); v[1].show(null, null, null, second); });
                until(() -> drawn.get() > firstDone && v[1].hasKept(), "the second view is drawn");
                settle();

                int before = drawn.get();
                edt(() -> tabs[0].setSelectedIndex(0));
                until(() -> pictureShown(v[0]), "back on the first view, its picture is on screen");
                settle();
                Expect.equal(drawn.get(), before, "and its page is not drawn again");

                int shownBefore = drawn.get();
                edt(() -> v[0].show(null, null, null, second));
                until(() -> drawn.get() == shownBefore + 1, "another response is drawn");

                int widerBefore = drawn.get();
                edt(() -> f[0].setSize(820, 480));
                until(() -> drawn.get() > widerBefore, "and a view made wider is drawn again, for its new width");
                settle();

                // Past the budget, the least lately shown goes, and is drawn again when next looked at.
                edt(() -> RenderView.keepBudget = 1);
                int lastBefore = drawn.get();
                edt(() -> v[0].show(null, null, null, first));
                until(() -> drawn.get() > lastBefore, "drawn");
                until(() -> !v[0].hasKept(), "a picture larger than the budget is not kept");
            } finally {
                RenderView.drawer = was;
                edt(() -> {
                    RenderView.keepBudget = 16L << 20;
                    if (f[0] != null) f[0].dispose();
                });
            }
            until(() -> RenderView.keptBytes() == 0L, "a view taken out of its window lets its picture go");
        });
    }

    /** A plain picture as the browser would send one, a PNG, at a width. */
    private static osertsuite.proxy.RenderBrowser.Shot shot(int width) { return shot(width, 0); }

    private static JButton button(Container root, String text) {
        for (JButton b : find(root, JButton.class)) if (text.equals(b.getText())) return b;
        return null;
    }

    private static String texts(Container root) {
        StringBuilder out = new StringBuilder();
        for (JLabel l : find(root, JLabel.class)) out.append(l.getText()).append('|');
        return out.toString();
    }

    private static osertsuite.proxy.RenderBrowser.Shot shot(int width, int held) {
        try {
            BufferedImage img = new BufferedImage(width, 40, BufferedImage.TYPE_INT_RGB);
            java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", png);
            return new osertsuite.proxy.RenderBrowser.Shot(img, 1, png.toByteArray(), held);
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    private static boolean pictureShown(RenderView v) {
        for (JScrollPane p : find(v, JScrollPane.class))
            if (p.isShowing() && p.getViewport().getView() != null && p.getViewport().getView().getPreferredSize().width > 0) return true;
        return false;
    }

    private static void settle() {
        try { Thread.sleep(400); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        edt(() -> { });
    }

    private static void until(java.util.function.BooleanSupplier done, String what) {
        long end = System.currentTimeMillis() + 10_000;
        boolean[] ok = { false };
        while (System.currentTimeMillis() < end) {
            edt(() -> ok[0] = done.getAsBoolean());
            if (ok[0]) return;
            try { Thread.sleep(40); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
        Expect.isTrue(false, what);
    }
}
