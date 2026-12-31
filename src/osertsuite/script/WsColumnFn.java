package osertsuite.script;

import osertsuite.script.api.Utilities;
import osertsuite.script.api.WebSocketMessage;

/** A WebSockets history custom column's body: the value to show for one message. */
@FunctionalInterface
public interface WsColumnFn {
    Object column(WebSocketMessage message, Utilities utilities) throws Exception;
}
