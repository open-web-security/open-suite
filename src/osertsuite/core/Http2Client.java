package osertsuite.core;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Locale;

/**
 * The HTTP/2 send path. Rather than hand-roll HPACK and framing, this delegates
 * to the JDK's own HTTP client, which negotiates HTTP/2 over ALPN and falls back
 * to HTTP/1.1 under {@link HttpMode#AUTO}. Our raw {@link HttpMessage} is
 * translated into a JDK request and the response translated back, so the rest of
 * the suite sees the same model it always has.
 *
 * <p>Known limitation: because HTTP/2 is binary and the JDK manages the header
 * block, this path is not byte-exact the way the HTTP/1.x socket path is, and it
 * does not expose raw HTTP/2 frame editing. Raw HTTP/1.x stays the default.
 */
public final class Http2Client {

    private Http2Client() {}

    static {
        // Let us pass headers the JDK normally reserves; it still manages framing.
        try {
            System.setProperty("jdk.httpclient.allowRestrictedHeaders",
                    "host,content-length,connection,upgrade,transfer-encoding");
        } catch (Exception ignored) {}
    }

    private static volatile java.net.http.HttpClient shared;

    /** Closes a response body that has sent nothing for the read timeout; one thread for every send. */
    private static final java.util.concurrent.ScheduledThreadPoolExecutor READ_TIMER = readTimer();

