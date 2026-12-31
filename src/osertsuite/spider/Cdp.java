package osertsuite.spider;

import osertsuite.core.Json;
import osertsuite.core.JsonValue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * Minimal Chrome DevTools Protocol (CDP) client over a WebSocket.
 *
 * <p>Uses only the JDK-built-in {@link java.net.http.HttpClient} and
 * {@link java.net.http.WebSocket}. JSON is handled by the tiny hand-rolled
 * {@link JsonValue} parser below; no external libraries are used.</p>
 */
public final class Cdp {

    private final HttpClient http;
    private final WebSocket ws;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<Integer, CompletableFuture<JsonValue>> pending = new ConcurrentHashMap<>();
    /** The most of one fragmented text message kept while it arrives. */
    static final int MAX_MESSAGE_CHARS = 8_000_000;

    private final StringBuilder textBuf = new StringBuilder();
    private boolean discarding;   // the message in flight ran past the cap; its remaining fragments are dropped
    private volatile BiConsumer<String, String> eventListener;

    private Cdp(HttpClient http, WebSocket ws) {
        this.http = http;
        this.ws = ws;
    }

    /** Opens a WebSocket to a CDP page target and returns a connected client. */
    public static Cdp connect(String wsUrl) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        Cdp[] holder = new Cdp[1];
        WebSocket.Listener listener = new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket webSocket) {
                webSocket.request(1);
            }

            @Override
            public CompletableFuture<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                Cdp self = holder[0];
                if (self != null) {
                    self.handleText(data, last);
                }
                webSocket.request(1);
                return null;
            }

            @Override
            public void onError(WebSocket webSocket, Throwable error) {
                Cdp self = holder[0];
                if (self != null) {
                    self.failAll(error);
                }
            }

            @Override
            public CompletableFuture<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                Cdp self = holder[0];
                if (self != null) {
                    self.failAll(new IllegalStateException("websocket closed: " + statusCode + " " + reason));
                }
                return null;
            }
        };
        WebSocket socket = http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(URI.create(wsUrl), listener)
                .join();
        Cdp cdp = new Cdp(http, socket);
        holder[0] = cdp;
        return cdp;
    }

    /** Registers an optional listener for CDP events (method name + raw params JSON). */
    public void onEvent(BiConsumer<String, String> methodAndParamsJson) {
        this.eventListener = methodAndParamsJson;
    }

    private synchronized void handleText(CharSequence data, boolean last) {
        if (discarding) {
            if (last) discarding = false;
            return;
        }
        textBuf.append(data);
        if (textBuf.length() > MAX_MESSAGE_CHARS) {
            // Past the cap the message is dropped whole and its remaining
            // fragments discarded with it, instead of the buffer growing
            // to whatever size the peer chooses to send.
            textBuf.setLength(0);
            discarding = !last;
            return;
        }
        if (!last) {
            return;
        }
        String msg = textBuf.toString();
        textBuf.setLength(0);
        dispatch(msg);
    }

    private void dispatch(String msg) {
        JsonValue root;
        try {
            root = JsonValue.parse(msg);
        } catch (RuntimeException ex) {
            return; // ignore unparsable frames
        }
        JsonValue idv = root.get("id");
        if (idv != null && idv.isNumber()) {
            int id = idv.asInt();
            CompletableFuture<JsonValue> fut = pending.remove(id);
            if (fut != null) {
                JsonValue err = root.get("error");
                if (err != null) {
                    fut.completeExceptionally(new RuntimeException("CDP error: " + err.raw()));
                } else {
                    JsonValue result = root.get("result");
                    fut.complete(result != null ? result : JsonValue.parse("{}"));
                }
            }
            return;
        }
        // Event message (no id).
        BiConsumer<String, String> l = eventListener;
        if (l != null) {
            JsonValue m = root.get("method");
            if (m != null && m.isString()) {
                JsonValue params = root.get("params");
                try {
                    l.accept(m.asString(), params != null ? params.raw() : "{}");
                } catch (RuntimeException ignore) {
                    // listener must not break the dispatch loop
                }
            }
        }
    }

    private void failAll(Throwable error) {
        for (Integer id : new ArrayList<>(pending.keySet())) {
            CompletableFuture<JsonValue> fut = pending.remove(id);
            if (fut != null) {
                fut.completeExceptionally(error);
            }
        }
    }

    /**
     * Sends a CDP command and blocks until the matching result arrives.
     *
     * @param method     the CDP method, e.g. "Page.navigate"
     * @param paramsJson  a raw JSON object string (may be {@code "{}"} or {@code null})
     * @return the {@code result} object of the response
     */
    public JsonValue send(String method, String paramsJson) {
        int id = nextId.getAndIncrement();
        String params = (paramsJson == null || paramsJson.isBlank()) ? "{}" : paramsJson.trim();
        String frame = "{\"id\":" + id + ",\"method\":\"" + Json.escape(method)
                + "\",\"params\":" + params + "}";
        CompletableFuture<JsonValue> fut = new CompletableFuture<>();
        pending.put(id, fut);
        try {
            ws.sendText(frame, true).join();
        } catch (RuntimeException ex) {
            pending.remove(id);
            throw new RuntimeException("failed to send CDP command " + method, ex);
        }
        try {
            return fut.get(30, TimeUnit.SECONDS);
        } catch (Exception ex) {
            pending.remove(id);
            throw new RuntimeException("CDP command " + method + " failed/timed out", ex);
        }
    }

    /** Closes the WebSocket and releases resources. */
    public void close() {
        try {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
        } catch (RuntimeException ignore) {
            // ignore
        }
        try {
            ws.abort();
        } catch (RuntimeException ignore) {
            // ignore
        }
        failAll(new IllegalStateException("cdp closed"));
    }
}
