package opensuite.engine;

import opensuite.core.HttpClient;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.NetworkConfig;
import opensuite.core.Settings;
import opensuite.core.SuiteContext;
import opensuite.core.UpstreamProxy;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Settings > Network > Connections > SOCKS proxy and the upstream proxy rules
 * hold for traffic the proxy sends on through the scan engine: the engine is
 * given the SOCKS proxy, and what it cannot follow goes straight from the proxy.
 */
public final class EngineSocksTest {

    public void run() {
        Harness.suite("the scan engine follows the SOCKS proxy");

        Harness.test("the engine is given the SOCKS proxy, and told when it is off", () -> {
            List<String> calls = new CopyOnWriteArrayList<>();
            com.sun.net.httpserver.HttpServer server = engine(calls, "{\"Result\":\"OK\"}");
            try {
                ZapApi api = new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "");
                UpstreamProxy p = new UpstreamProxy();
                p.type = UpstreamProxy.Type.SOCKS; p.host = "10.1.2.3"; p.port = 1081; p.user = "me"; p.pass = "s3cret";
                give(api, p);
                Expect.equal(calls.size(), 2, "two calls");
                String set = calls.get(0);
                Expect.isTrue(set.startsWith("/JSON/network/action/setSocksProxy/?"), "the proxy is set: " + set);
                for (String part : new String[] { "host=10.1.2.3", "port=1081", "version=5", "useDns=true", "username=me", "password=s3cret" })
                    Expect.isTrue(set.contains(part), part + " in " + set);
                Expect.isTrue(calls.get(1).startsWith("/JSON/network/action/setSocksProxyEnabled/?") && calls.get(1).contains("enabled=true"), "then switched on");
                calls.clear();
                give(api, null);
                Expect.equal(calls.size(), 1, "one call");
                Expect.isTrue(calls.get(0).contains("setSocksProxyEnabled") && calls.get(0).contains("enabled=false"), "switched off");
            } finally { server.stop(0); }
        });

