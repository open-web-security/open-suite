package osertsuite.ui;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.SwingUtilities;
import java.util.List;

/**
 * The Inspector beside a WebSocket message: no
 * request or response sections, only a card asking for a selection, and the
 * Selection section once there is one.
 */
public final class WebSocketInspectorTest {

    public void run() {
        Harness.suite("WebSocket Inspector");

        Harness.test("an editor that shows requests and responses in turn has Render only for a response", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> { try {
                    MessageEditor ed = new MessageEditor(new SuiteContext(), MessageEditor.REQUEST | MessageEditor.RESPONSE, true);
                    java.lang.reflect.Field f = MessageEditor.class.getDeclaredField("views");
                    f.setAccessible(true);
                    javax.swing.JTabbedPane views = (javax.swing.JTabbedPane) f.get(ed);
                    ed.setMessage(new HttpService("example.test", 80, false), new HttpMessage("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes()));
                    Expect.equal(views.indexOfTab("Render"), -1, "a request: no Render");
                    ed.setMessage(new HttpService("example.test", 80, false), new HttpMessage("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nhi".getBytes()));
                    Expect.isTrue(views.indexOfTab("Render") >= 0, "a response: Render");
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); } });
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a WebSocket message shows a selection card, never HTTP sections, and Selection once chosen", () -> {
            try {
                List<?>[] seen = new List<?>[3];
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    MessageEditor ws = new MessageEditor(ctx, MessageEditor.REQUEST | MessageEditor.RESPONSE, true);
                    ws.setHeaderless();
                    // A payload that reads like HTTP must still not be taken for it.
                    ws.setMessage(new HttpService("example.test", 443, true),
                            new HttpMessage("GET /x?a=1 HTTP/1.1\r\nHost: example.test\r\nCookie: c=1\r\n\r\n".getBytes()));
                    seen[0] = ws.inspectorShows();
                    MessageEditor http = new MessageEditor(ctx, MessageEditor.REQUEST, true);
                    http.setMessage(new HttpService("example.test", 443, true),
                            new HttpMessage("GET /x?a=1 HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes()));
                    seen[1] = http.inspectorShows();
                });
                Expect.equal(seen[0], List.of("emptyWebSocket"), "the WebSocket card");
                Expect.isTrue(seen[1].contains("Request attributes"), "an HTTP request still has its sections: " + seen[1]);
                Expect.isTrue(seen[1].contains("Request cookies") && seen[1].contains("Request body parameters"),
                        "an editable request on its own lists its empty sections too, as rows can be added: " + seen[1]);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    
        Harness.test("Selection: Cancel and Apply changes only where the message can be edited", () -> {
            try {
                boolean[] shown = new boolean[2];
                for (int k = 0; k < 2; k++) {
                    boolean editable = k == 1;
                    MessageEditor[] ed = new MessageEditor[1];
                    SwingUtilities.invokeAndWait(() -> {
                        ed[0] = new MessageEditor(new SuiteContext(), editable ? MessageEditor.REQUEST : MessageEditor.RESPONSE, editable);
                        ed[0].setMessage(new HttpService("example.test", 443, true), new HttpMessage((editable
                                ? "GET /?q=aGVsbG8= HTTP/1.1\r\nHost: example.test\r\n\r\n"
                                : "HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\naGVsbG8=").getBytes()));
                        for (javax.swing.text.JTextComponent t : all(ed[0], javax.swing.text.JTextComponent.class)) {
                            String text = t.getText();
                            int at = text.indexOf("aGVsbG8=");
                            if (at >= 0 && !(t instanceof javax.swing.JTextField)) { t.requestFocusInWindow(); t.select(at, at + 8); }
                        }
                    });
                    SwingUtilities.invokeAndWait(() -> { });
                    int kk = k;
                    SwingUtilities.invokeAndWait(() -> {
                        Expect.isTrue(ed[0].inspectorShows().contains("Selection"), "a selection is inspected: " + ed[0].inspectorShows());
                        shown[kk] = ed[0].selectionButtonsShown();
                    });
                }
                Expect.isFalse(shown[0], "no Apply changes on a response that cannot be edited");
                Expect.isTrue(shown[1], "Apply changes on a request that can be edited");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
}

    /** Visible with every parent up to {@code top}, whether or not a window shows it. */
    private static boolean showingIn(java.awt.Component c, java.awt.Component top) {
        for (java.awt.Component p = c; p != null; p = p.getParent()) { if (!p.isVisible()) return false; if (p == top) return true; }
        return true;
    }

    private static <T> java.util.List<T> all(java.awt.Container c, Class<T> type) {
        java.util.List<T> out = new java.util.ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof java.awt.Container kc) out.addAll(all(kc, type));
        }
        return out;
    }
}
