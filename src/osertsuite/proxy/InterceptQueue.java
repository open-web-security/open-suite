package osertsuite.proxy;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Holds messages for the user and blocks each connection thread until its
 * message is forwarded or dropped. Every held message,
 * HTTP and WebSocket alike, is listed at once, and the user may act on any of
 * them in any order.
 */
public class InterceptQueue {

    public enum Action { FORWARD, DROP }

    public static class Pending {
        public final HttpService service;
        public final HttpMessage message;
        public final boolean isRequest;
        public final HttpMessage relatedRequest;
        /** A WebSocket message held on its way, or null for an HTTP request or response. */
        public final osertsuite.core.WebSocketMessage frame;
        /** The address of the WebSocket the message travels on, with its query. */
        public final String webSocketUrl;
        /** When the message was held, for the queue's Time column. */
        public final long heldAt = System.currentTimeMillis();
        private final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        private volatile Action action = Action.FORWARD;
        private volatile byte[] edited;
        private volatile HttpService target;
        private volatile boolean holdResponse;
        /** Notes and a highlight given while the message is held, put on its history row when it is logged. */
        private volatile String notes = "", highlight = "";
        public String notes() { return notes; }
        public void setNotes(String s) { notes = s == null ? "" : s; }
        public String highlight() { return highlight; }
        public void setHighlight(String s) { highlight = s == null ? "" : s; }

        public Pending(HttpService service, HttpMessage message, boolean isRequest, HttpMessage relatedRequest) {
            this.service = service; this.message = message;
            this.isRequest = isRequest; this.relatedRequest = relatedRequest;
            this.frame = null; this.webSocketUrl = null;
        }

        /** A WebSocket message, held in the same queue as HTTP. */
        public Pending(HttpService service, osertsuite.core.WebSocketMessage frame, String webSocketUrl) {
            this.service = service;
            this.message = new HttpMessage(frame.payload());
            this.isRequest = frame.direction == osertsuite.core.WebSocketMessage.Direction.C2S;
            this.relatedRequest = null;
            this.frame = frame;
            this.webSocketUrl = webSocketUrl;
        }

        public void resolve(Action a, byte[] editedBytes) {
            this.action = a;
            this.edited = editedBytes;
            latch.countDown();
        }

        public Action await() {
            try { latch.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return action;
        }

        /**
         * Send this held request to {@code t} instead of the server it was asked for; null puts it back. The Host header is
         * not touched: only where the connection goes changes. Takes effect when the request is forwarded.
         *
         * @throws IllegalStateException unless this is a held HTTP request, or when it was already forwarded or dropped
         */
        public void retarget(HttpService t) {
            requireRequest("be sent to another target");
            requireHeld();
            this.target = t;
        }

        /** Where the request is sent instead, or null for the server it was asked for. */
        public HttpService target() { return target; }

        /**
         * Hold the answer to this request when it arrives, whatever the response interception rules say. Takes effect when
         * the request is forwarded, and only if interception is still switched on when the answer comes.
         *
         * @throws IllegalStateException unless this is a held HTTP request, or when it was already forwarded or dropped
         */
        public void holdResponse(boolean hold) {
            requireRequest("have its response held");
            requireHeld();
            this.holdResponse = hold;
        }

        public boolean holdsResponse() { return holdResponse; }

        /** A message already forwarded or dropped has gone on its way: a change now would be lost, so it is refused. */
        private void requireHeld() {
            if (latch.getCount() == 0) throw new IllegalStateException("The message was already released");
        }

        private void requireRequest(String what) {
            if (!isRequest || frame != null) throw new IllegalStateException("Only a held HTTP request can " + what);
        }

        public byte[] editedBytes() { return edited; }
        public boolean wasEdited()  { return edited != null && !java.util.Arrays.equals(edited, message.raw()); }
    }

    /** Told, on any thread, of the messages now held, oldest first. */
    public interface Presenter { void heldChanged(List<Pending> held); }

    private final List<Pending> held = new ArrayList<>();
    private volatile Presenter presenter;

    public void setPresenter(Presenter p) { this.presenter = p; }

    /** Called on a connection thread. Blocks until the user decides. */
    public Action submit(Pending p) {
        Presenter pr = presenter;
        if (pr == null) return Action.FORWARD;
        synchronized (this) { held.add(p); }
        tell();
        return p.await();
    }

    private void tell() {
        Presenter pr = presenter;
        if (pr != null) pr.heldChanged(held());
    }

    /** Called by the UI once the user has acted on {@code p}. */
    public void completed(Pending p) {
        boolean removed;
        synchronized (this) { removed = held.remove(p); }
        if (removed) tell();
    }

    /** The messages held now, oldest first. */
    public synchronized List<Pending> held() { return List.copyOf(held); }

    /** The oldest message held, or null. */
    public synchronized Pending current() { return held.isEmpty() ? null : held.get(0); }

    /** Forward everything, used when interception is switched off and by "Forward all". */
    public void releaseAll() { resolveAll(Action.FORWARD); }

    /** Forward or drop every message held. */
    public void resolveAll(Action a) {
        List<Pending> all;
        synchronized (this) { all = List.copyOf(held); held.clear(); }
        for (Pending p : all) p.resolve(a, null);
        if (!all.isEmpty()) tell();
    }

    public boolean awaitIdle(long millis) {
        long end = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < end) {
            synchronized (this) { if (held.isEmpty()) return true; }
            try { TimeUnit.MILLISECONDS.sleep(20); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return false;
    }
}
