package osertsuite.ui.theme;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;

/** The Issues detail's "In-band | Request | Response" box takes its colours from the theme in use. */
public final class GroupedTabsTest {

    private static int luma(int rgb) {
        int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
        return (r * 299 + g * 587 + b * 114) / 1000;
    }

    /** The colour inside the box of tab {@code i}, just left of its text. */
    private static int boxColour(boolean dark, int i) {
        Theme.configure(dark);
        int[] rgb = new int[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                JTabbedPane tabs = new JTabbedPane();
                tabs.setUI(new GroupedTabbedPaneUI(3));
                for (String t : new String[] { "Advisory", "Path to issue", "Log", "In-band", "Request", "Response" }) tabs.addTab(t, new JPanel());
                tabs.setSize(700, 120);
                tabs.doLayout();
                BufferedImage img = new BufferedImage(700, 120, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                tabs.paint(g);
                g.dispose();
                Rectangle r = tabs.getUI().getTabBounds(tabs, i);
                rgb[0] = img.getRGB(r.x + 3, r.y + r.height / 2) & 0xFFFFFF;
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            Theme.configure(false);   // leave the palette as the suite found it
        }
        return rgb[0];
    }

    public void run() {
        Harness.suite("grouped tabs");

        Harness.test("the box around In-band, Request and Response is pale in the light theme and dark in the dark one", () -> {
            if (GraphicsEnvironment.isHeadless()) return;
            int light = boxColour(false, 4), dark = boxColour(true, 4);
            Expect.isTrue(luma(light) > 200, "light theme: a pale box, so dark text reads on it: " + Integer.toHexString(light));
            Expect.isTrue(luma(dark) < 90, "dark theme: a dark box, so light text reads on it: " + Integer.toHexString(dark));
        });

        Harness.test("the box's edge sits between the background and the chosen tab's blue", () -> {
            Theme.configure(false);
            Color edge = GroupedTabbedPaneUI.mix(Theme.BG, Theme.CONTROL, 0.45);
            Expect.isTrue(Math.abs(edge.getRed() - 0x9C) <= 3 && Math.abs(edge.getGreen() - 0xB4) <= 3 && Math.abs(edge.getBlue() - 0xD2) <= 3,
                    "light theme: as before, within a shade: " + edge);
        });
    }
}
