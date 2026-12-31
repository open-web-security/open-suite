package osertsuite.script.api;

import java.nio.charset.StandardCharsets;

/**
 * One WebSocket message as a script sees it: which way it went, what it
 * carried and where. It never changes; the payload is a copy.
 */
public final class WebSocketMessage {

    /** Which way a message travelled. */
    public enum Direction { CLIENT_TO_SERVER, SERVER_TO_CLIENT }

    private final osertsuite.core.WebSocketMessage m;

    private WebSocketMessage(osertsuite.core.WebSocketMessage m) { this.m = m; }

    /** The script's view of a recorded message. */
    public static WebSocketMessage of(osertsuite.core.WebSocketMessage m) { return new WebSocketMessage(m); }

    public Direction direction() {
        return m.direction == osertsuite.core.WebSocketMessage.Direction.C2S
                ? Direction.CLIENT_TO_SERVER : Direction.SERVER_TO_CLIENT;
    }

    /** True for a text message, false for a binary one or a control frame. */
    public boolean isText() { return m.op == osertsuite.core.WebSocketMessage.Op.TEXT; }

    /** The payload's bytes (a copy). */
    public byte[] payloadBytes() { return m.payload().clone(); }

    /** The payload read as UTF-8 text, whatever kind of message it is. */
    public String payload() { return new String(m.payload(), StandardCharsets.UTF_8); }

    /** The payload's length in bytes. */
    public int length() { return m.length(); }

    /** The URL of the WebSocket the message went over. */
    public String url() { return m.url(); }

    /** The number that ties the messages of one WebSocket together. */
    public int webSocketId() { return m.connectionId; }

    public boolean tls() { return m.tls(); }

    public int listenerPort() { return m.listenerPort(); }

    /** True when the message was changed on its way through the proxy. */
    public boolean edited() { return m.edited; }

    /** The user's notes on the message, or an empty string. */
    public String notes() { return m.notes(); }

    /** When the message was seen, in milliseconds since 1970. */
    public long time() { return m.time; }
}
