package osertsuite.comparer;

import osertsuite.core.Bytes;
import osertsuite.core.Settings;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.Set;

/** Masks in the Comparer: what each ready-made one finds, patterns of the user's own, bad and slow patterns, and a comparison that uses them. */
public final class CompareMaskTest {

    private static String mask(Set<String> ids, String custom, String text) {
        return Bytes.str(CompareMask.of(ids, custom).apply(Bytes.bytes(text)).data());
    }

    private static String preset(String id, String text) { return mask(Set.of(id), "", text); }

    public void run() {
        Harness.suite("comparer masks");

        Harness.test("dates and times are found in the forms responses use, and numbers that are not dates are left", () -> {
            Expect.equal(preset("dates", "at 2026-12-13T10:20:30Z ok"), "at [masked] ok", "ISO with Z");
            Expect.equal(preset("dates", "2026-12-13T10:20:30.123+02:00"), "[masked]", "ISO with fraction and offset");
            Expect.equal(preset("dates", "2026-12-13 10:20"), "[masked]", "date and time with a space");
            Expect.equal(preset("dates", "due 2026-12-13."), "due [masked].", "a date alone");
            Expect.equal(preset("dates", "Date: Sun, 13 Dec 2026 10:20:30 GMT\r\n"), "Date: [masked]\r\n", "HTTP date");
            Expect.equal(preset("dates", "v12026-12-13x 1234-56 20261213"), "v12026-12-13x 1234-56 20261213", "not dates: inside a word, too short, no dashes");
        });

        Harness.test("Unix timestamps are ten or thirteen digits starting with 1, on their own", () -> {
            Expect.equal(preset("epoch", "t=1765621230 and 1765621230123;"), "t=[masked] and [masked];", "seconds and milliseconds");
            Expect.equal(preset("epoch", "11765621230 1765621230123456 id=2765621230"), "11765621230 1765621230123456 id=2765621230", "11, 16 digits, and one starting with 2");
        });

        Harness.test("UUIDs and long tokens are found, and short words and numbers are not", () -> {
            Expect.equal(preset("uuids", "id=123E4567-e89b-12d3-a456-426614174000&x"), "id=[masked]&x", "a UUID in either case");
            Expect.equal(preset("uuids", "123e4567-e89b-12d3-a456-42661417400"), "123e4567-e89b-12d3-a456-42661417400", "one digit short");
            String token = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9";
            Expect.equal(preset("tokens", "Authorization: Bearer " + token + "\r\n"), "Authorization: Bearer [masked]\r\n", "a token");
            Expect.equal(preset("tokens", "abc.def " + "a".repeat(31) + " " + "9".repeat(10)), "abc.def " + "a".repeat(31) + " " + "9".repeat(10), "31 characters and a number are not tokens");
            Expect.equal(preset("tokens", "key=" + "A".repeat(40) + "=="), "key=[masked]", "base64 padding goes with the token");
        });

        Harness.test("patterns of the user's own are applied, in order, one to a line; blank and bad lines mask nothing", () -> {
            Expect.equal(mask(Set.of(), "csrf=\\w+\n\n  session=[a-f0-9]+  \n", "csrf=abc123&session=9f3a&x=1"), "[masked]&[masked]&x=1", "two patterns, spaces around a line ignored");
            Expect.equal(mask(Set.of(), "(unclosed\nok\\d", "ok7 (unclosed"), "[masked] (unclosed", "a line that is not a pattern is left out, the others apply");
            Expect.equal(mask(Set.of(), "(?i)SECRET", "a secret and a SeCrEt"), "a [masked] and a [masked]", "flags are the user's own");
            Expect.equal(mask(Set.of("dates", "nope"), "", "x 2026-12-13 y"), "x [masked] y", "an id that is not known is ignored");
        });

        Harness.test("the problems say which line is not a pattern", () -> {
            Expect.isTrue(CompareMask.problems("").isEmpty() && CompareMask.problems("a+\nb*\n").isEmpty(), "good patterns and blank lines");
            List<String> bad = CompareMask.problems("fine\n(oops\n\n[x");
            Expect.equal(bad.size(), 2, "two bad lines: " + bad);
            Expect.isTrue(bad.get(0).startsWith("Line 2: ") && bad.get(1).startsWith("Line 4: "), "named by their line: " + bad);
        });

        Harness.test("applying a mask leaves bytes alone: binary and non-ASCII data, a pattern that matches nothing or the empty text, no data", () -> {
            byte[] all = new byte[256];
            for (int i = 0; i < 256; i++) all[i] = (byte) i;
            CompareMask.Masked m = CompareMask.of(Set.of(), "zzz-not-here").apply(all);
            Expect.isTrue(java.util.Arrays.equals(m.data(), all), "all 256 byte values pass through");
            CompareMask withBytes = CompareMask.of(Set.of("uuids"), "");
            byte[] mixed = Bytes.bytes("\u00e9\u00ff 123e4567-e89b-12d3-a456-426614174000 \u0000\u0080");
            Expect.equal(Bytes.str(withBytes.apply(mixed).data()), "\u00e9\u00ff [masked] \u0000\u0080", "bytes either side of a match are as they were");
            Expect.equal(mask(Set.of(), "x*", "abc"), "abc", "a pattern that matches the empty text does not put the mark between letters");
            Expect.equal(mask(Set.of(), "x*", "axxb"), "a[masked]b", "…but still masks what it really finds");
            Expect.isTrue(CompareMask.NONE.apply(all).data() == all && CompareMask.NONE.isEmpty(), "no mask: the same array, nothing to say");
            Expect.equal(CompareMask.of(Set.of("dates"), "").apply(new byte[0]).data().length, 0, "no data");
            Expect.equal(CompareMask.of(Set.of("dates"), "a").describe(), "Dates and times, 1 pattern of your own", "what the window says");
            Expect.equal(CompareMask.of(Set.of(), "a\nb").describe(), "2 patterns of your own", "…and with two");
        });

        Harness.test("a pattern that would run for ever is left out and counted, and the rest still apply", () -> {
            String bait = "a".repeat(50_000);
            CompareMask.Masked m = CompareMask.of(Set.of("uuids"), "(.*)*b").apply(Bytes.bytes(bait + " 123e4567-e89c-12d3-a456-426614174000"));
            Expect.equal(m.skipped(), 1, "one pattern too slow");
            Expect.equal(Bytes.str(m.data()), bait + " [masked]", "the slow one changed nothing, the UUID mask applied");
            String deep = "ab".repeat(200_000);
            CompareMask.Masked overflow = CompareMask.of(Set.of(), "(?:a|b)*c").apply(Bytes.bytes(deep));
            Expect.equal(overflow.skipped(), 1, "a pattern that is too deep for the regex engine is left out too, not thrown");
            Expect.equal(Bytes.str(overflow.data()), deep, "…and changed nothing");
        });

        Harness.test("the choice is kept in the settings and read back", () -> {
            Settings s = new Settings();
            Expect.isTrue(CompareMask.fromSettings(s).isEmpty(), "nothing chosen to begin with");
            Expect.isTrue(CompareMask.fromSettings(null).isEmpty(), "no settings: no mask");
            CompareMask.save(s, Set.of("uuids", "dates"), "token=\\w+");
            Expect.equal(CompareMask.fromSettings(s).describe(), "Dates and times, UUIDs, 1 pattern of your own", "what was chosen");
            Expect.equal(Bytes.str(CompareMask.fromSettings(s).apply(Bytes.bytes("token=ab 2026-12-13")).data()), "[masked] [masked]", "and it works");
            CompareMask.save(s, Set.of(), "");
            Expect.isTrue(CompareMask.fromSettings(s).isEmpty(), "cleared");
            s.remove(CompareMask.PRESETS_KEY); s.remove(CompareMask.CUSTOM_KEY);
        });

        Harness.test("two responses that differ only in a date and an id show no difference with the mask, and a real one still shows", () -> {
            byte[] one = Bytes.bytes("HTTP/1.1 200 OK\r\nDate: Sun, 13 Dec 2026 10:20:30 GMT\r\nX-Id: 123e4567-e89b-12d3-a456-426614174000\r\n\r\nhello");
            byte[] two = Bytes.bytes("HTTP/1.1 200 OK\r\nDate: Mon, 14 Dec 2026 11:21:31 GMT\r\nX-Id: 9a8b7c6d-1111-2222-3333-444455556666\r\n\r\nhello");
            byte[] changed = Bytes.bytes("HTTP/1.1 200 OK\r\nDate: Mon, 14 Dec 2026 11:21:31 GMT\r\nX-Id: 9a8b7c6d-1111-2222-3333-444455556666\r\n\r\nHELLO");
            CompareMask mask = CompareMask.of(Set.of("dates", "uuids"), "");
            Expect.isTrue(Diff.differences(Diff.compare(one, two, true)) > 0, "without a mask they differ");
            Expect.equal(Diff.differences(Diff.compare(mask.apply(one).data(), mask.apply(two).data(), true)), 0, "with it they do not");
            Expect.equal(Diff.differences(Diff.compare(mask.apply(one).data(), mask.apply(two).data(), false)), 0, "byte by byte too");
            Expect.isTrue(Diff.differences(Diff.compare(mask.apply(one).data(), mask.apply(changed).data(), true)) > 0, "a difference that is not masked still shows");
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                CompareWindow[] w = new CompareWindow[2];
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    w[0] = new CompareWindow(new ComparerTool.Item(1, one), new ComparerTool.Item(2, two), true, null);
                    w[1] = new CompareWindow(new ComparerTool.Item(1, one), new ComparerTool.Item(2, two), true, null, mask);
                });
                Expect.isFalse(w[0].getTitle().contains("masked"), "no mask: the title says nothing of one: " + w[0].getTitle());
                Expect.isTrue(w[1].getTitle().contains("0 differences, masked"), "the title: " + w[1].getTitle());
                JTabbedPane tabs = (JTabbedPane) w[1].getContentPane();
                Expect.notNull(label(tabs.getComponentAt(1), "No difference in the method, path, status, headers, cookies or parameters."), "the Semantic tab agrees");
                Expect.notNull(label(w[1], "Masked: Dates and times, UUIDs. Masked parts show as [masked]."), "the window says what was masked");
                Expect.isNull(label(w[0], "Masked: Dates and times, UUIDs. Masked parts show as [masked]."), "and says nothing without a mask");
                javax.swing.SwingUtilities.invokeAndWait(() -> { w[0].dispose(); w[1].dispose(); });
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the Masks window paints, keeps a bad pattern from being saved, and keeps the choice", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            Settings s = new Settings();
            boolean[] saved = {false};
            onEdt(() -> {
                javax.swing.JDialog d = MaskDialog.dialog(null, s, saved);
                Expect.isTrue(d.getWidth() > 300 && d.getHeight() > 200, "the window has a size: " + d.getWidth() + "x" + d.getHeight());
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(d.getWidth(), d.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = img.createGraphics();
                d.getContentPane().paint(g);
                g.dispose();

                javax.swing.JTextArea patterns = null;
                for (javax.swing.JTextArea a : all(d.getContentPane(), javax.swing.JTextArea.class)) if (a.isEditable()) patterns = a;
                Expect.notNull(patterns, "the box for patterns is there");
                patterns.setText("(unclosed");
                button(d, "OK").doClick();
                Expect.isTrue(d.isDisplayable(), "a pattern that is not one keeps the window open");
                Expect.isFalse(saved[0], "and nothing is kept");
                boolean said = false;
                for (javax.swing.JLabel l : all(d.getContentPane(), javax.swing.JLabel.class)) said |= l.getText() != null && l.getText().startsWith("Line 1:");
                Expect.isTrue(said, "the window says which line is wrong");

                patterns.setText("id=\\d+");
                for (javax.swing.JCheckBox b : all(d.getContentPane(), javax.swing.JCheckBox.class)) if (b.getText().startsWith("UUIDs")) b.setSelected(true);
                button(d, "OK").doClick();
                Expect.isTrue(saved[0], "OK keeps the answer");
                Expect.isFalse(d.isDisplayable(), "and closes the window");
            });
            Expect.equal(CompareMask.fromSettings(s).describe(), "UUIDs, 1 pattern of your own", "what was kept");

            boolean[] cancelled = {false};
            onEdt(() -> {
                javax.swing.JDialog d = MaskDialog.dialog(null, s, cancelled);
                button(d, "Cancel").doClick();
                Expect.isFalse(cancelled[0], "Cancel keeps nothing");
            });
            Expect.equal(CompareMask.fromSettings(s).describe(), "UUIDs, 1 pattern of your own", "the earlier choice stands");
        });
    }

    private static JLabel label(Component c, String text) {
        if (c instanceof JLabel l && text.equals(l.getText())) return l;
        if (c instanceof Container k) for (Component child : k.getComponents()) { JLabel in = label(child, text); if (in != null) return in; }
        return null;
    }

    private static void onEdt(Runnable r) {
        try { javax.swing.SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException x) throw x;
            if (e.getCause() instanceof Error x) throw x;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    private static <T> java.util.List<T> all(java.awt.Container c, Class<T> type) {
        java.util.List<T> out = new java.util.ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof java.awt.Container kc) out.addAll(all(kc, type));
        }
        return out;
    }

    private static javax.swing.JButton button(javax.swing.JDialog d, String text) {
        for (javax.swing.JButton b : all(d.getContentPane(), javax.swing.JButton.class)) if (text.equals(b.getText())) return b;
        throw new AssertionError("no " + text + " button");
    }
}
