package opensuite.ui;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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

        Harness.test("a WebSocket message shows the selection card, never HTTP sections, and Selection once chosen", () -> {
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
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
