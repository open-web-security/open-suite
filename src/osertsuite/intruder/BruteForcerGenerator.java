package osertsuite.intruder;


import osertsuite.i18n.I18n;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.util.ArrayList;
import java.util.List;

/** Every string over a character set, between a minimum and maximum length. */
class BruteForcerGenerator extends AbstractGenerator {

    private final JTextField charset = Ui.field("abcdefghijklmnopqrstuvwxyz0123456789");
    private final JTextField min = Ui.shortField("1");
    private final JTextField max = Ui.shortField("3");
    private final JPanel panel;

    BruteForcerGenerator() {
        DocumentListener dl = new DocumentListener() {
            public void insertUpdate(DocumentEvent e)  { fire(); }
            public void removeUpdate(DocumentEvent e)  { fire(); }
            public void changedUpdate(DocumentEvent e) { fire(); }
        };
        charset.getDocument().addDocumentListener(dl);
        min.getDocument().addDocumentListener(dl);
        max.getDocument().addDocumentListener(dl);

        panel = Ui.vbox(
                Ui.form(I18n.t("Character set:"), charset, I18n.t("Min length:"), min, I18n.t("Max length:"), max));
    }

    private int min() { try { return Math.max(0, Integer.parseInt(min.getText().trim())); } catch (Exception e) { return 1; } }
    private int max() { try { return Math.max(min(), Integer.parseInt(max.getText().trim())); } catch (Exception e) { return min(); } }

    @Override public String label() { return " brute forcer"; }
    @Override public String description() { return "Every string of the given characters between a shortest and a longest length."; }
    @Override public JComponent config() { return panel; }

    @Override public int count() {
        String cs = charset.getText();
        if (cs.isEmpty()) return 0;
        long total = 0;
        for (int len = min(); len <= max(); len++) {
            total += (long) Math.pow(cs.length(), len);
            if (total >= CAP) return CAP;
        }
        return (int) Math.min(total, CAP);
    }

    @Override public List<String> generate() {
        List<String> out = new ArrayList<>();
        String cs = charset.getText();
        if (cs.isEmpty()) return out;
        for (int len = min(); len <= max() && out.size() < CAP; len++) {
            emit(cs, new char[len], out);
        }
        return out;
    }

    /**
     * Every string of the buffer's length over the character set, the rightmost
     * character turning fastest, like an odometer. Counted in a loop rather than
     * by recursing once per character: the length is typed by the user, and a
     * call per character ran out of stack on the event thread when an attack
     * started with a long one.
     */
    private void emit(String cs, char[] buf, List<String> out) {
        int[] digit = new int[buf.length];
        java.util.Arrays.fill(buf, cs.charAt(0));
        while (out.size() < CAP) {
            out.add(new String(buf));
            int pos = buf.length - 1;
            while (pos >= 0 && digit[pos] == cs.length() - 1) {
                digit[pos] = 0;
                buf[pos] = cs.charAt(0);
                pos--;
            }
            if (pos < 0) return;   // every combination at this length is out
            buf[pos] = cs.charAt(++digit[pos]);
        }
    }
}
