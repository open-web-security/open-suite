package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;

/** Tests that the suite's drawn icons are never cut off by the edge of their own image. */
public final class GlyphsFitTest {

    private static BufferedImage image(Icon icon) {
        BufferedImage img = new BufferedImage(icon.getIconWidth(), icon.getIconHeight(), BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = img.createGraphics();
        icon.paintIcon(null, g, 0, 0);
        g.dispose();
        return img;
    }

    private static int alpha(BufferedImage img, int x, int y) { return img.getRGB(x, y) >>> 24; }

    /** The most ink any pixel of the outermost ring of the image carries. */
    private static int edgeInk(BufferedImage img) {
        int n = img.getWidth(), most = 0;
        for (int i = 0; i < n; i++) {
            most = Math.max(most, Math.max(Math.max(alpha(img, i, 0), alpha(img, i, n - 1)), Math.max(alpha(img, 0, i), alpha(img, n - 1, i))));
        }
        return most;
    }

    public void run() {
        Harness.suite("glyph fit");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a ring that overflows its square is scaled to fit, its whole stroke kept", () -> {
            int s = 20;
            BufferedImage img = Glyphs.fitted(s, g -> {
                g.setColor(Color.BLACK);
                g.setStroke(new BasicStroke(2f));
                g.draw(new Ellipse2D.Double(0, 0, s, s));   // centred on the edge: half the stroke would be cut
            });
            int top = 0;
            for (int y = 0; y < s / 2; y++) top += alpha(img, s / 2, y);
            Expect.isTrue(top >= 400, "the stroke at the top is whole, not half: " + top);
            Expect.isTrue(edgeInk(img) < 200, "nothing sits on the outermost pixels: " + edgeInk(img));
        });

        Harness.test("a drawing that already has room is left as drawn", () -> {
            int s = 20;
            BufferedImage img = Glyphs.fitted(s, g -> {
                g.setColor(Color.BLACK);
                g.fill(new Ellipse2D.Double(4, 4, 12, 12));
            });
            Expect.equal(alpha(img, 10, 10), 255, "centre");
            Expect.equal(alpha(img, 4, 10) > 0 || alpha(img, 5, 10) > 0, true, "edge of the disc where it was drawn");
            Expect.equal(alpha(img, 2, 10), 0, "nothing outside it");
        });

        Harness.test("the gear, the help mark and the magnifier keep their whole outline at every size they are drawn", () -> {
            Color black = Color.BLACK;
            for (int s : new int[]{14, 16, 18, 20, 21, 24}) {
                Expect.isTrue(edgeInk(image(Glyphs.gear(s, black))) < 200, "gear " + s + ": " + edgeInk(image(Glyphs.gear(s, black))));
                Expect.isTrue(edgeInk(image(Glyphs.help(s, black))) < 200, "help " + s + ": " + edgeInk(image(Glyphs.help(s, black))));
                Expect.isTrue(edgeInk(image(Glyphs.searchLeft(s, black))) < 200, "searchLeft " + s + ": " + edgeInk(image(Glyphs.searchLeft(s, black))));
            }
        });
    }
}
