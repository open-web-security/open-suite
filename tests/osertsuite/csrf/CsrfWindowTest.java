package osertsuite.csrf;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JCheckBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.Container;

/** The CSRF window: the page it makes of the request it was opened with, aimed where its fields say. */
public final class CsrfWindowTest {

    private static String page(CsrfWindow w) {
        return Screen.onEdt(() -> {
            for (JTextArea a : Screen.all(w.getContentPane(), JTextArea.class)) if (a.getText().contains("<html")) return a.getText();
            return "";
        });
    }

    public void run() {
        Harness.suite("csrf window");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("the request it was opened with is made into a page, and the fields change where it is sent", () -> {
            HttpMessage req = new HttpMessage(Bytes.bytes("POST /email HTTP/1.1\r\nHost: shop.test\r\n"
                    + "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: 9\r\n\r\nmail=me%40"));
            CsrfWindow w = Screen.onEdt(() -> new CsrfWindow(new SuiteContext(), new HttpService("shop.test", 8443, true), req));
            try {
                Expect.isTrue(page(w).contains("action=\"https://shop.test:8443/email\""), "opened for the request's own site: " + page(w));
                Expect.isTrue(page(w).contains("name=\"mail\""), "its parameter");
                Container fields = (Container) ((java.awt.BorderLayout) w.getContentPane().getLayout()).getLayoutComponent(java.awt.BorderLayout.NORTH);
                var text = Screen.all(fields, JTextField.class);
                Screen.onEdt(() -> { text.get(0).setText("other.test"); text.get(1).setText("not a port"); return null; });
                Screen.press(fields, "generate");
                Expect.isTrue(page(w).contains("action=\"https://other.test/email\""), "a port that is no number is the scheme's own");
                Screen.onEdt(() -> { Screen.first(fields, JCheckBox.class).setSelected(false); text.get(1).setText("8080"); return null; });
                Screen.press(fields, "generate");
                Expect.isTrue(page(w).contains("action=\"http://other.test:8080/email\""), "without SSL, on that port");
            } finally { Screen.onEdt(() -> { w.dispose(); return null; }); }
        });
    }
}
