package opensuite.ui;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
        catch (Exception e) { throw new AssertionError(e); }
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
    }
}
