package osertsuite.intruder;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpMode;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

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
        return run(AttackType.SNIPER, "GET /walk?id=§0§ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", 1, List.of(List.of()), 0, maxRequests, askedFor, results);
    }

    /** Positions fed from a list go in {@code sets}; the position {@code chainAt} (-1: all of a Sniper or Ram) follows the responses. */
    private static String run(AttackType type, String marked, int positions, List<List<String>> sets, int chainAt, int maxRequests,
                              List<String> askedFor, int[] results) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/walk", x -> {
            String query = x.getRequestURI().getQuery();
            int amp = query.indexOf('&');
            String id = query.substring(3, amp < 0 ? query.length() : amp);
            askedFor.add(amp < 0 ? id : id + query.substring(amp));
            int n = Integer.parseInt(id);
            byte[] body = (n < 3 ? "next=" + (n + 1) + "&" : "the end").getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        server.start();
        try {
            HttpService svc = HttpService.of("127.0.0.1", server.getAddress().getPort(), false);
            SuiteContext ctx = new SuiteContext();
            ResultsWindow w = new ResultsWindow(ctx, 1, ResponseGrep.none(), svc);
            AttackEngine e = new AttackEngine(ctx, svc, marked, type, positions, sets, ResponseGrep.none(),
                    1, false, 0, HttpMode.HTTP_1, w);
            RecursiveGrepChain.Settings s = new RecursiveGrepChain.Settings("0", "next=", "&", "", maxRequests, true, false);
            e.setChain(p -> chainAt < 0 || p == chainAt ? new RecursiveGrepChain(s) : null);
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

        Harness.test("in a Pitchfork attack the chain and a list advance together and the attack ends with the chain", () -> {
            List<String> asked = Collections.synchronizedList(new ArrayList<>());
            int[] results = new int[1];
            String status;
            try {
                status = run(AttackType.PITCHFORK, "GET /walk?id=§0§&k=§x§ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", 2,
                        List.of(List.of(), List.of("p", "q", "r", "s", "t", "u")), 0, 100, asked, results);
            } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(asked, List.of("0&k=p", "1&k=q", "2&k=r", "3&k=s"), "each request: the chain's value and the list's next");
            Expect.isTrue(status.contains("ended after 4 requests"), "says how it ended: " + status);
        });

        Harness.test("in a Pitchfork attack a short list ends the chain", () -> {
            List<String> asked = Collections.synchronizedList(new ArrayList<>());
            int[] results = new int[1];
            try {
                run(AttackType.PITCHFORK, "GET /walk?id=§0§&k=§x§ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", 2,
                        List.of(List.of(), List.of("p", "q")), 0, 100, asked, results);
            } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(asked, List.of("0&k=p", "1&k=q"), "stopped when the list ran out");
        });

        Harness.test("in a Cluster bomb attack the chain runs to its end for each payload of the other position", () -> {
            List<String> asked = Collections.synchronizedList(new ArrayList<>());
            int[] results = new int[1];
            String status;
            try {
                status = run(AttackType.CLUSTER_BOMB, "GET /walk?id=§0§&k=§x§ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", 2,
                        List.of(List.of(), List.of("A", "B")), 0, 100, asked, results);
            } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(asked, List.of("0&k=A", "1&k=A", "2&k=A", "3&k=A", "0&k=B", "1&k=B", "2&k=B", "3&k=B"), "a full chain for each");
            Expect.equal(results[0], 8, "one result per request");
            Expect.isTrue(status.contains("ran 2 chains of 2, 8 requests"), "the window says what came of them: " + status);
        });
    }
}
