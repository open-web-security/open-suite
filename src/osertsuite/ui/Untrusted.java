package osertsuite.ui;

import javax.swing.*;
import javax.swing.plaf.ComponentUI;
import javax.swing.text.AttributeSet;
import javax.swing.text.Document;
import javax.swing.text.Element;
import javax.swing.text.StyleConstants;
import javax.swing.text.View;
import javax.swing.text.ViewFactory;
import javax.swing.text.html.CSS;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLDocument;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import java.awt.*;
import java.util.Enumeration;

/**
 * Text and pages that come from somewhere else: a website's title, a host
 * name, a response body.
 *
 * Swing draws any label whose text begins with {@code <html>} as a page, and a
 * page fetches the pictures it names. So a site could put such text where the
 * application shows it (a page title in the History table, for one) and have
 * the tester's machine call an address of the site's choosing; on Windows a
 * file address on another machine sends the user's login hash with it.
 *
 * Two things stop that. Labels show their text as written unless they were
 * made with markup of the application's own, and the cells of every table,
 * list and tree always do. And the page a response is rendered in loads
 * nothing: no picture, style sheet, frame or object, from any address.
 */
public final class Untrusted {
    private Untrusted() {}

    private static final String HTML_OFF = "html.disable";

    /** Put the label rule in force. Called once, by the theme. */
    static void install(UIDefaults d) {
        d.put("LabelUI", Labels.class.getName());
        d.put(Labels.class.getName(), Labels.class);
    }

    /**
     * Text as a tool tip, a menu row or a button may show it: a tip is drawn
     * as a page when it begins with the markup's opening, so that opening is
     * set back by a space and the text shows as written.
     */
    public static String text(String s) {
        return s != null && javax.swing.plaf.basic.BasicHTML.isHTMLString(s) ? " " + s : s;
    }

    /** Let a component draw markup of the application's own that it is given after it is made. */
    public static <C extends JComponent> C markup(C c) {
        c.putClientProperty(HTML_OFF, Boolean.FALSE);
        return c;
    }

    /** Have a component show its text as written, whatever it begins with. */
    public static <C extends JComponent> C plain(C c) {
        c.putClientProperty(HTML_OFF, Boolean.TRUE);
        return c;
    }

    /**
     * The rule for labels. A cell of a table, list or tree shows what the
     * data says, so it is never drawn as a page. Any other label is, only when
     * it was made with markup: a label made with plain words and given text
     * later shows that text as written.
     */
    public static final class Labels extends javax.swing.plaf.metal.MetalLabelUI {
        private static final Labels SHARED = new Labels();
        public static ComponentUI createUI(JComponent c) { return SHARED; }

        @Override public void installUI(JComponent c) {
            if (c.getClientProperty(HTML_OFF) == null) {
                boolean cell = c instanceof javax.swing.table.TableCellRenderer || c instanceof ListCellRenderer
                        || c instanceof javax.swing.tree.TreeCellRenderer;
                String made = c instanceof JLabel l ? l.getText() : null;
                boolean ours = !cell && made != null && javax.swing.plaf.basic.BasicHTML.isHTMLString(made);
                c.putClientProperty(HTML_OFF, ours ? Boolean.FALSE : Boolean.TRUE);
            }
            super.installUI(c);
        }
    }

    // ---------------------------------------------------------------- pages

    /**
     * The kit for a page that is not the application's own. It lays the page
     * out and loads nothing for it: pictures, frames, embedded objects and
     * picture buttons are left out, style sheets are not fetched, background
     * and list pictures are ignored, and a form is not sent.
     */
    public static HTMLEditorKit kit() { return new Kit(); }

    /** The same rule as a view factory, for a kit that changes views of its own. */
    public static ViewFactory views() { return VIEWS; }

