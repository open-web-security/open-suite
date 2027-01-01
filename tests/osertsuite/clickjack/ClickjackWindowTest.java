package osertsuite.clickjack;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;

/** The Clickjacking window: the page it is opened for, and the proof of concept it makes of it. */
public final class ClickjackWindowTest {

    private static ClickjackWindow window(HttpService svc, String target) {
        HttpMessage req = target == null ? null : new HttpMessage(Bytes.bytes("GET " + target + " HTTP/1.1\r\nHost: shop.test\r\n\r\n"));
        return Screen.onEdt(() -> new ClickjackWindow(new SuiteContext(), svc, req));
    }

    private static String framed(HttpService svc, String target) {
        ClickjackWindow w = window(svc, target);
        try { return page(w).replaceAll("(?s).*<iframe id=\"target\" src=\"([^\"]*)\".*", "$1"); }
        finally { close(w); }
    }

    private static String page(ClickjackWindow w) { return Screen.onEdt(() -> Screen.first(w.getContentPane(), JTextArea.class).getText()); }
    private static void close(ClickjackWindow w) { Screen.onEdt(() -> { w.dispose(); return null; }); }

    public void run() {
        Harness.suite("clickjacking window");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("the page a request asked for is framed, with its query", () -> {
            HttpService site = new HttpService("shop.test", 8443, true);
            Expect.equal(framed(site, "/transfer?to=me&amount=5"), "https://shop.test:8443/transfer?to=me&amp;amount=5", "path and query");
            Expect.equal(framed(site, "/account"), "https://shop.test:8443/account", "no query");
            Expect.equal(framed(site, "https://shop.test:8443/a?b=1"), "https://shop.test:8443/a?b=1", "a request with the whole address in it");
            Expect.equal(framed(site, null), "https://shop.test:8443/", "no request: the site's first page");
            Expect.equal(framed(null, null), "", "opened from the menu, for no site yet");
        });

        Harness.test("moving the overlay changes the page at once, and the bait text when it is generated", () -> {
            ClickjackWindow w = window(new HttpService("shop.test", 80, false), "/");
            try {
                var spinners = Screen.all(w.getContentPane(), JSpinner.class);
                Screen.onEdt(() -> { spinners.get(0).setValue(30); spinners.get(1).setValue(40); spinners.get(2).setValue(-120); return null; });
                Expect.isTrue(page(w).contains("opacity: 0.3;"), "opacity");
                Expect.isTrue(page(w).contains("left: 40px;") && page(w).contains("top: -120px;"), "offsets");
                Screen.onEdt(() -> {
                    for (JTextField f : Screen.all(w.getContentPane(), JTextField.class)) if (f.getText().equals("Click here")) f.setText("Win <b>");
                    return null;
                });
                Screen.press(w.getContentPane(), "generate");
                Expect.isTrue(page(w).contains(">Win &lt;b&gt;</div>"), "the bait");
            } finally { close(w); }
        });
    }
}