    private static java.util.concurrent.ScheduledThreadPoolExecutor readTimer() {
        java.util.concurrent.ScheduledThreadPoolExecutor timer = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "http2-read-timeout");
            t.setDaemon(true);
            return t;
        });
        // One timeout is set and cancelled per read; a cancelled one leaves the queue at once
        // rather than when it would have fired, or a large body would leave thousands behind.
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    private static java.net.http.HttpClient client(HttpClient.Options opt, String host) throws Exception {
        // Without connection reuse every send gets a client, and so connections, of its own.
        // So does a host whose TLS is verified or that is shown a client certificate (Settings > Network > TLS).
        if (!opt.h2Reuse || NetworkConfig.special(host)) return build(opt, host);
        if (shared == null) {
            synchronized (Http2Client.class) {
                if (shared == null) {
                    shared = build(opt, null);
                }
            }
        }
        return shared;
    }

    private static java.net.http.HttpClient build(HttpClient.Options opt, String host) throws Exception {
        SSLContext ssl;
        if (host != null) {
            ssl = NetworkConfig.context(host);
        } else {
            ssl = SSLContext.getInstance("TLS");
            ssl.init(null, new TrustManager[]{ new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) {}
                public void checkServerTrusted(X509Certificate[] c, String a) {}
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, new java.security.SecureRandom());
        }
        return java.net.http.HttpClient.newBuilder()
                .version(java.net.http.HttpClient.Version.HTTP_2)
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofMillis(Math.max(1000, opt.connectTimeoutMs)))
                .sslContext(ssl)
                .build();
    }

    public static HttpClient.Result send(HttpService svc, HttpMessage req, HttpClient.Options opt) {
        HttpClient.Result r = new HttpClient.Result();
        long t0 = System.currentTimeMillis();
        try {
            String scheme = svc.secure() ? "https" : "http";
            String authority = svc.defaultPort() ? svc.host() : svc.host() + ":" + svc.port();
            String pq = req.path() + (req.query().isEmpty() ? "" : "?" + req.query());
            if (pq.isEmpty()) pq = "/";
            URI uri = URI.create(scheme + "://" + authority + pq);

            java.net.http.HttpClient.Version ver = opt.mode == HttpMode.HTTP_1
                    ? java.net.http.HttpClient.Version.HTTP_1_1
                    : java.net.http.HttpClient.Version.HTTP_2;

            byte[] body = req.body();
            HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                    .version(ver)
                    .timeout(Duration.ofMillis(Math.max(1000, opt.readTimeoutMs)));
            String method = req.method().isEmpty() ? "GET" : req.method();
            b.method(method, body.length > 0
                    ? HttpRequest.BodyPublishers.ofByteArray(body)
                    : HttpRequest.BodyPublishers.noBody());

            for (String line : req.headerLines()) {
                int c = line.indexOf(':');
                if (c < 0) continue;
                String n = line.substring(0, c).trim();
                String v = line.substring(c + 1).trim();
                String nl = n.toLowerCase(Locale.ROOT);
                // The JDK owns these; passing them risks a conflict or is disallowed.
                if (nl.equals("connection") && !opt.h2StripConnection) {
                    try { b.header(n, v); } catch (Exception ignored) {}
                    continue;
                }
                if (nl.isEmpty() || nl.charAt(0) == ':' || nl.equals("content-length")
                        || nl.equals("transfer-encoding") || nl.equals("connection")
                        || nl.equals("upgrade") || nl.equals("keep-alive") || nl.equals("host")) continue;
                try { b.header(n, v); } catch (Exception ignored) {}
            }

            HttpResponse<java.io.InputStream> resp = client(opt, svc.host()).send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            // The body is read up to the same limit as over HTTP/1, never all of whatever the server sends.
            HttpClient.CappedBody got = new HttpClient.CappedBody(HttpClient.bodyLimit());
            boolean cut = false;
            // The request timeout above ends once the headers are in, and the body stream has no timeout
            // of its own: a server that stops sending part way would hold this thread for good. Each read
            // is given the read timeout, as a socket read is over HTTP/1, and the stream is closed past it.
            java.util.concurrent.atomic.AtomicBoolean quiet = new java.util.concurrent.atomic.AtomicBoolean();
            try (java.io.InputStream in = resp.body()) {
                byte[] buf = new byte[8192];
                int k;
                while (true) {
                    java.util.concurrent.ScheduledFuture<?> giveUp = opt.readTimeoutMs <= 0 || opt.readTimeoutMs == Integer.MAX_VALUE ? null
                            : READ_TIMER.schedule(() -> {
                                quiet.set(true);
                                try { in.close(); } catch (java.io.IOException ignored) {}
                            }, opt.readTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                    try { k = in.read(buf); }
                    finally { if (giveUp != null) giveUp.cancel(false); }
                    if (k <= 0) break;
                    got.write(buf, 0, k);
                }
            } catch (HttpClient.CappedBody.Full full) {
                cut = true;
            } catch (java.io.IOException e) {
                if (!quiet.get()) throw e;
            }
            if (quiet.get()) throw new java.net.http.HttpTimeoutException("timeout");

            StringBuilder sb = new StringBuilder();
            String verStr = resp.version() == java.net.http.HttpClient.Version.HTTP_2 ? "HTTP/2" : "HTTP/1.1";
            sb.append(verStr).append(' ').append(resp.statusCode()).append("\r\n");
            resp.headers().map().forEach((k, vs) -> {
                if (k == null || k.isEmpty() || k.charAt(0) == ':') return;
                for (String v : vs) sb.append(k).append(": ").append(v).append("\r\n");
            });
            sb.append("\r\n");
            HttpMessage out = new HttpMessage(Bytes.concat(Bytes.bytes(sb.toString()), got.toByteArray()));
            if (opt.unpackGzip) HttpClient.unpack(out);
            if (cut) r.cut = true;
            if (cut) r.note = "The response body was larger than " + (HttpClient.bodyLimit() >> 20) + " MB; only the first " + (HttpClient.bodyLimit() >> 20) + " MB were kept.";
            r.response = out;
            // Through the suite's resolver, which keeps the address a while: Java's own cache is off (see NetworkConfig).
            try { r.remoteIp = NetworkConfig.resolve(svc.host()).getHostAddress(); } catch (Exception ignored) {}
        } catch (Exception e) {
            r.error = e.getMessage() == null ? e.toString() : e.getMessage();
        }
        r.millis = System.currentTimeMillis() - t0;
        return r;
    }
}
