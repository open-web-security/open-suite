package osertsuite.intruder;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;

/** A request sent to Intruder arrives with no payload positions; Auto § then marks each parameter. */
public final class PositionsArrivalTest {

    private static AbstractButton button(Component c, String text) {
        if (c instanceof AbstractButton b && text.equals(b.getText())) return b;
        if (c instanceof Container k) for (Component x : k.getComponents()) { AbstractButton b = button(x, text); if (b != null) return b; }
        return null;
    }

    public void run() {
        Harness.suite("intruder: a request's arrival");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a request arrives with no positions and its text as sent; Auto § marks its parameters", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    PositionsPanel p = new PositionsPanel();
                    String raw = "GET /products?cat=9&q=x HTTP/1.1\r\nHost: shop.test\r\nCookie: s=1\r\n\r\n";
                    p.setRequest(new HttpService("shop.test", 80, false), new HttpMessage(raw.getBytes()));
                    Expect.equal(p.positionCount(), 0, "no positions on arrival");
                    Expect.isFalse(p.markedText().contains("§"), "no markers in the text");
                    button(p, "Auto §").doClick(0);
                    Expect.equal(p.positionCount(), 3, "Auto §: cat, q and the cookie");
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("markers already in a request, as an agent may send them, are kept", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    PositionsPanel p = new PositionsPanel();
                    String raw = "GET /products?cat=§9§ HTTP/1.1\r\nHost: shop.test\r\n\r\n";
                    p.setRequest(new HttpService("shop.test", 80, false), new HttpMessage(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                    Expect.equal(p.positionCount(), 1, "the one marked");
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
