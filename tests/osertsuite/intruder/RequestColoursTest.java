package osertsuite.intruder;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;

/** Intruder's request is drawn in the message editors' colours: names, parameter names and their values. */
public final class RequestColoursTest {

    private static String kinds(String line, boolean first, boolean headers) {
        StringBuilder b = new StringBuilder();
        for (int k : RequestColours.kinds(line, first, headers)) b.append(k);
        return b.toString();
    }

    public void run() {
        Harness.suite("intruder request colours");
        Harness.test("the request line, header names, cookie and form parameters each have their colour", () -> {
            Expect.equal(kinds("GET /p?cat=9 HTTP/1.1", true, false), "111111122203111111111", "request line: names, then cat = 9");
            Expect.equal(kinds("Host: a", false, true), "1111000", "a header's name");
            Expect.equal(kinds("Cookie: s=1", false, true), "11111100203", "a cookie's name and value");
            Expect.equal(kinds("a=1&bb=22", false, false), "203022033", "a form body");
            Expect.equal(kinds("{\"a\":1}", false, false), "0000000", "other bodies as plain text");
        });

        Harness.test("drawn, the panel shows the parameter colour", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                SwingUtilities.invokeAndWait(() -> {
                    osertsuite.ui.Theme.install();
                    PositionsPanel p = new PositionsPanel();
                    p.setRequest(new HttpService("shop.test", 80, false),
                            new HttpMessage("GET /products?category=shoes HTTP/1.1\r\nHost: shop.test\r\n\r\n".getBytes()));
                    p.setSize(900, 400);
                    p.doLayout();
                    for (java.awt.Component c : p.getComponents()) if (c instanceof java.awt.Container k) k.doLayout();
                    layoutAll(p);
                    BufferedImage img = new BufferedImage(900, 400, BufferedImage.TYPE_INT_RGB);
                    java.awt.Graphics2D g = img.createGraphics();
                    p.paint(g);
                    g.dispose();
                    int want = osertsuite.ui.Theme.CODE_PARAM.getRGB() & 0xFFFFFF;
                    boolean found = false;
                    for (int y = 0; y < img.getHeight() && !found; y++)
                        for (int x = 0; x < img.getWidth(); x++) if ((img.getRGB(x, y) & 0xFFFFFF) == want) { found = true; break; }
                    Expect.isTrue(found, "the parameter name is drawn in its colour");
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }

    private static void layoutAll(java.awt.Container c) {
        c.doLayout();
        for (java.awt.Component k : c.getComponents()) if (k instanceof java.awt.Container cc) layoutAll(cc);
    }
}
