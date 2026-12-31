package osertsuite.script.api;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;

/**
 * What a scan check is given to send requests with. It reaches one server only, the one the check was run
 * for, and sends at most {@link #MAX_REQUESTS} requests for each message, so a check cannot be used to
 * scan other sites or to flood the one it is testing. Outside a scan (the live audit and a run on the
 * history) it sends nothing: those only look at traffic that has already happened. The limits keep an honest check
 * from doing harm by mistake; a script is Java, and they are not a sandbox.
 */
public final class Http {

    /** The most requests a check may send while it works on one message. */
    public static final int MAX_REQUESTS = 20;

    /** Sends one request to a server and gives its response, or null when there is none: the server did not answer, or the scan is no longer running. */
    @FunctionalInterface
    public interface Sender {
        HttpMessage send(HttpService target, HttpMessage request) throws IOException;
    }

    private final HttpService target;
    private final Sender sender;
    private final String refusal;
    private final AtomicInteger sent = new AtomicInteger();
    private volatile boolean closed;

    private Http(HttpService target, Sender sender, String refusal) {
        this.target = target;
        this.sender = sender;
        this.refusal = refusal;
    }

    /** Sends to {@code target} through {@code sender}. */
    public static Http to(HttpService target, Sender sender) { return new Http(target, sender, null); }

    /** Whether {@link #send} can send here: false on live traffic and the history, where a check should simply not try. */
    public boolean available() { return refusal == null; }

    /** Ends the Http: it is closed when the check's run is over, so a thread the check left behind sends nothing. */
    public void close() { closed = true; }

    /** Sends nothing: every call fails with {@code reason}. */
    public static Http unavailable(String reason) { return new Http(null, null, reason); }

    /**
     * Send a request to the server of the message being checked and give what came back. The response is
     * missing ({@link HttpRequestResponse#hasResponse()} is false) when the server did not answer in time
     * the connection failed or the scan is paused or has ended, which a check can simply treat as "nothing found".
     *
     * @throws IllegalStateException    outside a scan, or when the limit for this message is used up
     * @throws IllegalArgumentException for a request aimed at another server
     * @throws CancellationException    when the check was told to stop
     */
    public HttpRequestResponse send(HttpRequest request) {
        if (refusal != null) throw new IllegalStateException(refusal);
        if (closed) throw new IllegalStateException("the check has ended: nothing can be sent for it");
        if (request == null) throw new IllegalArgumentException("there is no request to send");
        HttpService to = request.service();
        if (to != null && !to.equals(target)) {
            throw new IllegalArgumentException("a check may only send to " + target + ", the server it was run for, not to " + to);
        }
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("the check was stopped");
        if (sent.incrementAndGet() > MAX_REQUESTS) {
            throw new IllegalStateException("a check may send at most " + MAX_REQUESTS + " requests for one message");
        }
        try {
            HttpMessage response = sender.send(target, request.message());
            return new HttpRequestResponse(request, response == null ? null : HttpResponse.of(response));
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("the check was stopped");
            return new HttpRequestResponse(request, null);
        }
    }
}
