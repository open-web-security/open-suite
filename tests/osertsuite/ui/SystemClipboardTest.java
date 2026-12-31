package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;

/** The system clipboard as the suite uses it: put text on it, take text from it, and no text is not an error. */
public final class SystemClipboardTest {

    /** Something on the clipboard that is a picture and not text. */
    private static final class Picture implements Transferable {
        private final BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        @Override public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[]{DataFlavor.imageFlavor}; }
        @Override public boolean isDataFlavorSupported(DataFlavor f) { return DataFlavor.imageFlavor.equals(f); }
        @Override public Object getTransferData(DataFlavor f) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(f)) throw new UnsupportedFlavorException(f);
            return image;
        }
    }

    public void run() {
        Harness.suite("system clipboard");

        Harness.test("text put on the clipboard is the text taken from it, line breaks and accents kept", () -> {
            String text = "line one\nline two \u00e9\u2713";
            SystemClipboard.copy(text);
            Expect.equal(SystemClipboard.text(), text, "round trip");
        });

        Harness.test("nothing to copy puts the empty text on it", () -> {
            SystemClipboard.copy("first");
            SystemClipboard.copy(null);
            Expect.equal(SystemClipboard.text(), "", "an empty clipboard text");
        });

        Harness.test("a clipboard holding a picture gives no text, and no error", () -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new Picture(), null);
            Expect.isNull(SystemClipboard.text(), "no text");
        });
    }
}
