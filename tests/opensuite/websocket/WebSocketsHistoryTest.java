package opensuite.websocket;

import opensuite.core.WebSocketMessage;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.nio.charset.StandardCharsets;

/** The WebSockets history filter, as its window sets it. */
public final class WebSocketsHistoryTest {

    private static WebSocketMessage msg(WebSocketMessage.Direction d, String text, int port) {
        return new WebSocketMessage(1, "example.test", d, WebSocketMessage.Op.TEXT, text.getBytes(StandardCharsets.UTF_8), false)
                .from("https://example.test/socket.io/", true, port);
    }

    public void run() {
        Harness.suite("websockets history");

        Harness.test("with nothing set every message shows and the bar says so", () -> {
            WsHistoryFilter f = new WsHistoryFilter();
            Expect.isTrue(f.test(msg(WebSocketMessage.Direction.C2S, "2probe", 8080)), "shown");
            Expect.equal(f.summary(), "Showing all items", "the bar's words");
        });

        Harness.test("outgoing and incoming messages can each be hidden", () -> {
            WsHistoryFilter f = new WsHistoryFilter();
            f.hideOutgoing = true;
            Expect.isFalse(f.test(msg(WebSocketMessage.Direction.C2S, "a", 8080)), "to server hidden");
            Expect.isTrue(f.test(msg(WebSocketMessage.Direction.S2C, "a", 8080)), "to client shown");
            f.hideOutgoing = false; f.hideIncoming = true;
            Expect.isFalse(f.test(msg(WebSocketMessage.Direction.S2C, "a", 8080)), "to client hidden");
        });

        Harness.test("search term, regex, case and negative search", () -> {
            WsHistoryFilter f = new WsHistoryFilter();
            f.searchTerm = "PROBE";
            Expect.isTrue(f.test(msg(WebSocketMessage.Direction.C2S, "2probe", 8080)), "case-insensitive by default");
            f.searchCaseSensitive = true;
            Expect.isFalse(f.test(msg(WebSocketMessage.Direction.C2S, "2probe", 8080)), "case-sensitive misses");
            f.searchCaseSensitive = false; f.searchRegex = true; f.searchTerm = "^\\d+probe$";
            Expect.isTrue(f.test(msg(WebSocketMessage.Direction.C2S, "2probe", 8080)), "regex matches");
            f.searchNegative = true;
            Expect.isFalse(f.test(msg(WebSocketMessage.Direction.C2S, "2probe", 8080)), "negative search hides the match");
        });

        Harness.test("notes, highlight and listener port", () -> {
            WsHistoryFilter f = new WsHistoryFilter();
            WebSocketMessage m = msg(WebSocketMessage.Direction.C2S, "x", 8081);
            f.notesOnly = true;
            Expect.isFalse(f.test(m), "no notes, hidden");
            m.setNotes("look at this");
            Expect.isTrue(f.test(m), "with notes, shown");
            f.notesOnly = false; f.highlightedOnly = true;
            Expect.isFalse(f.test(m), "not highlighted, hidden");
            m.setHighlight("red");
            Expect.isTrue(f.test(m), "highlighted, shown");
            f.highlightedOnly = false; f.port = "8080";
            Expect.isFalse(f.test(m), "another listener's port, hidden");
            f.port = "8081";
            Expect.isTrue(f.test(m), "its own port, shown");
        });

        Harness.test("Send to Repeater from a WebSocket message view opens a WebSocket tab, never an HTTP one", () -> {
            opensuite.core.SuiteContext ctx = new opensuite.core.SuiteContext();
            int[] http = {0}, frames = {0};
            ctx.registerSink("repeater", new opensuite.core.SuiteContext.MessageSink() {
                @Override public void receive(opensuite.core.HttpService s, opensuite.core.HttpMessage q, opensuite.core.HttpMessage r, String c) { http[0]++; }
                @Override public void receiveFrame(WebSocketMessage f, opensuite.proxy.WebSocketConnection conn) { frames[0]++; }
            });
            for (boolean wired : new boolean[]{ false, true }) {
                opensuite.ui.MessageEditor viewer = new opensuite.ui.MessageEditor(ctx,
                        opensuite.ui.MessageEditor.REQUEST | opensuite.ui.MessageEditor.RESPONSE, false);
                viewer.setHeaderless();
                WebSocketMessage m = msg(WebSocketMessage.Direction.C2S, "3probe", 8080);
                if (wired) viewer.setSendToRepeater(() -> ctx.sendFrame("repeater", m, null));
                viewer.setMessage(new opensuite.core.HttpService("example.test", 443, true), new opensuite.core.HttpMessage(m.payload()));
                javax.swing.JMenuItem toRepeater = null;
                for (java.awt.Component c : viewer.buildMenu().getComponents())
                    if (c instanceof javax.swing.JMenuItem mi && mi.getText() != null && mi.getText().equalsIgnoreCase("Send to Repeater")) toRepeater = mi;
                if (!wired) { Expect.isNull(toRepeater, "with no WebSocket send given, the item is not offered"); continue; }
                Expect.notNull(toRepeater, "offered");
                toRepeater.doClick();
            }
            Expect.equal(frames[0], 1, "the message went as a WebSocket message");
            Expect.equal(http[0], 0, "and never as an HTTP request");
        });
    }
}
