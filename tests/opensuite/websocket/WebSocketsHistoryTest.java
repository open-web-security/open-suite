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
    }
}
