package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JFrame;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Dimension;
import java.awt.image.BufferedImage;

/**
 * The line numbers beside a message are as tall as the text, and asking for their size does not make the text measure
 * every one of its lines again: the window asks at each layout, and a long message made every layout slow.
 */
public final class LineGutterTest {

    public void run() {
        Harness.suite("the line numbers beside a text");

        Harness.test("the gutter is as tall as the laid-out text and does not ask the text to measure itself again", () -> {
            try {
                int[] asked = {0};
                JTextArea[] area = {null};
                LineGutter[] gutter = {null};
                JFrame[] frame = {null};
                SwingUtilities.invokeAndWait(() -> {
                    StringBuilder b = new StringBuilder();
                    for (int i = 1; i <= 5000; i++) b.append("line ").append(i).append('\n');
                    area[0] = new JTextArea(b.toString()) {
                        @Override public Dimension getPreferredSize() { asked[0]++; return super.getPreferredSize(); }
                    };
                    gutter[0] = new LineGutter(area[0]);
                    JScrollPane sp = new JScrollPane(area[0]);
                    sp.setRowHeaderView(gutter[0]);
                    frame[0] = new JFrame();
                    frame[0].add(sp);
                    frame[0].setSize(600, 400);
                    frame[0].setVisible(true);
                });
                for (int i = 0; i < 4; i++) { SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(100); }
                int[] heights = {0, 0};
                SwingUtilities.invokeAndWait(() -> {
                    asked[0] = 0;
                    for (int i = 0; i < 50; i++) gutter[0].getPreferredSize();
                    heights[0] = gutter[0].getPreferredSize().height;
                    heights[1] = area[0].getHeight();
                });
                Expect.equal(heights[0], heights[1], "as tall as the text");
                Expect.isTrue(heights[1] > 5000 * 10, "the text holds its 5,000 lines: " + heights[1]);
                Expect.equal(asked[0], 0, "the text was not asked to measure itself");
                // A longer text: the gutter follows.
                SwingUtilities.invokeAndWait(() -> area[0].append("one more\nand another\n"));
                for (int i = 0; i < 4; i++) { SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(100); }
                SwingUtilities.invokeAndWait(() -> {
                    frame[0].validate();
                    heights[0] = gutter[0].getHeight();
                    heights[1] = area[0].getHeight();
                    BufferedImage img = new BufferedImage(gutter[0].getWidth(), 200, BufferedImage.TYPE_INT_RGB);
                    gutter[0].paint(img.createGraphics());
                    frame[0].dispose();
                });
                Expect.equal(heights[0], heights[1], "and follows it when it grows");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