        Harness.test("an engine that refuses the SOCKS proxy is an error, not a silent direct connection", () -> {
            com.sun.net.httpserver.HttpServer server = engine(new CopyOnWriteArrayList<>(),
                    "{\"code\":\"illegal_parameter\",\"message\":\"Provided parameter has illegal or unrecognized value\",\"detail\":\"host\"}");
            try {
                ZapApi api = new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "");
                UpstreamProxy p = new UpstreamProxy();
                p.type = UpstreamProxy.Type.SOCKS; p.host = "10.1.2.3"; p.port = 1081;
                boolean threw = false;
                try { api.setSocksProxy(p, true); } catch (Exception e) { threw = true; }
                Expect.isTrue(threw, "it throws");
            } finally { server.stop(0); }
        });

        Harness.test("traffic goes through the engine only when the engine follows the SOCKS setting", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            try {
                LivePassiveScanner live = new LivePassiveScanner(ctx);
                live.everyMs = 60_000;
                ZapApi api = new ZapApi("http://127.0.0.1:1", "");
                UpstreamProxy engine = new UpstreamProxy();
                engine.host = "127.0.0.1"; engine.port = 1;
                boolean[] follows = { true };
                live.followsSocks = () -> follows[0];
                live.attach(() -> api, engine);
                live.setEnabled(true);
                HttpService app = new HttpService("app.test", 80, false), inside = new HttpService("intranet.test", 80, false);

                Expect.isTrue(live.routeFor(app) == engine, "no SOCKS proxy: through the engine");

                s.set(NetworkConfig.SOCKS_HOST, "127.0.0.1"); s.set(NetworkConfig.SOCKS_PORT, "1080");
                s.setBool(NetworkConfig.SOCKS_ON, true);
                s.set(NetworkConfig.SOCKS_BYPASS, "intranet.test");
                Expect.isTrue(NetworkConfig.socksProxy() != null, "the SOCKS proxy is on");
                Expect.isTrue(live.routeFor(app) == engine, "SOCKS on and the engine has it: through the engine");
                Expect.isTrue(live.routeFor(inside) == null, "a host left out of SOCKS goes straight from the proxy: the engine has no such list");

                follows[0] = false;
                Expect.isTrue(live.routeFor(app) == null, "the engine does not have the setting yet: not through the engine");
                live.setEnabled(false);
            } finally {
                s.setBool(NetworkConfig.SOCKS_ON, false); s.set(NetworkConfig.SOCKS_HOST, ""); s.set(NetworkConfig.SOCKS_BYPASS, "");
            }
        });

        Harness.test("a change to the SOCKS setting reaches whoever watches it", () -> {
            SuiteContext ctx = new SuiteContext();
            Settings s = ctx.settings();
            int[] seen = { 0 };
            NetworkConfig.watchSocks(() -> seen[0]++);
            try {
                s.set(NetworkConfig.SOCKS_HOST, "127.0.0.1");
                Expect.isTrue(seen[0] >= 1, "told of the host");
                int before = seen[0];
                s.set("http.keepAlive", "true");
                Expect.equal(seen[0], before, "not told of other settings");
            } finally { s.set(NetworkConfig.SOCKS_HOST, ""); s.set("http.keepAlive", "false"); }
        });

        Harness.test("an upstream proxy rule for the host comes before the engine", () -> {
            AtomicReference<String> ruleSaw = new AtomicReference<>(""), engineSaw = new AtomicReference<>("");
            ServerSocket ruleProxy = listen(), engineProxy = listen();
            serve(ruleProxy, ruleSaw); serve(engineProxy, engineSaw);
            UpstreamProxy rule = new UpstreamProxy();
            rule.host = "127.0.0.1"; rule.port = ruleProxy.getLocalPort();
            UpstreamProxy engine = new UpstreamProxy();
            engine.host = "127.0.0.1"; engine.port = engineProxy.getLocalPort();
            HttpClient.setProxyProvider(svc -> svc.host().equals("ruled.test") ? rule : null);
            try {
                HttpClient.Options opt = new HttpClient.Options();
                opt.upstream = engine;
                HttpClient.Result r = new HttpClient().send(new HttpService("ruled.test", 80, false),
                        new HttpMessage(opensuite.core.Bytes.bytes("GET / HTTP/1.1\r\nHost: ruled.test\r\n\r\n")), opt);
                Expect.isTrue(r.ok(), "answered: " + r.error);
                Expect.isTrue(ruleSaw.get().startsWith("CONNECT ruled.test:80"), "the user's proxy got it");
                Expect.equal(engineSaw.get(), "", "the engine did not");

                opt = new HttpClient.Options();
                opt.upstream = engine;
                r = new HttpClient().send(new HttpService("free.test", 80, false),
                        new HttpMessage(opensuite.core.Bytes.bytes("GET / HTTP/1.1\r\nHost: free.test\r\n\r\n")), opt);
                Expect.isTrue(r.ok(), "answered: " + r.error);
                Expect.isTrue(engineSaw.get().startsWith("CONNECT free.test:80"), "a host with no rule still goes through the engine");
            } finally {
                HttpClient.setProxyProvider(null);
                try { ruleProxy.close(); } catch (Exception ignored) { }
                try { engineProxy.close(); } catch (Exception ignored) { }
            }
        });
    }

    private static com.sun.net.httpserver.HttpServer engine(List<String> calls, String answer) {
        try {
            com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                    new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", x -> {
                calls.add(x.getRequestURI().toString());
                byte[] b = answer.getBytes(StandardCharsets.UTF_8);
                x.getResponseHeaders().set("Content-Type", "application/json");
                x.sendResponseHeaders(200, b.length);
                x.getResponseBody().write(b);
                x.close();
            });
            server.start();
            return server;
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void give(ZapApi api, UpstreamProxy p) {
        try { api.setSocksProxy(p, true); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static ServerSocket listen() {
        try { return new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    /** A stand-in HTTP proxy: notes the CONNECT line, then answers the request inside the tunnel. */
    private static void serve(ServerSocket proxy, AtomicReference<String> saw) {
        Thread t = new Thread(() -> {
            try (Socket c = proxy.accept()) {
                saw.set(head(c.getInputStream()));
                c.getOutputStream().write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                c.getOutputStream().flush();
                head(c.getInputStream());
                c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi".getBytes(StandardCharsets.ISO_8859_1));
                c.getOutputStream().flush();
            } catch (Exception ignored) { }
        }, "stand-in-proxy");
        t.setDaemon(true);
        t.start();
    }

    private static String head(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int b, state = 0;
        while (state < 4 && (b = in.read()) >= 0) {
            sb.append((char) b);
            if ((state == 0 || state == 2) && b == 13) state++;
            else if ((state == 1 || state == 3) && b == 10) state++;
            else state = 0;
        }
        return sb.toString();
    }
}
