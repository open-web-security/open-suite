package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Numeric payloads, sequential or random, in decimal or hexadecimal. */
class NumbersGenerator extends AbstractGenerator {

    private final JTextField from = Ui.shortField("1");
    private final JTextField to   = Ui.shortField("100");
    private final JTextField step = Ui.shortField("1");
    private final JRadioButton sequential = Ui.radio(I18n.t("sequential"), true);
    private final JRadioButton random     = Ui.radio(I18n.t("random"), false);
    private final JRadioButton decimal     = Ui.radio(I18n.t("decimal"), true);
    private final JRadioButton hex         = Ui.radio(I18n.t("hex"), false);
    private final JPanel panel;

    NumbersGenerator() {
        ButtonGroup order = new ButtonGroup();
        order.add(sequential); order.add(random);
        ButtonGroup radix = new ButtonGroup();
        radix.add(decimal); radix.add(hex);

        DocumentListener dl = new DocumentListener() {
            public void insertUpdate(DocumentEvent e)  { fire(); }
            public void removeUpdate(DocumentEvent e)  { fire(); }
            public void changedUpdate(DocumentEvent e) { fire(); }
        };
        from.getDocument().addDocumentListener(dl);
        to.getDocument().addDocumentListener(dl);
        step.getDocument().addDocumentListener(dl);

        panel = Ui.vbox(
                Ui.form(I18n.t("From:"), from, I18n.t("To:"), to, I18n.t("Step:"), step),
                Ui.row(sequential, random),
                Ui.row(decimal, hex));
    }

    private double d(JTextField f, double def) {
        try { return Double.parseDouble(f.getText().trim()); } catch (Exception e) { return def; }
    }

    @Override public String label() { return " numbers"; }
    @Override public String description() { return "Numbers in a range, in order or at random, written in decimal or hex."; }
    @Override public JComponent config() { return panel; }

    @Override public int count() {
        double f = d(from, 0), t = d(to, 0), s = d(step, 1);
        if (s == 0) return 0;
        // Kept as a double until it is capped: a wide from/to, or a small step,
        // runs past Integer.MAX_VALUE, and casting that to an int before adding
        // one wrapped round to a negative count. The tab then showed no payloads
        // and the attack stopped at "The payload list is empty."
        double n = Math.floor(Math.abs(t - f) / Math.abs(s)) + 1;
        if (!(n > 0)) return 0;
        if (n <= CAP && Double.isFinite(s)) {
            // Counted again in decimal, as the numbers were typed: in doubles
            // 0.3 / 0.1 is 2.9999999999999996, and 0 to 0.3 by 0.1 lost the 0.3.
            n = BigDecimal.valueOf(t).subtract(BigDecimal.valueOf(f)).abs()
                    .divideToIntegralValue(BigDecimal.valueOf(Math.abs(s))).doubleValue() + 1;
        }
        return (int) Math.min(n, CAP);
    }

    @Override public List<String> generate() {
        double f = d(from, 0), t = d(to, 0), s = Math.abs(d(step, 1));
        List<String> out = new ArrayList<>();
        if (s == 0) return out;
        int n = count();
        boolean whole = f == Math.rint(f) && t == Math.rint(t) && s == Math.rint(s);
        if (random.isSelected()) {
            Random rnd = new Random();
            double lo = Math.min(f, t), hi = Math.max(f, t);
            for (int i = 0; i < n; i++) {
                double v = lo + rnd.nextDouble() * (hi - lo);
                out.add(format(whole ? Math.rint(v) : v, whole));
            }
        } else {
            double dir = t >= f ? 1 : -1;
            if (Double.isFinite(f) && Double.isFinite(s)) {
                // Stepped in decimal too: in doubles 0 to 1 by 0.1 gave 0.30000000000000004.
                BigDecimal first = BigDecimal.valueOf(f), by = BigDecimal.valueOf(dir * s);
                for (int i = 0; i < n; i++) out.add(format(first.add(by.multiply(BigDecimal.valueOf(i))), whole));
            } else {
                for (int i = 0; i < n; i++) out.add(format(f + dir * s * i, whole));
            }
        }
        return out;
    }

    private String format(double v, boolean whole) {
        if (hex.isSelected()) return Long.toHexString((long) v);
        if (whole) return String.valueOf((long) v);
        return String.valueOf(v);
    }

    /** A stepped number, written out in full (0.0001, not 1.0E-4) with at least one decimal place. */
    private String format(BigDecimal v, boolean whole) {
        if (hex.isSelected() || whole) return format(v.doubleValue(), whole);
        BigDecimal plain = v.stripTrailingZeros();
        return (plain.scale() < 1 ? plain.setScale(1) : plain).toPlainString();
    }
}
