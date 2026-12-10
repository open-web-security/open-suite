package opensuite.repeater;

import opensuite.comparer.Diff;
import opensuite.core.Bytes;
import opensuite.core.HttpClient;
import opensuite.core.HttpMessage;
import opensuite.ui.Glyphs;
import opensuite.ui.Theme;
import opensuite.ui.Ui;

import javax.swing.*;
import javax.swing.text.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * The Diff view of a Repeater response: what changed between it and the first or the previous response of
 * the tab, as one text. What only the earlier response had is red and struck through, what only this one has
 * is green and underlined. It works on the raw text of headers and body, after a compressed body is unpacked.
 */
final class ResponseDiff extends JPanel {

    enum Against {
        PREVIOUS("Previous response"), FIRST("First response");
        private final String label;
        Against(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** Larger than this, a response is not compared: the diff is meant to be read. */
    static final int MAX_BYTES = 2 * 1024 * 1024;

    private final JComboBox<Against> against = new JComboBox<>(Against.values());
    private final JLabel count = Ui.label("");
    private final JTextPane text = new JTextPane();
    private final JLabel note = Ui.label("");
    private final CardLayout cards = new CardLayout();
    private final JPanel body = new JPanel(cards);
    private final List<Integer> starts = new ArrayList<>();
    private int at = -1;

    private List<HttpMessage> responses = List.of();   // the tab's history, a failed send as null
    private int pos = -1;
    private boolean stale;

    ResponseDiff() {
        super(new BorderLayout());
        against.setFocusable(true);
        against.getAccessibleContext().setAccessibleName("Compare with");
        against.addActionListener(e -> { stale = true; refresh(); });
        text.setEditable(false);
        text.setFont(Ui.MONO);
        note.setHorizontalAlignment(SwingConstants.CENTER);
        note.setForeground(Theme.MUTED);
        body.add(Ui.scroll(text), "diff");
        body.add(note, "note");

        JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
        head.setOpaque(false);
        head.add(Ui.label("Compare with:"));
        head.add(against);
        head.add(Box.createHorizontalStrut(8));
        head.add(count);
        head.add(Glyphs.button(Glyphs.arrow(16, Theme.ICON, 3), "Previous difference", () -> step(-1)));
        head.add(Glyphs.button(Glyphs.arrow(16, Theme.ICON, 0), "Next difference", () -> step(1)));

        JPanel key = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
        key.setOpaque(false);
        key.add(Ui.bold("Key:  "));
        key.add(chip(" − Only in the compared response ", Theme.DIFF_DELETED));
        key.add(Ui.bold("  "));
        key.add(chip(" + Only in this response ", Theme.DIFF_ADDED));
        key.add(Ui.label("   Word-level, on the raw text."));

        add(head, BorderLayout.NORTH);
        add(body, BorderLayout.CENTER);
        add(key, BorderLayout.SOUTH);
    }

    /** The tab's responses and which of them is on show. Compared now if this view is showing, otherwise when it is. */
    void setResponses(List<HttpMessage> responses, int pos) {
        this.responses = responses;
        this.pos = pos;
        stale = true;
        if (isShowing()) refresh();
    }

    /** Compare, if what is shown has changed since the last time. */
    void refresh() {
        if (!stale) return;
        stale = false;
        starts.clear();
        at = -1;
        HttpMessage current = pos >= 0 && pos < responses.size() ? responses.get(pos) : null;
        if (current == null) { say(responses.isEmpty() ? "No response yet." : "No response was received for this request."); return; }
        int from = baselineOf(responses, pos, (Against) against.getSelectedItem());
        if (from < 0) {
            say("No earlier response to compare with. Send again to see what changed.");
            return;
        }
        byte[] was = plain(responses.get(from)), now = plain(current);
        if (was.length > MAX_BYTES || now.length > MAX_BYTES) { say("A response is too large to compare here (over 2 MB)."); return; }
        List<Diff.Block> blocks = Diff.compare(was, now, true);
        render(blocks);
        int n = Diff.differences(blocks);
        count.setText(n == 0 ? "0 differences (identical)" : n == 1 ? "1 difference" : n + " differences");
        cards.show(body, "diff");
    }

    private void say(String message) {
        note.setText(message);
        count.setText("");
        cards.show(body, "note");
    }

    /** The index of the response to compare {@code pos} with, or -1: the nearest earlier one, or the first, that was received. */
    static int baselineOf(List<HttpMessage> responses, int pos, Against how) {
        if (how == Against.FIRST) {
            for (int i = 0; i < pos && i < responses.size(); i++) if (responses.get(i) != null) return i;
            return -1;
        }
        for (int i = Math.min(pos, responses.size()) - 1; i >= 0; i--) if (responses.get(i) != null) return i;
        return -1;
    }

    /** The message as text to compare: headers and body, the body unpacked when it was compressed. */
    static byte[] plain(HttpMessage m) {
        try {
            byte[] unpacked = HttpClient.decodeBody(m.header("Content-Encoding"), m.body(), MAX_BYTES);
            if (unpacked != null) return Bytes.concat(Bytes.slice(m.raw(), 0, m.bodyOffset()), unpacked);
        } catch (java.io.IOException | RuntimeException ignored) { /* not unpackable: compared as sent */ }
        return m.raw();
    }

    private void render(List<Diff.Block> blocks) {
        StyledDocument doc = text.getStyledDocument();
        text.setText("");
        try {
            for (Diff.Block b : blocks) {
                if (b.kind() != Diff.Kind.SAME) starts.add(doc.getLength());
                boolean same = b.kind() == Diff.Kind.SAME;
                insert(doc, b.left(), same ? null : removed());
                if (!same) insert(doc, b.right(), added());
            }
        } catch (BadLocationException ignored) { /* appending at the end cannot be out of range */ }
        text.setCaretPosition(0);
    }

    private static void insert(StyledDocument doc, String s, AttributeSet style) throws BadLocationException {
        if (!s.isEmpty()) doc.insertString(doc.getLength(), s, style);
    }

    private static AttributeSet removed() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setBackground(a, Theme.DIFF_DELETED);
        StyleConstants.setForeground(a, Theme.TEXT);
        StyleConstants.setStrikeThrough(a, true);
        return a;
    }

    private static AttributeSet added() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setBackground(a, Theme.DIFF_ADDED);
        StyleConstants.setForeground(a, Theme.TEXT);
        StyleConstants.setUnderline(a, true);
        return a;
    }

    private void step(int dir) {
        if (starts.isEmpty()) return;
        at = at < 0 ? (dir > 0 ? 0 : starts.size() - 1) : Math.floorMod(at + dir, starts.size());
        text.setCaretPosition(starts.get(at));
        try {
            java.awt.geom.Rectangle2D where = text.modelToView2D(starts.get(at));   // null until the view has been laid out
            if (where != null) text.scrollRectToVisible(where.getBounds());
        } catch (BadLocationException ignored) { }
        count.setText((at + 1) + " of " + starts.size() + (starts.size() == 1 ? " difference" : " differences"));
    }

    private static JLabel chip(String s, Color background) {
        JLabel l = Ui.bold(s);
        l.setOpaque(true);
        l.setBackground(background);
        l.setForeground(Theme.TEXT);
        return l;
    }

    // What the tests look at.
    String countText() { return count.getText(); }
    String noteText() { return note.getText(); }
    String shownText() { return text.getText(); }
    void against(Against a) { against.setSelectedItem(a); }
    void stepForTest(int dir) { step(dir); }
}
