package opensuite.organizer;

import opensuite.core.Markdown;
import opensuite.ui.Ui;

import javax.swing.JCheckBox;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.util.function.Consumer;

/**
 * The Organizer's notes box. The text is edited as plain text and kept as
 * typed; the Preview box shows the same text as Markdown (see {@link Markdown})
 * in a read-only view that cannot open links or load pictures.
 */
final class NotesPane extends JPanel {

    private static final String EDIT = "edit", PREVIEW = "preview";

    private final JTextArea area = new JTextArea(3, 40);
    private final JEditorPane view = new JEditorPane();
    private final JCheckBox toggle = new JCheckBox("Markdown preview");
    private final CardLayout cards = new CardLayout();
    private final JPanel body = new JPanel(cards);
    private boolean loading;

    /** @param onEdit receives the whole text after each edit the person makes (not after {@link #setText}). */
    NotesPane(Consumer<String> onEdit) {
        super(new BorderLayout());
        area.setFont(Ui.PLAIN);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e)  { edited(onEdit); }
            public void removeUpdate(DocumentEvent e)  { edited(onEdit); }
            public void changedUpdate(DocumentEvent e) { edited(onEdit); }
        });

        view.setEditable(false);
        // No hyperlink listener: a link in a note is shown, never followed. Markdown emits no <img>, so nothing is fetched.
        view.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);

        toggle.setToolTipText("Show the notes as Markdown: headings, lists, **bold**, *italic*, `code`, quotes and links.");
        toggle.addActionListener(e -> setPreview(toggle.isSelected()));

        JPanel head = new JPanel(new BorderLayout());
        head.add(Ui.bold(" Notes"), BorderLayout.WEST);
        head.add(toggle, BorderLayout.EAST);
        body.add(Ui.scroll(area), EDIT);
        body.add(Ui.scroll(view), PREVIEW);
        add(head, BorderLayout.NORTH);
        add(body, BorderLayout.CENTER);
    }

    private void edited(Consumer<String> onEdit) {
        if (!loading) onEdit.accept(area.getText());
    }

    /** Replaces the text, for showing another item's notes; does not count as an edit. */
    void setText(String text) {
        loading = true;
        try { area.setText(text == null ? "" : text); } finally { loading = false; }
        if (previewing()) render();
    }

    String text() { return area.getText(); }

    boolean previewing() { return toggle.isSelected(); }

    void setPreview(boolean on) {
        toggle.setSelected(on);
        if (on) render();
        cards.show(body, on ? PREVIEW : EDIT);
    }

    private static String hex(java.awt.Color c) { return String.format("#%06x", c.getRGB() & 0xFFFFFF); }

    private void render() {
        // Follow the text box's colours so the preview reads on the dark theme too.
        HTMLEditorKit kit = new HTMLEditorKit();
        StyleSheet css = new StyleSheet();   // not the default sheet: that one is shared by every HTML view in the app
        kit.setStyleSheet(css);
        css.addRule("body { font-family: sans-serif; color: " + hex(area.getForeground()) + "; }");
        css.addRule("a { color: " + hex(area.getForeground()) + "; text-decoration: underline; }");
        css.addRule("pre, code { font-family: monospaced; }");
        view.setEditorKit(kit);
        view.setBackground(area.getBackground());
        view.setText("<html><body>" + Markdown.toHtml(area.getText()) + "</body></html>");
        view.setCaretPosition(0);
    }

    // Package-private for the tests.
    JTextArea area() { return area; }
    String renderedHtml() { return view.getText(); }
    boolean previewEditable() { return view.isEditable(); }
    boolean followsLinks() { return view.getHyperlinkListeners().length > 0; }
}