    /** A document for {@link #kit()}: its styles never fetch anything. */
    public static HTMLDocument document(HTMLEditorKit kit) {
        StyleSheet sheet = new Sheet();
        sheet.addStyleSheet(kit.getStyleSheet());
        HTMLDocument doc = new HTMLDocument(sheet);
        doc.setParser(new javax.swing.text.html.parser.ParserDelegator());
        doc.setAsynchronousLoadPriority(-1);
        doc.setTokenThreshold(100);
        // A page that states its character set in a meta tag stops the reader with an error
        // unless told otherwise, and the view stays blank; the text is already decoded here.
        doc.putProperty("IgnoreCharsetDirective", Boolean.TRUE);
        return doc;
    }

    private static final class Kit extends HTMLEditorKit {
        Kit() {
            setStyleSheet(Theme.htmlKit().getStyleSheet());
            setAutoFormSubmission(false);
        }
        @Override public ViewFactory getViewFactory() { return VIEWS; }
        @Override public Document createDefaultDocument() { return document(this); }
    }

    private static final ViewFactory VIEWS = new HTMLEditorKit.HTMLFactory() {
        @Override public View create(Element e) {
            Object tag = e.getAttributes().getAttribute(StyleConstants.NameAttribute);
            if (tag == HTML.Tag.IMG || tag == HTML.Tag.FRAME || tag == HTML.Tag.FRAMESET || tag == HTML.Tag.OBJECT
                    || tag == HTML.Tag.APPLET) return new Nothing(e);
            if (tag == HTML.Tag.INPUT) {
                Object type = e.getAttributes().getAttribute(HTML.Attribute.TYPE);
                if (type != null && "image".equalsIgnoreCase(type.toString())) return new Nothing(e);
            }
            return super.create(e);
        }
    };

    /** The place of something that is not loaded: no size, nothing drawn. */
    private static final class Nothing extends View {
        Nothing(Element e) { super(e); }
        @Override public float getPreferredSpan(int axis) { return 0; }
        @Override public void paint(Graphics g, Shape allocation) { }
        @Override public Shape modelToView(int pos, Shape a, javax.swing.text.Position.Bias b) {
            Rectangle r = a.getBounds();
            return new Rectangle(r.x, r.y, 0, r.height);
        }
        @Override public int viewToModel(float x, float y, Shape a, javax.swing.text.Position.Bias[] bias) {
            bias[0] = javax.swing.text.Position.Bias.Forward;
            return getStartOffset();
        }
    }

    /** Styles that name no picture and import no sheet. */
    private static final class Sheet extends StyleSheet {
        @Override public void importStyleSheet(java.net.URL url) { }
        @Override public BoxPainter getBoxPainter(AttributeSet a) { return super.getBoxPainter(new Without(a)); }
        @Override public ListPainter getListPainter(AttributeSet a) { return super.getListPainter(new Without(a)); }
    }

    /** A set of attributes with its background and list pictures taken out. */
    private static final class Without implements AttributeSet {
        private final AttributeSet in;
        Without(AttributeSet in) { this.in = in; }
        private static boolean picture(Object key) {
            return key == CSS.Attribute.BACKGROUND_IMAGE || key == CSS.Attribute.LIST_STYLE_IMAGE
                    || key == CSS.Attribute.BACKGROUND || key == CSS.Attribute.LIST_STYLE;
        }
        @Override public Object getAttribute(Object key) { return picture(key) ? null : in.getAttribute(key); }
        @Override public boolean isDefined(Object key) { return !picture(key) && in.isDefined(key); }
        @Override public int getAttributeCount() { return in.getAttributeCount(); }
        @Override public boolean isEqual(AttributeSet other) { return in.isEqual(other); }
        @Override public AttributeSet copyAttributes() { return this; }
        @Override public Enumeration<?> getAttributeNames() { return in.getAttributeNames(); }
        @Override public boolean containsAttribute(Object name, Object value) { return !picture(name) && in.containsAttribute(name, value); }
        @Override public boolean containsAttributes(AttributeSet attributes) { return in.containsAttributes(attributes); }
        @Override public AttributeSet getResolveParent() {
            AttributeSet parent = in.getResolveParent();
            return parent == null ? null : new Without(parent);
        }
    }
}
