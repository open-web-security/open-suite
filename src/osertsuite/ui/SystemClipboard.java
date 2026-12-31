package osertsuite.ui;

import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;

/** The system clipboard, as text: one way to put text on it and one to take text from it. */
public final class SystemClipboard {

    private SystemClipboard() {}

    /** Put {@code text} on the clipboard; nothing is the empty text. Not recorded in the clipboard history; see {@link MessageActions#clip}. */
    public static void copy(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text == null ? "" : text), null);
    }

    /** The text on the clipboard, or null when it holds none or cannot be read at this moment. */
    public static String text() {
        try {
            return Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor) instanceof String s ? s : null;
        } catch (Exception e) {
            return null;
        }
    }
}
