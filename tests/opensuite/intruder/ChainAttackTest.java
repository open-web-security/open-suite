package opensuite.intruder;

import com.sun.net.httpserver.HttpServer;
import opensuite.core.HttpMode;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JLabel;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Runs a Recursive grep chain through the real attack engine against a server that hands out the next value. */
public final class ChainAttackTest {

    private static Object field(Object o, String name) {
        try {
            java.lang.reflect.Field f = ResultsWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    private static String run(int maxRequests, List<String> askedFor, int[] results) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/walk", x -> {
            String id = x.getRequestURI().getQuery().substring(3);
            askedFor.add(id);
            int n = Integer.parseInt(id);
            byte[] body = (n < 3 ? "next=" + (n + 1) + "&" : "the end").getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        server.start();
        try {
            HttpService svc = HttpService.of("127.0.0.1", server.getAddress().getPort(), false);
            String marked = "GET /walk?id=§0§ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n";
            SuiteContext ctx = new SuiteContext();
            ResultsWindow w = new ResultsWindow(ctx, 1, ResponseGrep.none(), svc);
            AttackEngine e = new AttackEngine(ctx, svc, marked, AttackType.SNIPER, 1, List.of(List.of()), ResponseGrep.none(),
                    1, false, 0, HttpMode.HTTP_1, w);
            RecursiveGrepChain.Settings s = new RecursiveGrepChain.Settings("0", "next=", "&", "", maxRequests, true, false);
            e.setChain(p -> new RecursiveGrepChain(s));
            e.start();
            JLabel status = (JLabel) field(w, "status");
            long end = System.currentTimeMillis() + 15_000;
            while (!status.getText().startsWith("Finished") && System.currentTimeMillis() < end) Thread.sleep(50);
            results[0] = ((List<?>) field(w, "rows")).size();
            String said = status.getText();
            w.dispose();
            return said;
        } finally { server.stop(0); }
    }

    public void run() {
        Harness.suite("recursive grep attack");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("the chain follows each response to the next request until nothing more is found", () -> {
            List<String> asked = Collections.synchronizedList(new ArrayList<>());
            int[] results = new int[1];
            String status;
            try { status = run(100, asked, results); } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(asked, List.of("0", "1", "2", "3"), "each request carried the value from the response before");
            Expect.equal(results[0], 4, "one result per request");
            Expect.isTrue(status.contains("ended after 4 requests"), "the window says how it ended: " + status);
        });

        Harness.test("the chain stops at the maximum number of requests", () -> {
            List<String> asked = Collections.synchronizedList(new ArrayList<>());
            int[] results = new int[1];
            String status;
            try { status = run(2, asked, results); } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(asked, List.of("0", "1"), "two requests");
            Expect.isTrue(status.contains("maximum of 2 requests"), "says so: " + status);
        });
    }
}
