package opensuite.proxy;

import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/** The listener dialog's HTTP/2 choice: shown as the listener has it, usable, and kept when the dialog is accepted. */
public final class ListenerDialogTest {

    public void run() {
        Harness.suite("listener dialog");

        Harness.test("Support HTTP/2 is a working box that shows the listener's choice and keeps the one the user makes", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            for (boolean before : new boolean[]{true, false}) {
                ProxyListener listener = new ProxyListener(8080);
                listener.http2 = before;
                ProxyListener[] result = new ProxyListener[1];
                Thread shown = new Thread(() -> result[0] = ListenerDialog.show(null, listener, "Edit proxy listener"), "listener-dialog-test");
                shown.setDaemon(true);
                shown.start();
                try {
                    JDialog dialog = awaitDialog("Edit proxy listener");
                    JCheckBox box = null;
                    JButton ok = null;
                    for (JCheckBox c : all(dialog, JCheckBox.class)) if ("Support HTTP/2".equals(c.getText())) box = c;
                    for (JButton b : all(dialog, JButton.class)) if ("OK".equals(b.getText())) ok = b;
                    Expect.notNull(box, "the box is in the dialog");
                    Expect.notNull(ok, "and an OK button");
                    JCheckBox http2 = box;
                    JButton accept = ok;
                    Expect.isTrue(http2.isEnabled(), "usable, no longer greyed out");
                    Expect.equal(http2.isSelected(), before, "shows the listener's setting");
                    SwingUtilities.invokeAndWait(() -> { http2.doClick(); accept.doClick(); });
                    shown.join(10_000);
                    Expect.isFalse(shown.isAlive(), "the dialog closed");
                    Expect.notNull(result[0], "accepted");
                    Expect.equal(result[0].http2, !before, "the changed choice is kept");
                    Expect.equal(listener.http2, before, "the listener it was opened on is left as it was, as for every other setting");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });
    }

    private static JDialog awaitDialog(String title) throws Exception {
        long end = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < end) {
            for (Window w : Window.getWindows()) {
                if (w instanceof JDialog d && d.isShowing() && title.equals(d.getTitle())) return d;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("the dialog never appeared");
    }

    private static <T> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container kc) out.addAll(all(kc, type));
        }
        return out;
    }
}
