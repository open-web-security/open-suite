package opensuite.script;

import opensuite.script.api.Utilities;
import opensuite.script.api.WebSocketMessage;

/** A WebSockets history custom column's body: the value to show for one message. */
@FunctionalInterface
public interface WsColumnFn {
    Object column(WebSocketMessage message, Utilities utilities) throws Exception;
}
