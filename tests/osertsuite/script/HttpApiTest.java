package osertsuite.script;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.script.api.Http;
import osertsuite.script.api.HttpRequest;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/** What a check's {@link Http} lets through: its own server only, a bounded number of requests, and answers it can read. */
public final class HttpApiTest {

    private static final HttpService SVC = new HttpService("example.test", 80, false);
    private static final HttpRequest REQUEST = HttpRequest.of(SVC, new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n")));
    private static final HttpMessage OK = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nhi"));

    /** Runs a body that may throw the checked exceptions the Harness's runnable cannot. */
    private static void thrown(Class<? extends Throwable> type, Runnable body) {
        try { body.run(); } catch (Throwable t) { Expect.isTrue(type.isInstance(t), "expected " + type.getSimpleName() + " but was " + t); return; }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    public void run() {
        Harness.suite("check requests");

        Harness.test("a request goes to the server of the message and its answer comes back with the request", () -> {
            Http http = Http.to(SVC, (to, request) -> { Expect.equal(to, SVC, "the target"); return OK; });
            HttpRequestResponse got = http.send(REQUEST);
            Expect.isTrue(got.hasResponse(), "a response");
            Expect.equal(got.response().statusCode(), 200, "status");
            Expect.equal(got.request(), REQUEST, "the request that was sent");
        });

        Harness.test("a request with no target of its own goes to the message's server", () -> {
            HttpRequest bare = HttpRequest.of(null, new HttpMessage(Bytes.bytes("GET /x HTTP/1.1\r\nHost: example.test\r\n\r\n")));
            AtomicInteger sent = new AtomicInteger();
            Http.to(SVC, (to, request) -> { sent.incrementAndGet(); Expect.equal(to, SVC, "target"); return OK; }).send(bare);
            Expect.equal(sent.get(), 1, "sent");
        });

        Harness.test("another server, another port and another scheme are refused, and nothing is sent", () -> {
            AtomicInteger sent = new AtomicInteger();
            Http http = Http.to(SVC, (to, request) -> { sent.incrementAndGet(); return OK; });
            for (HttpService other : new HttpService[]{new HttpService("other.test", 80, false), new HttpService("example.test", 8080, false),
                    new HttpService("example.test", 80, true)}) {
                thrown(IllegalArgumentException.class, () -> http.send(HttpRequest.of(other, new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\n\r\n")))));
            }
            Expect.equal(sent.get(), 0, "nothing sent");
        });

        Harness.test("a host name in another case is the same server", () -> {
            Http http = Http.to(SVC, (to, request) -> OK);
            Expect.isTrue(http.send(HttpRequest.of(new HttpService("EXAMPLE.test", 80, false), new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\n\r\n")))).hasResponse(), "sent");
        });

        Harness.test("the limit is for one Http, and the request after it is refused without being sent", () -> {
            AtomicInteger sent = new AtomicInteger();
            Http http = Http.to(SVC, (to, request) -> { sent.incrementAndGet(); return OK; });
            for (int i = 0; i < Http.MAX_REQUESTS; i++) http.send(REQUEST);
            thrown(IllegalStateException.class, () -> http.send(REQUEST));
            Expect.equal(sent.get(), Http.MAX_REQUESTS, "sent");
        });

        Harness.test("a request that was refused for its server does not use up the allowance", () -> {
            Http http = Http.to(SVC, (to, request) -> OK);
            for (int i = 0; i < Http.MAX_REQUESTS; i++) {
                thrown(IllegalArgumentException.class, () -> http.send(HttpRequest.of(new HttpService("other.test", 80, false), new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\n\r\n")))));
            }
            Expect.isTrue(http.send(REQUEST).hasResponse(), "the allowance is whole");
        });

        Harness.test("no answer and a failed connection both give a response that is missing, not an error", () -> {
            Expect.isFalse(Http.to(SVC, (to, request) -> null).send(REQUEST).hasResponse(), "no answer");
            Expect.isFalse(Http.to(SVC, (to, request) -> { throw new IOException("reset"); }).send(REQUEST).hasResponse(), "a failure");
        });

        Harness.test("no request at all is refused", () -> thrown(IllegalArgumentException.class, () -> Http.to(SVC, (to, request) -> OK).send(null)));

        Harness.test("an unavailable Http gives its reason on every call", () -> {
            Http http = Http.unavailable("not during a scan");
            for (int i = 0; i < 2; i++) {
                try { http.send(REQUEST); throw new AssertionError("sent"); }
                catch (IllegalStateException e) { Expect.equal(e.getMessage(), "not during a scan", "the reason"); }
            }
        });

        Harness.test("a check that was told to stop sends nothing more, and a request that failed because of it says so", () -> {
            AtomicInteger sent = new AtomicInteger();
            Http http = Http.to(SVC, (to, request) -> { sent.incrementAndGet(); throw new IOException("closed"); });
            Thread.currentThread().interrupt();
            try { thrown(CancellationException.class, () -> http.send(REQUEST)); }
            finally { Expect.isTrue(Thread.interrupted(), "the thread is still marked stopped"); }
            Expect.equal(sent.get(), 0, "nothing sent");
            Http failing = Http.to(SVC, (to, request) -> { Thread.currentThread().interrupt(); throw new IOException("closed"); });
            try { thrown(CancellationException.class, () -> failing.send(REQUEST)); }
            finally { Thread.interrupted(); }
        });

        Harness.test("a closed Http sends nothing, and available tells where sending is possible", () -> {
            AtomicInteger sent = new AtomicInteger();
            Http http = Http.to(SVC, (to, request) -> { sent.incrementAndGet(); return OK; });
            Expect.isTrue(http.available(), "available");
            Expect.isFalse(Http.unavailable("x").available(), "unavailable");
            http.close();
            thrown(IllegalStateException.class, () -> http.send(REQUEST));
            Expect.equal(sent.get(), 0, "nothing sent");
        });

        Harness.test("requests from several threads at once never pass the limit", () -> {
            AtomicInteger sent = new AtomicInteger();
            Http http = Http.to(SVC, (to, request) -> { sent.incrementAndGet(); return OK; });
            Thread[] threads = new Thread[8];
            for (int i = 0; i < threads.length; i++) {
                threads[i] = new Thread(() -> { for (int n = 0; n < Http.MAX_REQUESTS; n++) { try { http.send(REQUEST); } catch (IllegalStateException refused) { /* over the limit */ } } });
                threads[i].start();
            }
            for (Thread t : threads) { try { t.join(); } catch (InterruptedException e) { throw new AssertionError(e); } }
            Expect.equal(sent.get(), Http.MAX_REQUESTS, "exactly the limit was sent");
        });
    }
}
