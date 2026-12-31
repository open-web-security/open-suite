package osertsuite.intruder;

import osertsuite.ui.Theme;

import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.PlainView;
import javax.swing.text.Segment;
import javax.swing.text.Utilities;
import javax.swing.text.View;
import javax.swing.text.WrappedPlainView;
import java.awt.Color;
import java.awt.Graphics2D;

/**
 * The colours of a request in Intruder's positions editor, as the message editors draw a request: the request line and the
 * header names in one colour, parameter names in another, their values in a third, the rest as plain text. Only the drawing
 * changes; the text, the markers and the selection are the text area's own.
 */
final class RequestColours {

    private RequestColours() {}

    static final int TEXT = 0, NAME = 1, PARAM = 2, VALUE = 3;

    /** The colour kind of each character of one line, given which part of the request the line is in. */
    static int[] kinds(String line, boolean firstLine, boolean inHeaders) {
        int[] k = new int[line.length()];
        if (firstLine) {
            java.util.Arrays.fill(k, NAME);
            int q = line.indexOf('?'), space = line.lastIndexOf(' ');
            if (q >= 0) params(line, q + 1, space > q ? space : line.length(), '&', k);
            return k;
        }
        if (inHeaders) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                for (int i = 0; i < colon; i++) k[i] = NAME;
                if (line.substring(0, colon).trim().equalsIgnoreCase("Cookie")) params(line, colon + 1, line.length(), ';', k);
            }
            return k;
        }
        // The body: a form body's names and values; anything else as plain text.
        if (line.indexOf('=') > 0 && line.indexOf(' ') < 0 && !line.startsWith("{") && !line.startsWith("<")) params(line, 0, line.length(), '&', k);
        return k;
    }

    /** Mark the names and values of {@code name=value} pairs between {@code from} and {@code to}, split by {@code sep}. */
    private static void params(String line, int from, int to, char sep, int[] k) {
        int i = from;
        while (i < to) {
            int end = line.indexOf(sep, i);
            if (end < 0 || end > to) end = to;
            int eq = line.indexOf('=', i);
            if (eq < 0 || eq > end) eq = end;
            int s = i;
            while (s < eq && line.charAt(s) == ' ') s++;
            for (int c = s; c < eq; c++) k[c] = PARAM;
            if (eq < end) { k[eq] = TEXT; for (int c = eq + 1; c < end; c++) k[c] = VALUE; }
            if (end < to) k[end] = TEXT;
            i = end + 1;
        }
    }

    static Color colour(int kind) {
        return switch (kind) {
            case NAME -> Theme.CODE_NAME;
            case PARAM -> Theme.CODE_PARAM;
            case VALUE -> Theme.CODE_VALUE;
            default -> Theme.CODE_TEXT;
        };
    }

    /** The view for a text area: wrapped or not, as the area is. */
    static View view(Element e, boolean wrap) {
        return wrap ? new Wrapped(e) : new Plain(e);
    }

    /** Draw {@code p0..p1} of the document in the request's colours, from {@code x}; returns where the text ends. */
    static float draw(View v, Graphics2D g, float x, float y, int p0, int p1, javax.swing.text.TabExpander tabs) throws BadLocationException {
        javax.swing.text.Document doc = v.getDocument();
        Element root = doc.getDefaultRootElement();
        int lineIndex = root.getElementIndex(p0);
        Element lineEl = root.getElement(lineIndex);
        int lineStart = lineEl.getStartOffset();
        String line = doc.getText(lineStart, Math.max(0, lineEl.getEndOffset() - lineStart - 1));
        boolean inHeaders = true;
        for (int i = 1; i < lineIndex; i++) {
            Element el = root.getElement(i);
            if (el.getEndOffset() - el.getStartOffset() <= 1 || doc.getText(el.getStartOffset(), el.getEndOffset() - el.getStartOffset()).isBlank()) { inHeaders = false; break; }
        }
        int[] kinds = kinds(line, lineIndex == 0, inHeaders && lineIndex > 0 && !line.isBlank());
        Segment seg = new Segment();
        int at = p0;
        while (at < p1) {
            int idx = at - lineStart;
            int kind = idx >= 0 && idx < kinds.length ? kinds[idx] : TEXT;
            int end = at + 1;
            while (end < p1) {
                int j = end - lineStart;
                int kj = j >= 0 && j < kinds.length ? kinds[j] : TEXT;
                if (kj != kind) break;
                end++;
            }
            doc.getText(at, end - at, seg);
            g.setColor(colour(kind));
            x = Utilities.drawTabbedText(seg, x, y, g, tabs, at);
            at = end;
        }
        return x;
    }

    private static final class Plain extends PlainView {
        Plain(Element e) { super(e); }
        @Override protected float drawUnselectedText(Graphics2D g, float x, float y, int p0, int p1) throws BadLocationException {
            return draw(this, g, x, y, p0, p1, this);
        }
    }

    private static final class Wrapped extends WrappedPlainView {
        Wrapped(Element e) { super(e); }
        @Override protected float drawUnselectedText(Graphics2D g, float x, float y, int p0, int p1) throws BadLocationException {
            return draw(this, g, x, y, p0, p1, this);
        }
    }
}
