package osertsuite.ui;


import osertsuite.i18n.I18n;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Notes that format as they are typed. A line begun with "# " becomes a heading, "- " a bulleted list and "1. " a numbered one, and
 * **bold**, *italic* and ~~struck~~ text take their form when the closing mark is typed; the toolbar does the same for what is
 * selected. A note is kept as Markdown, so a project file holds plain text, and "Edit as plain text" shows that text to edit
 * directly. It is drawn as styled text and never as HTML: nothing in a note is run or fetched, and a link is shown, not followed.
 */
public final class NotesEditor extends JPanel {
    /** Paragraph kinds, kept in a paragraph's attributes: 0 is ordinary text, 1 to 6 a heading of that level. */
    static final int NORMAL = 0, BULLET = 10, NUMBER = 11;
    static final String BLOCK = "osertsuite.notes.block";
    static final String LINK = "osertsuite.notes.link";
    /** The longest note read into styled text; a longer one is shown and kept as plain text. */
    static final int MOST_CHARS = 200_000;

    static final String PLAIN_TIP = "Edit as plain text", BOLD_TIP = "Bold", ITALIC_TIP = "Italic", STRIKE_TIP = "Strikethrough",
            BULLETS_TIP = "Bulleted list", NUMBERS_TIP = "Numbered list", LINK_TIP = "Insert link", OPEN_TIP = "Open in new window",
            DOCK_TIP = "Dock back";
    static final String[] STYLES = { "Normal text", "Heading 1", "Heading 2", "Heading 3", "Heading 4", "Heading 5", "Heading 6" };

    private final Consumer<String> onEdit;
    private final DefaultStyledDocument doc = new DefaultStyledDocument();
    final JTextPane formatted = new JTextPane();
    final JTextPane plain = new JTextPane();
    final JToggleButton plainToggle, bold, italic, strike;
    final JButton bullets, numbers, link, openWindow;
    final JComboBox<String> style;
    private final CardLayout modes = new CardLayout();
    private final JPanel modeCards = new JPanel(modes);
    private final JPanel content = new JPanel(new BorderLayout());
    private final CardLayout where = new CardLayout();
    private JDialog popped;
    /** True while the text is replaced from outside or reshaped by the editor itself: neither is an edit of the person's. */
    private boolean loading, applying, plainLoading;

