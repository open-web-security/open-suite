package osertsuite.ui.settings;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Opens the accent colour picker and uses it as a person would.
 *
 * <p>The picker is only built when its button is clicked, so building every
 * settings page does not reach it. It went out once throwing on the way open,
 * because a plain JComponent has no accessible context to name; these cases
 * build it, paint it and drive each part.
 */
public final class AccentPickerTest {

    private static <T extends Component> List<T> find(Container root, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component c : root.getComponents()) {
            if (type.isInstance(c)) out.add(type.cast(c));
            if (c instanceof Container k) out.addAll(find(k, type));
        }
        return out;
    }

    private static JButton button(Container root, String text) {
        for (JButton b : find(root, JButton.class)) if (text.equals(b.getText())) return b;
        throw new AssertionError("no button " + text);
    }

    private static void press(Component c) {
        c.dispatchEvent(new MouseEvent(c, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(), 0, 5, 5, 1, false, MouseEvent.BUTTON1));
    }

    private static void run(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (Exception e) { throw new AssertionError(e); }
    }

    public void run() {
        Harness.suite("accent colour picker");

        Harness.test("the picker builds, lays out and paints", () -> run(() -> {
            JDialog d = AccentPicker.dialog(null, Theme.DEFAULT_ACCENT, new Color[1]);
            Expect.isTrue(d.getWidth() > 300 && d.getHeight() > 200, "the dialog has a size");
            BufferedImage img = new BufferedImage(d.getWidth(), d.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            d.getContentPane().paint(g);
            g.dispose();
            d.dispose();
        }));

        Harness.test("every ready-made colour is named for a screen reader", () -> run(() -> {
            JDialog d = AccentPicker.dialog(null, Theme.DEFAULT_ACCENT, new Color[1]);
            List<JComponent> swatches = new ArrayList<>();
            for (JComponent c : find(d.getContentPane(), JComponent.class))
                if (c.getClass().getSimpleName().equals("Swatch")) swatches.add(c);
            Expect.equal(swatches.size(), AccentPicker.PRESETS.length, "one swatch per preset");
            for (JComponent s : swatches) {
                Expect.isTrue(s.getAccessibleContext() != null, "a swatch has an accessible context");
                Expect.isTrue(s.getAccessibleContext().getAccessibleName() != null, "a swatch has a name");
            }
            d.dispose();
        }));

        Harness.test("a swatch, the hex field and Default each choose the colour Apply returns", () -> run(() -> {
            Color[] out = new Color[1];
            JDialog d = AccentPicker.dialog(null, Theme.DEFAULT_ACCENT, out);
            JComponent teal = null;
            for (JComponent c : find(d.getContentPane(), JComponent.class))
                if ("Teal".equals(c.getName())) teal = c;
            Expect.isTrue(teal != null, "the Teal swatch is there");
            press(teal);
            button(d.getContentPane(), "Apply").doClick();
            Expect.equal(Theme.hex(out[0]), "#008C99", "the swatch's colour");

            out[0] = null;
            d = AccentPicker.dialog(null, Theme.DEFAULT_ACCENT, out);
            JTextField hex = find(d.getContentPane(), JTextField.class).get(0);
            hex.setText("#7B3FA0");
            button(d.getContentPane(), "Apply").doClick();
            Expect.equal(Theme.hex(out[0]), "#7B3FA0", "the typed colour");

            out[0] = null;
            d = AccentPicker.dialog(null, new Color(0x7B3FA0), out);
            button(d.getContentPane(), "Default").doClick();
            button(d.getContentPane(), "Apply").doClick();
            Expect.equal(Theme.hex(out[0]), Theme.hex(Theme.DEFAULT_ACCENT), "the default");

            out[0] = Color.RED;
            d = AccentPicker.dialog(null, Theme.DEFAULT_ACCENT, out);
            out[0] = null;
            button(d.getContentPane(), "Cancel").doClick();
            Expect.isTrue(out[0] == null, "Cancel chooses nothing");
        }));
    }
}
