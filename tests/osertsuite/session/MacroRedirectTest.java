package osertsuite.session;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Cookie ownership and recorded exchanges must describe the response's actual host. */
public final class MacroRedirectTest {
    private static HttpMessage get(HttpService service, String path) {
        return new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: "
                + service.host() + ":" + service.port() + "\r\nConnection: close\r\n\r\n"));
    }

    public void run() {
        Harness.suite("macro redirect cookie ownership");
        Harness.test("a redirect destination owns its cookie and recorded request", () -> check(true));
        Harness.test("a same-host redirect preserves cookie learning and recording", () -> check(false));
    }

    private static void check(boolean crossHost) {
        HttpServer initial = null, destination = null;
        try {
            initial = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
            // Another host is "localhost", which every system has; a second loopback address (127.0.0.2) is not there on macOS.
            destination = HttpServer.create(crossHost ? new InetSocketAddress(0) : new InetSocketAddress("127.0.0.1", 0), 4);
            HttpService from = new HttpService("127.0.0.1", initial.getAddress().getPort(), false);
            HttpService to = new HttpService(crossHost ? "localhost" : "127.0.0.1", destination.getAddress().getPort(), false);
            Map<String, String> received = new ConcurrentHashMap<>();
            initial.createContext("/", exchange -> {
                try {
                    String path = exchange.getRequestURI().getPath();
                    received.put("initial" + path, exchange.getRequestHeaders().getFirst("Cookie") == null
                            ? "" : exchange.getRequestHeaders().getFirst("Cookie"));
                    if (path.equals("/start")) {
                        exchange.getResponseHeaders().set("Location", to.url() + "/final");
                        exchange.sendResponseHeaders(302, -1);
                    } else exchange.sendResponseHeaders(200, -1);
                } finally { exchange.close(); }
            });
            destination.createContext("/", exchange -> {
                try {
                    String path = exchange.getRequestURI().getPath();
                    received.put("destination" + path, exchange.getRequestHeaders().getFirst("Cookie") == null
                            ? "" : exchange.getRequestHeaders().getFirst("Cookie"));
                    if (path.equals("/final")) exchange.getResponseHeaders().set("Set-Cookie", "sid=destination; Path=/");
                    exchange.sendResponseHeaders(200, -1);
                } finally { exchange.close(); }
            });
            initial.start(); destination.start();

            Macro macro = new Macro("redirect");
            HttpMessage first = get(from, "/start");
            first.setHeader("Cookie", "initial=only");
            macro.items.add(new Macro.Item(from, first));
            macro.items.add(new Macro.Item(from, get(from, "/next")));
            macro.items.add(new Macro.Item(to, get(to, "/next")));
            CookieJar jar = new CookieJar();
            List<HttpService> recordedServices = new ArrayList<>();
            List<HttpMessage> recordedRequests = new ArrayList<>();
            macro.run(jar, (service, request, response) -> {
                recordedServices.add(service);
                recordedRequests.add(request);
                Expect.equal(response.statusCode(), 200, "each final response succeeds");
            });

            Expect.equal(recordedServices.size(), 3, "all items completed");
            Expect.equal(jar.size(), 1, "one learned cookie");
            Expect.equal(jar.all().getFirst().domain, to.host(), "cookie belongs to responding host");
            Expect.isTrue(jar.all().getFirst().hostOnly, "no Domain means host-only");
            Expect.equal(received.get("initial/next"), crossHost ? "" : "sid=destination", "initial-host cookie scope");
            Expect.equal(received.get("destination/next"), "sid=destination", "issuing host receives its cookie");
            Expect.equal(received.get("destination/final"), "", "original cookie was stripped on origin change");
            Expect.equal(recordedServices.getFirst().host(), to.host(), "recorder uses final host");
            Expect.equal(recordedServices.getFirst().port(), to.port(), "recorder uses final port");
            Expect.equal(recordedRequests.getFirst().path(), "/final", "recorder pairs final request with response");
            Expect.equal(recordedRequests.getFirst().header("Cookie"), null, "recorder reflects credential stripping");
        } catch (Exception e) { throw new RuntimeException(e); }
        finally {
            if (initial != null) initial.stop(0);
            if (destination != null) destination.stop(0);
        }
    }
}