    public NotesEditor(Consumer<String> onEdit) {
        super();
        this.onEdit = onEdit == null ? s -> { } : onEdit;
        setLayout(where);
        setOpaque(false);

        formatted.setEditorKit(new Kit());
        formatted.setDocument(doc);
        formatted.setFont(Ui.PLAIN);
        formatted.setBackground(Theme.CONTENT);
        formatted.setForeground(Theme.TEXT);
        formatted.setCaretColor(Theme.TEXT);
        formatted.setMargin(new Insets(6, 8, 6, 8));
        doc.setDocumentFilter(new Shortcuts());
        doc.addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { edited(); }
            @Override public void removeUpdate(DocumentEvent e) { edited(); }
            @Override public void changedUpdate(DocumentEvent e) { edited(); }
        });
        formatted.addCaretListener(e -> SwingUtilities.invokeLater(this::followCaret));

        plain.setFont(Ui.MONO);
        plain.setBackground(Theme.CONTENT);
        plain.setForeground(Theme.TEXT);
        plain.setCaretColor(Theme.TEXT);
        plain.setMargin(new Insets(6, 8, 6, 8));
        plain.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { plainEdited(); }
            @Override public void removeUpdate(DocumentEvent e) { plainEdited(); }
            @Override public void changedUpdate(DocumentEvent e) { }
        });

        plainToggle = Glyphs.markToggle(c -> letter("T", false, false, false, c), PLAIN_TIP, false);
        plainToggle.addActionListener(e -> setPlain(plainToggle.isSelected()));
        style = Ui.combo(STYLES);
        style.setToolTipText(I18n.t("Text style"));
        style.addActionListener(e -> { if (!followingCaret) applyStyle(style.getSelectedIndex()); });
        bold = Glyphs.markToggle(c -> letter("B", true, false, false, c), BOLD_TIP, false);
        italic = Glyphs.markToggle(c -> letter("I", false, true, false, c), ITALIC_TIP, false);
        strike = Glyphs.markToggle(c -> letter("S", false, false, true, c), STRIKE_TIP, false);
        bold.addActionListener(e -> toggleCharacter(StyleConstants.Bold, bold.isSelected()));
        italic.addActionListener(e -> toggleCharacter(StyleConstants.Italic, italic.isSelected()));
        strike.addActionListener(e -> toggleCharacter(StyleConstants.StrikeThrough, strike.isSelected()));
        bullets = Glyphs.button(listMark(false, Theme.TEXT), BULLETS_TIP, () -> toggleList(BULLET));
        numbers = Glyphs.button(listMark(true, Theme.TEXT), NUMBERS_TIP, () -> toggleList(NUMBER));
        link = Glyphs.button(linkMark(Theme.TEXT), LINK_TIP, this::askLink);
        openWindow = Glyphs.button(popMark(false, Theme.TEXT), OPEN_TIP, this::togglePopped);

        JPanel bar = new JPanel(new WrapFlow());
        bar.setOpaque(false);
        bar.add(plainToggle);
        bar.add(rule());
        bar.add(style);
        bar.add(Box.createHorizontalStrut(4));
        bar.add(bold);
        bar.add(italic);
        bar.add(strike);
        bar.add(rule());
        bar.add(bullets);
        bar.add(numbers);
        bar.add(rule());
        bar.add(link);
        bar.add(rule());
        bar.add(openWindow);
        // Narrow marks, so the whole row fits a side panel; a narrower panel takes the rest on a second row.
        for (Component c : bar.getComponents())
            if (c instanceof AbstractButton b) b.setPreferredSize(new Dimension(22 + Ui.fontGrowth(), Ui.tall(22)));
        style.setPreferredSize(new Dimension(Ui.em(104), style.getPreferredSize().height));
        JPanel barRow = new JPanel(new BorderLayout());
        barRow.setOpaque(false);
        barRow.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER), Ui.pad(6, 4, 6, 4)));
        barRow.add(bar, BorderLayout.CENTER);

        JScrollPane fScroll = Ui.scroll(formatted);
        fScroll.setBorder(null);
        JScrollPane pScroll = Ui.scroll(plain);
        pScroll.setBorder(null);
        modeCards.add(fScroll, "formatted");
        modeCards.add(pScroll, "plain");
        modeCards.setOpaque(false);
        content.setOpaque(true);
        content.setBackground(Theme.CONTENT);
        content.add(barRow, BorderLayout.NORTH);
        content.add(modeCards, BorderLayout.CENTER);
        add(content, "here");
        add(awayCard(), "away");
        where.show(this, "here");
    }

    // ---- the note as text ----

    /** Replace the note, as when another item is chosen; this is not an edit. */
    public void setMarkdown(String markdown) {
        String text = markdown == null ? "" : markdown;
        loading = true;
        try {
            readInto(text);
            if (plainToggle.isSelected()) setPlainText(text);
        } finally {
            loading = false;
        }
    }

    /** The note as Markdown. */
    public String markdown() {
        if (plainToggle.isSelected()) return plain.getText();
        return written();
    }

    private void edited() {
        if (loading || applying) return;
        onEdit.accept(written());
    }

    private void plainEdited() {
        if (plainLoading) return;
        SwingUtilities.invokeLater(this::colourPlain);
        if (!loading) onEdit.accept(plain.getText());
    }

    // ---- plain text: the Markdown itself ----

    private void setPlain(boolean on) {
        if (plainToggle.isSelected() != on) plainToggle.setSelected(on);
        if (on) {
            setPlainText(written());
        } else {
            loading = true;
            try { readInto(plain.getText()); } finally { loading = false; }
        }
        for (JComponent c : new JComponent[] { style, bold, italic, strike, bullets, numbers, link }) c.setEnabled(!on);
        modes.show(modeCards, on ? "plain" : "formatted");
        (on ? plain : formatted).requestFocusInWindow();
    }

    private void setPlainText(String text) {
        plainLoading = true;
        try { plain.setText(text); plain.setCaretPosition(0); } finally { plainLoading = false; }
        colourPlain();
    }

    private static final Pattern PLAIN_HEADING = Pattern.compile("(?m)^#{1,6} .*$");
    private static final Pattern PLAIN_LIST = Pattern.compile("(?m)^(?:[-*+]|\\d{1,9}[.)])(?= )");
    private static final Pattern PLAIN_MARKS = Pattern.compile("\\*\\*|~~|(?<![\\\\*])\\*(?!\\*)|\\]\\([^)\\s]*\\)|\\[");

    /** Colour the marks of the Markdown, so its shape can be seen: headings, list marks, and the marks of emphasis and links. */
    private void colourPlain() {
        StyledDocument d = plain.getStyledDocument();
        String text = plain.getText();
        if (text.length() > MOST_CHARS) return;
        SimpleAttributeSet base = new SimpleAttributeSet();
        StyleConstants.setForeground(base, Theme.TEXT);
        d.setCharacterAttributes(0, text.length(), base, true);
        mark(d, PLAIN_HEADING.matcher(text), Theme.CODE_PARAM);
        mark(d, PLAIN_LIST.matcher(text), Theme.CODE_VALUE);
        mark(d, PLAIN_MARKS.matcher(text), Theme.MUTED);
    }

    private static void mark(StyledDocument d, Matcher m, Color c) {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, c);
        while (m.find()) d.setCharacterAttributes(m.start(), m.end() - m.start(), a, false);
    }

    // ---- reading Markdown into styled text ----

    private static final Pattern HEADING_LINE = Pattern.compile("^(#{1,6}) (.*)$");
    private static final Pattern BULLET_LINE = Pattern.compile("^[-*+] (.*)$");
    private static final Pattern NUMBER_LINE = Pattern.compile("^\\d{1,9}[.)] (.*)$");

    private void readInto(String text) {
        applying = true;
        try {
            doc.remove(0, doc.getLength());
            // What is left is one empty line, which keeps the kind of the line it was: it starts again as ordinary text.
            setBlock(doc.getDefaultRootElement().getElement(0), NORMAL);
            if (text.length() > MOST_CHARS) {
                doc.insertString(0, text, normalChars());
                return;
            }
            String[] lines = text.split("\r?\n", -1);
            int at = 0;
            int[] blocks = new int[lines.length];
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                int block = NORMAL;
                Matcher m;
                if ((m = HEADING_LINE.matcher(line)).matches()) { block = m.group(1).length(); line = m.group(2); }
                else if ((m = BULLET_LINE.matcher(line)).matches()) { block = BULLET; line = m.group(1); }
                else if ((m = NUMBER_LINE.matcher(line)).matches()) { block = NUMBER; line = m.group(1); }
                blocks[i] = block;
                List<Run> runs = new ArrayList<>();
                inline(line, new SimpleAttributeSet(), runs);
                for (Run r : runs) {
                    SimpleAttributeSet a = new SimpleAttributeSet(r.attrs);
                    headingSize(a, block);
                    doc.insertString(at, r.text, a);
                    at += r.text.length();
                }
                if (i < lines.length - 1) {
                    SimpleAttributeSet nl = normalChars();
                    headingSize(nl, block);
                    doc.insertString(at, "\n", nl);
                    at++;
                }
            }
            Element root = doc.getDefaultRootElement();
            for (int i = 0; i < blocks.length && i < root.getElementCount(); i++) setBlock(root.getElement(i), blocks[i]);
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        } finally {
            applying = false;
        }
    }

    private record Run(String text, AttributeSet attrs) {}

    /** Read the inline marks of one line: \escapes, **bold**, *italic* or _italic_, ~~struck~~ and [text](address). */
    static void inline(String s, AttributeSet base, List<Run> out) {
        StringBuilder plainText = new StringBuilder();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < n && "\\*_~[]#-+.)".indexOf(s.charAt(i + 1)) >= 0) {
                plainText.append(s.charAt(i + 1));
                i += 2;
                continue;
            }
            String marker = s.startsWith("**", i) ? "**" : s.startsWith("~~", i) ? "~~" : (c == '*' || c == '_') ? String.valueOf(c) : null;
            if (marker != null && (c != '_' || i == 0 || !Character.isLetterOrDigit(s.charAt(i - 1)))) {
                int close = close(s, marker, i + marker.length());
                if (close > i + marker.length()) {
                    flush(plainText, base, out);
                    SimpleAttributeSet a = new SimpleAttributeSet(base);
                    switch (marker) {
                        case "**" -> StyleConstants.setBold(a, true);
                        case "~~" -> StyleConstants.setStrikeThrough(a, true);
                        default -> StyleConstants.setItalic(a, true);
                    }
                    inline(s.substring(i + marker.length(), close), a, out);
                    i = close + marker.length();
                    continue;
                }
            }
            if (c == '[') {
                int mid = s.indexOf("](", i + 1);
                int end = mid < 0 ? -1 : s.indexOf(')', mid + 2);
                if (mid > i + 1 && end > mid + 2 && s.substring(mid + 2, end).chars().noneMatch(Character::isWhitespace)) {
                    flush(plainText, base, out);
                    SimpleAttributeSet a = new SimpleAttributeSet(base);
                    linkStyle(a, s.substring(mid + 2, end));
                    inline(s.substring(i + 1, mid), a, out);
                    i = end + 1;
                    continue;
                }
            }
            plainText.append(c);
            i++;
        }
        flush(plainText, base, out);
    }

    /**
     * Where the mark that closes one opened before {@code from} begins, or -1. Of a run of mark characters the last ones close it,
     * so ***both*** is bold around italic. An underscore closes only where a word ends.
     */
    private static int close(String s, String marker, int from) {
        int j = from;
        while (true) {
            j = s.indexOf(marker, j);
            if (j < 0) return -1;
            if (j > 0 && s.charAt(j - 1) == '\\') { j++; continue; }
            while (j + marker.length() < s.length() && s.charAt(j + marker.length()) == marker.charAt(0)) j++;
            if (marker.equals("_") && j + 1 < s.length() && Character.isLetterOrDigit(s.charAt(j + 1))) { j++; continue; }
            return j;
        }
    }

    private static void flush(StringBuilder text, AttributeSet base, List<Run> out) {
        if (text.length() == 0) return;
        SimpleAttributeSet a = new SimpleAttributeSet(normalChars());
        a.addAttributes(base);
        out.add(new Run(text.toString(), a));
        text.setLength(0);
    }

    // ---- writing styled text as Markdown ----

    private String written() {
        StringBuilder out = new StringBuilder();
        Element root = doc.getDefaultRootElement();
        int number = 0;
        for (int i = 0; i < root.getElementCount(); i++) {
            Element p = root.getElement(i);
            int block = blockOf(p);
            number = block == NUMBER ? number + 1 : 0;
            if (i > 0) out.append('\n');
            if (block >= 1 && block <= 6) out.append("#".repeat(block)).append(' ');
            else if (block == BULLET) out.append("- ");
            else if (block == NUMBER) out.append(number).append(". ");
            int lineStart = out.length();
            String key = null;
            StringBuilder run = new StringBuilder();
            AttributeSet runAttrs = null;
            for (int j = 0; j < p.getElementCount(); j++) {
                Element leaf = p.getElement(j);
                String text = text(leaf.getStartOffset(), leaf.getEndOffset() - leaf.getStartOffset()).replace("\n", "");
                if (text.isEmpty()) continue;
                String k = runKey(leaf.getAttributes(), block);
                if (!k.equals(key) && run.length() > 0) { out.append(wrap(run.toString(), runAttrs, block)); run.setLength(0); }
                key = k;
                runAttrs = leaf.getAttributes();
                run.append(text);
            }
            if (run.length() > 0) out.append(wrap(run.toString(), runAttrs, block));
            // An ordinary line that would read as a heading or a list is kept as it is with a backslash before it.
            if (block == NORMAL && out.length() > lineStart) {
                String line = out.substring(lineStart);
                if (HEADING_LINE.matcher(line).matches() || BULLET_LINE.matcher(line).matches()) {
                    out.insert(lineStart, '\\');
                } else if (NUMBER_LINE.matcher(line).matches()) {
                    int dot = lineStart;
                    while (Character.isDigit(out.charAt(dot))) dot++;
                    out.insert(dot, '\\');
                }
            }
        }
        return out.toString();
    }

    private static String runKey(AttributeSet a, int block) {
        boolean heading = block >= 1 && block <= 6;
        return (StyleConstants.isBold(a) && !heading) + "|" + StyleConstants.isItalic(a) + "|" + StyleConstants.isStrikeThrough(a) + "|" + a.getAttribute(LINK);
    }

    private static String wrap(String text, AttributeSet a, int block) {
        String s = escape(text);
        boolean heading = block >= 1 && block <= 6;
        if (StyleConstants.isStrikeThrough(a)) s = "~~" + s + "~~";
        if (StyleConstants.isItalic(a)) s = "*" + s + "*";
        if (StyleConstants.isBold(a) && !heading) s = "**" + s + "**";
        Object url = a.getAttribute(LINK);
        if (url instanceof String u) s = "[" + s + "](" + u + ")";
        return s;
    }

    /** A backslash before each character that would otherwise be read as a mark. */
    static String escape(String text) {
        StringBuilder b = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean mark = c == '\\' || c == '*' || c == '~' || c == '[' || c == ']'
                    || c == '_' && (i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1)) || i + 1 >= text.length() || !Character.isLetterOrDigit(text.charAt(i + 1)));
            if (mark) b.append('\\');
            b.append(c);
        }
        return b.toString();
    }

    // ---- shapes of text ----

    private static SimpleAttributeSet normalChars() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setFontFamily(a, Ui.PLAIN.getFamily());
        StyleConstants.setFontSize(a, Ui.PLAIN.getSize());
        StyleConstants.setForeground(a, Theme.TEXT);
        return a;
    }

    /** The size of a heading's letters: the larger the higher the level. */
    static int headingPoints(int level) {
        int base = Ui.PLAIN.getSize();
        return switch (level) {
            case 1 -> Math.round(base * 1.75f);
            case 2 -> Math.round(base * 1.5f);
            case 3 -> Math.round(base * 1.3f);
            case 4 -> Math.round(base * 1.15f);
            default -> base;
        };
    }

    private static void headingSize(MutableAttributeSet a, int block) {
        boolean heading = block >= 1 && block <= 6;
        StyleConstants.setFontSize(a, heading ? headingPoints(block) : Ui.PLAIN.getSize());
        if (heading && block >= 5) StyleConstants.setBold(a, true);
    }

    private static void linkStyle(MutableAttributeSet a, String url) {
        a.addAttribute(LINK, url);
        StyleConstants.setUnderline(a, true);
        StyleConstants.setForeground(a, Theme.ACCENT);
    }

    static int blockOf(Element paragraph) {
        Object b = paragraph.getAttributes().getAttribute(BLOCK);
        return b instanceof Integer i ? i : NORMAL;
    }

    private void setBlock(Element paragraph, int block) {
        SimpleAttributeSet p = new SimpleAttributeSet();
        p.addAttribute(BLOCK, block);
        StyleConstants.setLeftIndent(p, block == BULLET || block == NUMBER ? 22f : 0f);
        StyleConstants.setSpaceAbove(p, block >= 1 && block <= 6 ? 4f : 0f);
        doc.setParagraphAttributes(paragraph.getStartOffset(), 0, p, false);
        // The letters of the whole line, its line end included, take the size of the line's kind.
        SimpleAttributeSet size = new SimpleAttributeSet();
        headingSize(size, block);
        if (!(block >= 5 && block <= 6)) StyleConstants.setBold(size, false);
        int start = paragraph.getStartOffset(), end = Math.min(paragraph.getEndOffset(), doc.getLength() + 1);
        if (block >= 1 && block <= 6 || wasHeadingSized(paragraph)) doc.setCharacterAttributes(start, end - start, size, false);
    }

    private boolean wasHeadingSized(Element paragraph) {
        if (paragraph.getElementCount() == 0) return false;
        Object s = paragraph.getElement(0).getAttributes().getAttribute(StyleConstants.FontSize);
        return s instanceof Integer i && i != Ui.PLAIN.getSize();
    }

    private String text(int offset, int length) {
        try { return doc.getText(offset, Math.max(0, Math.min(length, doc.getLength() - offset))); }
        catch (BadLocationException e) { return ""; }
    }

    // ---- typing ----

    private static final Pattern BLOCK_MARK = Pattern.compile("^(#{1,6}|[-*+]|\\d{1,9}[.)]) $");
    private static final Pattern BOLD_END = Pattern.compile("(?<![*\\\\])\\*\\*([^*\\n]+?)\\*\\*$");
    private static final Pattern STRIKE_END = Pattern.compile("(?<![~\\\\])~~([^~\\n]+?)~~$");
    private static final Pattern ITALIC_END = Pattern.compile("(?<![*\\w\\\\])\\*([^*\\s](?:[^*\\n]*?[^*\\s\\\\])?)\\*$");
    private static final Pattern UNDERSCORE_END = Pattern.compile("(?<![_\\w\\\\])_([^_\\s](?:[^_\\n]*?[^_\\s\\\\])?)_$");

    /** Reshapes the note as a mark is typed: a line's opening mark, the closing mark of emphasis, and a line end. */
    private final class Shortcuts extends DocumentFilter {
        @Override public void insertString(FilterBypass fb, int offset, String s, AttributeSet a) throws BadLocationException {
            fb.insertString(offset, s, a);
            typed(fb, offset, s);
        }

        @Override public void replace(FilterBypass fb, int offset, int length, String s, AttributeSet a) throws BadLocationException {
            fb.replace(offset, length, s, a);
            if (s != null) typed(fb, offset, s);
        }

        private void typed(FilterBypass fb, int offset, String s) throws BadLocationException {
            if (loading || applying || s.length() != 1) return;
            int before0 = doc.getLength();
            applying = true;
            try {
                reshape(fb, offset, s);
            } finally {
                applying = false;
            }
            if (doc.getLength() != before0 || s.charAt(0) == '\n') edited();
        }

        private void reshape(FilterBypass fb, int offset, String s) throws BadLocationException {
            {
                char c = s.charAt(0);
                Element para = doc.getParagraphElement(offset);
                int start = para.getStartOffset();
                String before = doc.getText(start, offset + 1 - start);
                if (c == '\n') { lineEnded(fb, offset); return; }
                if (c == ' ' && blockOf(para) == NORMAL) {
                    Matcher m = BLOCK_MARK.matcher(before);
                    if (m.matches()) {
                        fb.remove(start, before.length());
                        String mark = m.group(1);
                        int block = mark.startsWith("#") ? mark.length() : Character.isDigit(mark.charAt(0)) ? NUMBER : BULLET;
                        setBlock(doc.getParagraphElement(start), block);
                        SwingUtilities.invokeLater(() -> inputFor(block));
                    }
                    return;
                }
                if (c == '*' || c == '~' || c == '_') {
                    Matcher m;
                    Object style;
                    if ((m = BOLD_END.matcher(before)).find()) style = StyleConstants.Bold;
                    else if ((m = STRIKE_END.matcher(before)).find()) style = StyleConstants.StrikeThrough;
                    else if (c == '*' && (m = ITALIC_END.matcher(before)).find()) style = StyleConstants.Italic;
                    else if (c == '_' && (m = UNDERSCORE_END.matcher(before)).find()) style = StyleConstants.Italic;
                    else return;
                    int markLen = (m.group(0).length() - m.group(1).length()) / 2;
                    int openAt = start + m.start(), innerLen = m.group(1).length();
                    fb.remove(openAt + markLen + innerLen, markLen);
                    fb.remove(openAt, markLen);
                    SimpleAttributeSet on = new SimpleAttributeSet();
                    on.addAttribute(style, Boolean.TRUE);
                    doc.setCharacterAttributes(openAt, innerLen, on, false);
                    // What is typed next is ordinary again.
                    SwingUtilities.invokeLater(() -> {
                        MutableAttributeSet input = formatted.getInputAttributes();
                        input.removeAttribute(style);
                        syncButtons();
                    });
                }
            }
        }

        /** A line end: a list goes on, an empty list line ends the list, and the line after a heading is ordinary text. */
        private void lineEnded(FilterBypass fb, int offset) throws BadLocationException {
            Element ended = doc.getParagraphElement(offset);
            int block = blockOf(ended);
            String line = doc.getText(ended.getStartOffset(), offset - ended.getStartOffset());
            if ((block == BULLET || block == NUMBER) && line.isEmpty()) {
                fb.remove(offset, 1);
                setBlock(doc.getParagraphElement(offset), NORMAL);
                return;
            }
            Element next = doc.getParagraphElement(Math.min(offset + 1, doc.getLength()));
            int nextBlock = block == BULLET || block == NUMBER ? block : NORMAL;
            setBlock(next, nextBlock);
            if (block >= 1 && block <= 6) SwingUtilities.invokeLater(() -> inputFor(NORMAL));
        }
    }

    /** What is typed next takes the size of the line's kind. */
    private void inputFor(int block) {
        MutableAttributeSet input = formatted.getInputAttributes();
        headingSize(input, block);
        if (!(block >= 5 && block <= 6)) input.removeAttribute(StyleConstants.Bold);
        syncButtons();
    }

    // ---- the toolbar ----

    private boolean followingCaret;

    /** Show the style and marks of where the caret is. */
    private void followCaret() {
        if (plainToggle.isSelected()) return;
        followingCaret = true;
        try {
            int block = blockOf(doc.getParagraphElement(formatted.getCaretPosition()));
            style.setSelectedIndex(block >= 1 && block <= 6 ? block : 0);
            syncButtons();
        } finally {
            followingCaret = false;
        }
    }

    private void syncButtons() {
        AttributeSet a = formatted.getInputAttributes();
        bold.setSelected(StyleConstants.isBold(a) && blockOf(doc.getParagraphElement(formatted.getCaretPosition())) == NORMAL);
        italic.setSelected(StyleConstants.isItalic(a));
        strike.setSelected(StyleConstants.isStrikeThrough(a));
    }

    private void applyStyle(int index) {
        int from = formatted.getSelectionStart(), to = formatted.getSelectionEnd();
        applying = true;
        try {
            for (Element p : paragraphs(from, to)) {
                int block = blockOf(p);
                if (index == 0 && block >= 1 && block <= 6 || index > 0) setBlock(p, index);
            }
        } finally {
            applying = false;
        }
        inputFor(index);
        edited();
        formatted.requestFocusInWindow();
    }

    private void toggleCharacter(Object attribute, boolean on) {
        int from = formatted.getSelectionStart(), to = formatted.getSelectionEnd();
        if (from == to) {
            MutableAttributeSet input = formatted.getInputAttributes();
            if (on) input.addAttribute(attribute, Boolean.TRUE); else input.removeAttribute(attribute);
        } else {
            SimpleAttributeSet a = new SimpleAttributeSet();
            a.addAttribute(attribute, on);
            doc.setCharacterAttributes(from, to - from, a, false);
        }
        formatted.requestFocusInWindow();
    }

    private void toggleList(int kind) {
        int from = formatted.getSelectionStart(), to = formatted.getSelectionEnd();
        List<Element> ps = paragraphs(from, to);
        boolean allKind = ps.stream().allMatch(p -> blockOf(p) == kind);
        applying = true;
        try {
            for (Element p : ps) setBlock(p, allKind ? NORMAL : kind);
        } finally {
            applying = false;
        }
        edited();
        formatted.repaint();
        formatted.requestFocusInWindow();
    }

    private List<Element> paragraphs(int from, int to) {
        List<Element> out = new ArrayList<>();
        Element root = doc.getDefaultRootElement();
        int first = root.getElementIndex(from), last = root.getElementIndex(Math.max(from, to - (to > from ? 1 : 0)));
        for (int i = first; i <= last; i++) out.add(root.getElement(i));
        return out;
    }

    /** "Insert link": a text and an address; the text replaces what is selected. */
    private void askLink() {
        JTextField text = Ui.field(formatted.getSelectedText() == null ? "" : formatted.getSelectedText());
        JTextField url = Ui.field("");
        JPanel form = Ui.vbox(Ui.label(I18n.t("Text")), Box.createVerticalStrut(4), text, Box.createVerticalStrut(10), Ui.label("URL"),
                Box.createVerticalStrut(4), url);
        form.setPreferredSize(new Dimension(Ui.em(300), form.getPreferredSize().height));
        // Cancel comes first and OK after it. Option windows lay their buttons out last to first, so the choices are given in that
        // order.
        String[] choices = { "OK", "Cancel" };
        JOptionPane pane = new JOptionPane(form, JOptionPane.PLAIN_MESSAGE, JOptionPane.DEFAULT_OPTION, null, choices, choices[0]);
        JDialog d = pane.createDialog(SwingUtilities.getWindowAncestor(this), "Insert link");
        d.setVisible(true);
        d.dispose();
        if ("OK".equals(pane.getValue())) insertLink(text.getText(), url.getText());
    }

    /** Put a link with this text and address where the selection is; nothing happens without both. */
    void insertLink(String text, String url) {
        if (text == null || text.isBlank() || url == null || url.isBlank() || url.strip().chars().anyMatch(Character::isWhitespace)) return;
        int from = formatted.getSelectionStart(), to = formatted.getSelectionEnd();
        SimpleAttributeSet a = new SimpleAttributeSet(normalChars());
        linkStyle(a, url.strip());
        try {
            doc.remove(from, to - from);
            doc.insertString(from, text, a);
        } catch (BadLocationException e) {
            return;
        }
        formatted.getInputAttributes().removeAttribute(LINK);
        formatted.getInputAttributes().removeAttribute(StyleConstants.Underline);
        formatted.getInputAttributes().addAttribute(StyleConstants.Foreground, Theme.TEXT);
    }

    // ---- a window of its own ----

    /** Whether the editor is now in a window of its own. */
    boolean poppedOut() { return popped != null; }

    private void togglePopped() {
        if (popped == null) popOut(); else dockBack();
    }

    void popOut() {
        if (popped != null) return;
        Window owner = SwingUtilities.getWindowAncestor(this);
        popped = new JDialog(owner, I18n.t("Markdown Editor"), Dialog.ModalityType.MODELESS);
        popped.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        popped.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { dockBack(); }
        });
        remove(content);
        popped.setContentPane(content);
        openWindow.setIcon(popMark(true, Theme.TEXT));
        openWindow.setToolTipText(DOCK_TIP);
        where.show(this, "away");
        popped.setSize(Ui.em(400), Ui.em(600));
        popped.setLocationRelativeTo(owner);
        popped.setVisible(true);
        revalidate();
        repaint();
    }

    void dockBack() {
        if (popped == null) return;
        JDialog d = popped;
        popped = null;
        d.setContentPane(new JPanel());
        d.dispose();
        add(content, "here");
        openWindow.setIcon(popMark(false, Theme.TEXT));
        openWindow.setToolTipText(OPEN_TIP);
        where.show(this, "here");
        revalidate();
        repaint();
    }

    private JComponent awayCard() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(true);
        p.setBackground(Theme.CONTENT);
        JLabel said = Ui.label(I18n.t("Editor is open in a separate window"));
        JButton front = Ui.button(I18n.t("Bring to front"), I18n.t("Show the window the notes are in"));
        front.addActionListener(e -> { if (popped != null) { popped.toFront(); popped.requestFocus(); } });
        JButton back = Ui.primaryButton(I18n.t("Re-attach"), I18n.t("Put the notes back here"));
        back.addActionListener(e -> dockBack());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
        buttons.setOpaque(false);
        buttons.add(front);
        buttons.add(back);
        JPanel column = Ui.vbox(said, Box.createVerticalStrut(10), buttons);
        said.setAlignmentX(CENTER_ALIGNMENT);
        buttons.setAlignmentX(CENTER_ALIGNMENT);
        p.add(column);
        return p;
    }

    // ---- marks ----

    private static JComponent rule() {
        JSeparator s = new JSeparator(SwingConstants.VERTICAL);
        s.setForeground(Theme.BORDER);
        s.setPreferredSize(new Dimension(5, Ui.tall(18)));
        return s;
    }

    /** A row that goes on to a second row, and more, when its container is too narrow for it, rather than cutting the end off. */
    static final class WrapFlow extends FlowLayout {
        WrapFlow() { super(FlowLayout.LEFT, 1, 2); }

        @Override public Dimension preferredLayoutSize(Container target) { return size(target, true); }
        @Override public Dimension minimumLayoutSize(Container target) { Dimension d = size(target, false); d.width -= getHgap() + 1; return d; }

        private Dimension size(Container target, boolean preferred) {
            synchronized (target.getTreeLock()) {
                int width = target.getSize().width;
                Container c = target;
                while (width == 0 && c.getParent() != null) { c = c.getParent(); width = c.getSize().width; }
                if (width == 0) width = Integer.MAX_VALUE;
                Insets in = target.getInsets();
                int room = width - in.left - in.right - getHgap() * 2;
                int w = 0, h = 0, rowW = 0, rowH = 0;
                for (Component k : target.getComponents()) {
                    if (!k.isVisible()) continue;
                    Dimension d = preferred ? k.getPreferredSize() : k.getMinimumSize();
                    if (rowW + d.width > room && rowW > 0) { w = Math.max(w, rowW); h += rowH + getVgap(); rowW = 0; rowH = 0; }
                    rowW += d.width + getHgap();
                    rowH = Math.max(rowH, d.height);
                }
                w = Math.max(w, rowW);
                h += rowH;
                return new Dimension(w + in.left + in.right + getHgap() * 2, h + in.top + in.bottom + getVgap() * 2);
            }
        }
    }

    /** A letter drawn as the toolbar's B, I, S and T are. */
    private static Icon letter(String text, boolean boldLetter, boolean italicLetter, boolean struck, Color colour) {
        int size = 16 + Ui.fontGrowth();
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                Theme.textSmoothing(g2);
                g2.setColor(colour);
                g2.setFont(Ui.PLAIN.deriveFont((boldLetter ? Font.BOLD : 0) | (italicLetter ? Font.ITALIC : 0), Ui.PLAIN.getSize() + 1f));
                FontMetrics fm = g2.getFontMetrics();
                float tx = x + (size - fm.stringWidth(text)) / 2f, ty = y + (size + fm.getAscent() - fm.getDescent()) / 2f;
                g2.drawString(text, tx, ty);
                if (struck) g2.drawLine(x + 3, y + size / 2, x + size - 3, y + size / 2);
                g2.dispose();
            }
        };
    }

    private static Icon listMark(boolean numbered, Color colour) {
        int size = 16 + Ui.fontGrowth();
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(colour);
                for (int row = 0; row < 3; row++) {
                    int cy = y + 4 + row * 4;
                    if (numbered) g2.fillRect(x + 2, cy - 1, 2, 3); else g2.fillRect(x + 2, cy - 1, 2, 2);
                    g2.fillRect(x + 6, cy - 1, size - 9, 1);
                }
                g2.dispose();
            }
        };
    }

    private static Icon linkMark(Color colour) {
        int size = 16 + Ui.fontGrowth();
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(colour);
                g2.setStroke(new BasicStroke(1.3f));
                g2.rotate(-Math.PI / 4, x + size / 2.0, y + size / 2.0);
                g2.drawRoundRect(x + 1, y + size / 2 - 3, size / 2 + 1, 6, 6, 6);
                g2.drawRoundRect(x + size / 2 - 2, y + size / 2 - 3, size / 2 + 1, 6, 6, 6);
                g2.dispose();
            }
        };
    }

    /** Open in new window (a box with an arrow leaving it), or Dock back (a box with a tick). */
    private static Icon popMark(boolean docked, Color colour) {
        int size = 16 + Ui.fontGrowth();
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(colour);
                g2.setStroke(new BasicStroke(1.3f));
                int s = size - 4;
                if (docked) {
                    g2.drawRect(x + 2, y + 2, s, s);
                    g2.drawPolyline(new int[]{ x + 5, x + 7, x + 11 }, new int[]{ y + 8, y + 10, y + 5 }, 3);
                } else {
                    g2.drawPolyline(new int[]{ x + 8, x + 2, x + 2, x + 2 + s, x + 2 + s }, new int[]{ y + 2, y + 2, y + 2 + s, y + 2 + s, y + 8 }, 5);
                    g2.drawLine(x + 7, y + 9, x + 2 + s, y + 2);
                    g2.drawPolyline(new int[]{ x + 9, x + 2 + s, x + 2 + s }, new int[]{ y + 2, y + 2, y + 7 }, 3);
                }
                g2.dispose();
            }
        };
    }

    // ---- drawing list marks ----

    /** Paragraphs that draw a list's mark in their indent. */
    private static final class Kit extends StyledEditorKit {
        @Override public ViewFactory getViewFactory() {
            ViewFactory base = super.getViewFactory();
            return e -> AbstractDocument.ParagraphElementName.equals(e.getName()) ? new MarkedParagraph(e) : base.create(e);
        }
    }

    private static final class MarkedParagraph extends ParagraphView {
        MarkedParagraph(Element e) { super(e); }

        @Override public void paint(Graphics g, Shape a) {
            super.paint(g, a);
            int block = blockOf(getElement());
            if ((block != BULLET && block != NUMBER) || getViewCount() == 0) return;
            Rectangle r = a.getBounds();
            Shape firstRow = getChildAllocation(0, a);
            Rectangle row = firstRow == null ? r : firstRow.getBounds();
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.textSmoothing(g2);
            g2.setColor(Theme.TEXT);
            g2.setFont(Ui.PLAIN);
            FontMetrics fm = g2.getFontMetrics();
            int baseline = row.y + (row.height + fm.getAscent() - fm.getDescent()) / 2;
            int textX = r.x + (int) getLeftInset();
            if (block == BULLET) {
                int s = Math.max(4, fm.getAscent() / 3);
                g2.fillRect(textX - 12, baseline - fm.getAscent() / 2 - s / 2 + 1, s, s);
            } else {
                String n = numberOf(getElement()) + ".";
                g2.drawString(n, textX - 6 - fm.stringWidth(n), baseline);
            }
            g2.dispose();
        }

        private static int numberOf(Element paragraph) {
            Element root = paragraph.getParentElement();
            int i = root.getElementIndex(paragraph.getStartOffset()), n = 1;
            while (i > 0 && blockOf(root.getElement(i - 1)) == NUMBER) { i--; n++; }
            return n;
        }
    }
}
