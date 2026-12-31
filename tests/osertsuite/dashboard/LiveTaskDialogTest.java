package osertsuite.dashboard;

import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** New live task: its Scan details page is laid out section under section, and its choices work. */
public final class LiveTaskDialogTest {

    private static <T> List<T> all(Component c, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) out.addAll(all(x, type));
        return out;
    }

    private static <T extends AbstractButton> T named(Component root, Class<T> type, String text) {
        for (T b : all(root, type)) if (text.equals(b.getText())) return b;
        return null;
    }

    private static Point at(Component c, Component root) { return SwingUtilities.convertPoint(c.getParent(), c.getLocation(), root); }

    public void run() {
        Harness.suite("new live task window");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("Scan details: the sections stand one under another, nothing is stretched, and the choices work", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    LiveTaskDialog d = new LiveTaskDialog(new SuiteContext(), null, null);
                    try {
                        d.pack();
                        d.setSize(800, 610);
                        d.validate();
                        d.getContentPane().doLayout();
                        for (Component c : all(d.getContentPane(), Component.class)) if (c instanceof Container k) k.doLayout();
                        Container root = d.getContentPane();
                        JComboBox<?> predefined = null;
                        for (JComboBox<?> b : all(root, JComboBox.class)) if ("Choose predefined task...".equals(String.valueOf(b.getItemAt(0)))) predefined = b;
                        Expect.isTrue(predefined != null, "the predefined tasks");
                        Expect.isTrue(predefined.getHeight() < 60, "its box is one line high: " + predefined.getHeight());
                        JRadioButton audit = named(root, JRadioButton.class, "Live audit"), crawl = named(root, JRadioButton.class, "Live passive crawl");
                        JRadioButton everything = named(root, JRadioButton.class, "Everything"), suite = named(root, JRadioButton.class, "Suite scope");
                        JCheckBox proxy = named(root, JCheckBox.class, "Proxy");
                        JCheckBox dedupe = named(root, JCheckBox.class, "Ignore duplicate items based on URL and parameter names");
                        Expect.isTrue(at(crawl, root).y > at(audit, root).y, "the two kinds stacked");
                        Expect.isTrue(at(proxy, root).y > at(crawl, root).y && at(everything, root).y > at(proxy, root).y
                                && at(suite, root).y > at(everything, root).y && at(dedupe, root).y > at(suite, root).y, "sections in order down the page");
                        Expect.isTrue(at(dedupe, root).y < 560, "all within the window: " + at(dedupe, root).y);
                        BufferedImage img = new BufferedImage(800, 610, BufferedImage.TYPE_INT_RGB);
                        Graphics2D g = img.createGraphics();
                        d.getRootPane().paint(g);
                        g.dispose();
                        predefined.setSelectedItem("Live passive crawl from Proxy (in-scope)");
                        Expect.isTrue(crawl.isSelected() && proxy.isSelected() && suite.isSelected(), "a predefined task sets the choices");
                        dedupe.doClick(0);
                        Expect.isTrue(dedupe.isSelected(), "the deduplication box ticks");
                        Expect.isTrue(d.result().passiveCrawl() && d.result().proxy(), "and the result says so");
                    } finally { d.dispose(); }
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
