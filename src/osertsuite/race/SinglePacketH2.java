package osertsuite.race;

import osertsuite.core.Debug;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpMode;
import osertsuite.core.HttpService;
import osertsuite.race.h2.H2Race;

import java.io.IOException;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Sends a group of HTTP/2 requests on one connection, holding back the last DATA frame of each
 * until all are ready, then writing every last frame in one write and flush. A group that cannot
 * be sent this way before anything goes out is left to the runner's per-request strategy, and
 * {@link #refusal()} says why so the tabs do not claim a single packet they did not get.
 */
public final class SinglePacketH2 implements BatchSender {

    /** How long the server has to open every stream before the final frames are released: 100 ms. */
    static final int SETTLE_MILLIS = 100;

    private volatile Socket socket;
    private volatile boolean cancelled;
    private volatile String refusal = "";

    @Override public String refusal() { return refusal; }

    @Override public void cancel() {
        cancelled = true;
        Socket s = socket;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    @Override public Round send(int number, List<RaceRequest> requests, long answerMillis) {
        refusal = "";
        if (requests.isEmpty()) return null;
        if (cancelled) return failed(number, requests, "cancelled");
        HttpService service = requests.get(0).service();
        for (RaceRequest rq : requests) {
            String why = cannotSend(rq, service);
            if (why != null) { refusal = why; return null; }
        }

        HttpMessage[] starts = new HttpMessage[requests.size()];
        try {
            for (RaceRequest rq : requests) {
                if (rq.options().gate != null) rq.options().gate.await();
                String refused = HttpClient.refusedReason(service, rq.request());
                if (refused != null) { refusal = refused; return null; }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            refusal = "cancelled before the group was sent";
            return null;
        }

        List<HttpMessage> raw = new ArrayList<>(requests.size());
        for (RaceRequest rq : requests) raw.add(rq.request());

        Socket s;
        try {
            String[] alpn = null;
            for (RaceRequest rq : requests) {
                if (rq.options().mode == HttpMode.HTTP_2) { alpn = new String[]{"h2"}; break; }
            }
            HttpClient.Options first = requests.get(0).options();
            s = HttpClient.openSocket(service, first.connectTimeoutMs, first.readTimeoutMs, alpn);
            s.setTcpNoDelay(true);
            socket = s;
            if (service.secure() && alpn != null) {
                String got = ((javax.net.ssl.SSLSocket) s).getApplicationProtocol();
                if (!"h2".equals(got)) {
                    refusal = "the server did not negotiate HTTP/2";
                    close(s);
                    socket = null;
                    return null;
                }
            }
        } catch (Exception e) {
            socket = null;
            refusal = shortReason(e);
            return null;
        }
        if (cancelled) {
            close(s);
            socket = null;
            return failed(number, requests, "cancelled");
        }

        H2Race.Batch batch;
        try {
            batch = H2Race.sendAll(H2Race.wire(s), service, raw,
                    offered -> {
                        for (int i = 0; i < offered.size(); i++) {
                            HttpClient.Options opt = requests.get(i).options();
                            HttpMessage start = offered.get(i).copy();
                            if (opt.session != null) {
                                try { opt.session.beforeSend(opt.sessionTool, service, start); }
                                catch (Exception | StackOverflowError e) {
                                    Debug.error("session rule " + opt.sessionTool
                                            + " beforeSend failed; sending the request without session handling", e);
                                }
                            }
                            start = HttpClient.handledRequest(opt.sessionTool, service, start);
                            starts[i] = start;
                        }
                        return Arrays.asList(starts);
                    },
                    requests.get(0).options().unpackGzip, SETTLE_MILLIS, answerMillis);
        } catch (H2Race.NothingSent e) {
            refusal = shortReason(e);
            close(s);
            socket = null;
            return null;
        } catch (H2Race.Refused e) {
            refusal = e.reason;
            close(s);
            socket = null;
            return null;
        } catch (IOException | RuntimeException e) {
            // The request frames may already be on the wire; sending again would run them twice.
            close(s);
            socket = null;
            return failed(number, requests, cancelled ? "cancelled" : "the HTTP/2 batch failed: " + shortReason(e));
        } finally {
            socket = null;
        }
        close(s);

        for (int i = 0; i < batch.sent.length && i < requests.size(); i++) {
            H2Race.Sent sent = batch.sent[i];
            if (sent.result == null || !sent.result.ok()) continue;
            HttpClient.Options opt = requests.get(i).options();
            sent.result.response = HttpClient.handledResponse(opt.sessionTool, service, starts[i], sent.result.response);
            if (opt.session != null) {
                try {
                    boolean again = opt.session.afterResponse(opt.sessionTool, service, starts[i], sent.result.response);
                    if (again) {
                        String note = "A session rule asked to resend; a parallel send does not retry.";
                        sent.result.note = sent.result.note.isEmpty() ? note : sent.result.note + " " + note;
                    }
                } catch (Exception | StackOverflowError e) {
                    Debug.error("session rule " + opt.sessionTool + " afterResponse failed; not retrying", e);
                }
            }
        }
        return round(number, requests, batch);
    }

    /** Null when this request can go on the group's one connection, else a sentence saying why not. */
    private static String cannotSend(RaceRequest rq, HttpService service) {
        if (!service.equals(rq.service())) return "the tabs do not all target one server";
        HttpMode mode = rq.options().mode;
        if (mode != HttpMode.HTTP_2 && mode != HttpMode.HTTP_2_IGNORE_ALPN) {
            return "not every tab is set to HTTP/2";
        }
        if (rq.options().upstream != null) return "a tab is sent through an override upstream";
        if (HttpClient.rerouted(service)) return "the connection is routed through a proxy or a DNS override";
        String method = rq.request().method();
        if (method.isEmpty() || method.equalsIgnoreCase("CONNECT")) return "a tab has no method a stream can carry";
        if (rq.request().requestTarget().isEmpty()) return "a tab has no path";
        return null;
    }

    private static Round round(int number, List<RaceRequest> requests, H2Race.Batch batch) {
        int n = requests.size();
        Integer[] byEnd = new Integer[n];
        for (int i = 0; i < n; i++) byEnd[i] = i;
        java.util.Arrays.sort(byEnd, (a, b) -> Long.compare(
                batch.sent[a].endedNanos == 0 ? Long.MAX_VALUE : batch.sent[a].endedNanos,
                batch.sent[b].endedNanos == 0 ? Long.MAX_VALUE : batch.sent[b].endedNanos));
        int[] order = new int[n];
        int rank = 0;
        for (int i : byEnd) {
            H2Race.Sent sent = batch.sent[i];
            if (sent.endedNanos != 0 && sent.result != null && sent.result.ok()) order[i] = ++rank;
        }
        List<Outcome> outcomes = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            H2Race.Sent sent = batch.sent[i];
            String error = sent.error != null ? sent.error
                    : sent.result != null && !sent.result.ok() ? sent.result.error : null;
            outcomes.add(new Outcome(number, i, requests.get(i).label(), sent.result, error, order[i], sent.millis));
        }
        return new Round(number, outcomes, false, batch.spreadNanos);
    }

    private static Round failed(int number, List<RaceRequest> requests, String error) {
        List<Outcome> outcomes = new ArrayList<>(requests.size());
        for (int i = 0; i < requests.size(); i++) {
            outcomes.add(new Outcome(number, i, requests.get(i).label(), null, error, 0, 0));
        }
        return new Round(number, outcomes, false, 0);
    }

    private static void close(Socket s) {
        try { s.close(); } catch (IOException ignored) { }
    }

    private static String shortReason(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m;
    }
}
