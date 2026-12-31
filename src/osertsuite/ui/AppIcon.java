package osertsuite.ui;

import javax.imageio.ImageIO;
import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * The logo: an open ring with a dot in its gap.
 *
 * <p>It is drawn here from its outline, so it is sharp at every size and scale. Two forms are used. The window icon the desktop
 * shows (taskbar, window switcher, dock) is the ring in white on a navy square, which reads on a panel of any colour. Inside the
 * application the ring alone is drawn on the theme's own background: navy in the light theme, white in the dark one.
 *
 * <p>The PNGs under {@code osertsuite/ui/icons/} and {@code icon/osertsuite.svg} are the same square, for the packaging scripts and
 * the desktop launcher; {@link #main} writes the PNGs again from this drawing.
 */
public final class AppIcon {

    private AppIcon() {}

    private static final int[] SIZES = {16, 24, 32, 48, 64, 128, 256};

    // The logo's own colours. They belong to the picture, not to the interface, and do not follow the accent.
    private static final Color NAVY = new Color(0x0B, 0x2A, 0x4A);
    private static final Color DOT_ON_LIGHT = new Color(0xD1, 0x23, 0x2F);
    private static final Color DOT_ON_DARK = new Color(0xFF, 0x5A, 0x5F);

    /** The window icon at the sizes a window manager typically wants: the white ring on its navy square. */
    public static List<BufferedImage> images() {
        List<BufferedImage> out = new ArrayList<>();
        for (int size : SIZES) out.add(tile(size));
        return out;
    }

    /** The ring alone at one size, for the places inside the application that show the logo. It follows the theme when painted. */
    public static Icon icon(int size) {
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    g2.translate(x, y);
                    // The ring's own box is 104 units, a unit of air around its 100.
                    g2.scale(size / 104.0, size / 104.0);
                    g2.translate(2, 2);
                    ring(g2, Theme.dark ? Color.WHITE : NAVY, Theme.dark ? DOT_ON_DARK : DOT_ON_LIGHT);
                } finally {
                    g2.dispose();
                }
            }
        };
    }

    /** The white ring on the navy square, {@code size} pixels each way. */
    static BufferedImage tile(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(NAVY);
        g.fillRect(0, 0, size, size);
        // The square is 200 units; the ring sits 21 in from each edge at 1.58 times its own size.
        g.scale(size / 200.0, size / 200.0);
        g.translate(21, 21);
        g.scale(1.58, 1.58);
        ring(g, Color.WHITE, DOT_ON_DARK);
        g.dispose();
        return img;
    }

    /**
     * The ring in its own 100 by 100 units: a circle of radius 40 about the middle, 16 thick, open for 55 degrees at the upper
     * right, with the dot in the opening.
     */
    private static void ring(Graphics2D g, Color ring, Color dot) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(ring);
        g.setStroke(new BasicStroke(16f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
        // From 17.5 degrees above the right-hand side, clockwise the long way round, to 17.5 degrees short of the top.
        g.draw(new Arc2D.Double(10, 10, 80, 80, 17.5, -305, Arc2D.OPEN));
        g.setColor(dot);
        g.fill(new Ellipse2D.Double(78.28 - 8.5, 21.72 - 8.5, 17, 17));
    }

    /**
     * Write the window icon as PNGs into a directory, named {@code osertsuite_<size>.png}, for the packaging scripts and the
     * desktop installer. Run with {@code java -cp dist/osertsuite.jar osertsuite.ui.AppIcon <dir>}.
     */
    public static void main(String[] args) throws Exception {
        java.io.File dir = new java.io.File(args.length > 0 ? args[0] : ".");
        dir.mkdirs();
        for (int size : SIZES) ImageIO.write(tile(size), "png", new java.io.File(dir, "osertsuite_" + size + ".png"));
        System.out.println("wrote icons to " + dir.getAbsolutePath());
    }
}
