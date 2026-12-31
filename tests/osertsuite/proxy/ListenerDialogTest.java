package osertsuite.proxy;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

/** The listener dialog's HTTP/2 choice: shown as the listener has it, usable, and read back as the user left it. */
public final class ListenerDialogTest {

    public void run() {
        Harness.suite("listener dialog");

        Harness.test("Support HTTP/2 is a working box that shows the listener's choice and gives back the one the user makes", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            for (boolean before : new boolean[]{true, false}) {
                ProxyListener listener = new ProxyListener(8080);
                listener.http2 = before;
                try {
                    ListenerDialog.Form[] form = new ListenerDialog.Form[1];
                    SwingUtilities.invokeAndWait(() -> form[0] = ListenerDialog.form(null, listener, "Edit proxy listener"));
                    JCheckBox box = null;
                    for (JCheckBox c : all(form[0].tabs, JCheckBox.class)) if ("Support HTTP/2".equals(c.getText())) box = c;
                    Expect.notNull(box, "the box is in the dialog");
                    JCheckBox http2 = box;
                    Expect.isTrue(http2.isEnabled(), "usable, no longer greyed out");
                    Expect.equal(http2.isSelected(), before, "shows the listener's setting");
                    ProxyListener[] read = new ProxyListener[1];
                    SwingUtilities.invokeAndWait(() -> { http2.doClick(); read[0] = form[0].read(); });
                    Expect.notNull(read[0], "read back, starting from " + before);
                    Expect.equal(read[0].http2, !before, "the changed choice is kept");
                    Expect.equal(read[0].port, 8080, "and the rest is as it was");
                    Expect.equal(listener.http2, before, "the listener it was opened on is left as it was, as for every other setting");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });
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
