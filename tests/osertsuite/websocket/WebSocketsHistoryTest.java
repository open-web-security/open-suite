package osertsuite.websocket;

import osertsuite.core.WebSocketMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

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
            osertsuite.core.SuiteContext ctx = new osertsuite.core.SuiteContext();
            int[] http = {0}, frames = {0};
            ctx.registerSink("repeater", new osertsuite.core.SuiteContext.MessageSink() {
                @Override public void receive(osertsuite.core.HttpService s, osertsuite.core.HttpMessage q, osertsuite.core.HttpMessage r, String c) { http[0]++; }
                @Override public void receiveFrame(WebSocketMessage f, osertsuite.proxy.WebSocketConnection conn) { frames[0]++; }
            });
            for (boolean wired : new boolean[]{ false, true }) {
                osertsuite.ui.MessageEditor viewer = new osertsuite.ui.MessageEditor(ctx,
                        osertsuite.ui.MessageEditor.REQUEST | osertsuite.ui.MessageEditor.RESPONSE, false);
                viewer.setHeaderless();
                WebSocketMessage m = msg(WebSocketMessage.Direction.C2S, "3probe", 8080);
                if (wired) viewer.setSendToRepeater(() -> ctx.sendFrame("repeater", m, null));
                viewer.setMessage(new osertsuite.core.HttpService("example.test", 443, true), new osertsuite.core.HttpMessage(m.payload()));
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

        Harness.test("the filter window offers Settings mode, greys Script mode and Convert to script with their roadmap code, and still applies", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            int[] applied = {0};
            WsHistoryFilter f = new WsHistoryFilter();
            java.util.List<javax.swing.AbstractButton> buttons = new java.util.ArrayList<>();
            javax.swing.JDialog[] w = new javax.swing.JDialog[1];
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    w[0] = new WsFilterDialog(null, f, () -> applied[0]++);
                    java.awt.Container root = w[0].getContentPane();
                    root.setSize(root.getPreferredSize());
                    layoutAll(root);
                    java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(root.getWidth(), root.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
                    java.awt.Graphics2D g = img.createGraphics();
                    root.paint(g);
                    g.dispose();
                    boolean ink = false;
                    for (int y = 0; y < img.getHeight() && !ink; y += 3) for (int x = 0; x < img.getWidth(); x += 3)
                        if (img.getRGB(x, y) != img.getRGB(0, 0)) { ink = true; break; }
                    Expect.isTrue(ink, "it paints");
                    collect(root, buttons);
                });
                javax.swing.AbstractButton settings = find(buttons, "Settings mode"), script = find(buttons, "Script mode"),
                        convert = find(buttons, "Convert to script"), apply = find(buttons, "Apply");
                String code = osertsuite.ui.Unbuilt.PROXY_WS_FILTER_SCRIPT.code();
                Expect.isTrue(settings != null && settings.isSelected() && settings.isEnabled(), "Settings mode chosen");
                Expect.isTrue(script != null && !script.isEnabled() && script.getToolTipText().contains(code), "Script mode greyed, with its code");
                Expect.isTrue(convert != null && !convert.isEnabled() && convert.getToolTipText().contains(code), "Convert to script greyed, with its code");
                f.hideOutgoing = false;
                javax.swing.SwingUtilities.invokeAndWait(() -> { find(buttons, "Hide outgoing messages").doClick(); apply.doClick(); });
                Expect.equal(applied[0], 1, "Apply applies");
                Expect.isTrue(f.hideOutgoing, "with what was ticked");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                if (w[0] != null) w[0].dispose();
            }
        });
    }

    private static void layoutAll(java.awt.Container c) {
        c.doLayout();
        for (java.awt.Component k : c.getComponents()) if (k instanceof java.awt.Container kc) layoutAll(kc);
    }

    private static void collect(java.awt.Container c, java.util.List<javax.swing.AbstractButton> out) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof javax.swing.AbstractButton b) out.add(b);
            if (k instanceof java.awt.Container kc) collect(kc, out);
        }
    }

    private static javax.swing.AbstractButton find(java.util.List<javax.swing.AbstractButton> all, String text) {
        for (javax.swing.AbstractButton b : all) if (text.equals(b.getText())) return b;
        return null;
    }
}
