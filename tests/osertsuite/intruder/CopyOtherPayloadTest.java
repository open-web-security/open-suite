package osertsuite.intruder;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpMode;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The Copy other payload type: its rules, how many requests it makes, and a real attack that uses it. */
public final class CopyOtherPayloadTest {

    private static PayloadSet set(String type, String... settings) {
        try {
            PayloadSet s = new PayloadSet();
            java.lang.reflect.Field f = PayloadSet.class.getDeclaredField("typeCombo");
            f.setAccessible(true);
            JComboBox<?> combo = (JComboBox<?>) f.get(s);
            for (int i = 0; i < combo.getItemCount(); i++)
                if (String.valueOf(combo.getItemAt(i)).equalsIgnoreCase(type)) combo.setSelectedIndex(i);
            return s;
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static PayloadSet copyOf(int number) {
        PayloadSet s = set("copy other payload");
        setNumber(s, String.valueOf(number));
        return s;
    }

    private static void setNumber(PayloadSet s, String text) {
        try {
            java.lang.reflect.Field g = PayloadSet.class.getDeclaredField("generators");
            g.setAccessible(true);
            for (PayloadGenerator p : (PayloadGenerator[]) g.get(s))
                if (p instanceof CopyOtherPayloadGenerator c) {
                    java.lang.reflect.Field f = CopyOtherPayloadGenerator.class.getDeclaredField("setNumber");
                    f.setAccessible(true);
                    ((javax.swing.JTextField) f.get(c)).setText(text);
                }
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static Object field(Object o, String name) {
        try {
            java.lang.reflect.Field f = ResultsWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    /** Runs an attack of two to three positions in the engine against a local server; the queries the server saw, in any order. */
    private static List<String> attack(AttackType type, int positions, List<List<String>> sets, int[] copies, int expected) throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch all = new CountDownLatch(expected);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            seen.add(x.getRequestURI().getQuery());
            x.sendResponseHeaders(204, -1);
            x.close();
            all.countDown();
        });
        server.start();
        try {
            HttpService svc = HttpService.of("127.0.0.1", server.getAddress().getPort(), false);
            StringBuilder q = new StringBuilder();
            for (int p = 0; p < positions; p++) q.append(p == 0 ? "" : "&").append((char) ('a' + p)).append("=§x§");
            ResultsWindow w = new ResultsWindow(new SuiteContext(), 1, ResponseGrep.none(), svc);
            AttackEngine e = new AttackEngine(new SuiteContext(), svc, "GET /?" + q + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", type, positions,
                    sets, ResponseGrep.none(), 1, false, 0, HttpMode.HTTP_1, w);
            e.setCopies(copies);
            e.start();
            Expect.isTrue(all.await(15, TimeUnit.SECONDS), "the " + expected + " requests arrived, saw " + seen);
            JLabel status = (JLabel) field(w, "status");
            long end = System.currentTimeMillis() + 15_000;
            while (!status.getText().startsWith("Finished") && System.currentTimeMillis() < end) Thread.sleep(20);
            Expect.equal(((List<?>) field(w, "rows")).size(), expected, "one result for each request, and no more");
            w.dispose();
            List<String> out = new ArrayList<>(seen);
            Collections.sort(out);
            return out;
        } finally { server.stop(0); }
    }

    public void run() {
        Harness.suite("copy other payload");

        Harness.test("a set that copies makes no payloads and counts none of its own", () -> {
            PayloadSet copy = copyOf(1);
            Expect.equal(copy.copiesFrom(), 0, "set 1 is number 0");
            Expect.equal(copyOf(3).copiesFrom(), 2, "…set 3 is number 2");
            Expect.isTrue(copy.payloads().isEmpty(), "it has no payloads of its own");
            Expect.isTrue(set("simple list").copiesFrom() < 0, "the other types make their own");
            Expect.equal(copy.processCopied(List.of("a", "b"), ""), List.of("a", "b"), "with no processing rules the copy is the same");
            Expect.isTrue(copy.processCopied(List.of(), "").isEmpty(), "nothing to copy");
        });

        Harness.test("the attack is refused, with a reason, where a copy cannot work", () -> {
            PayloadSet own = set("simple list"), second = set("simple list");
            Expect.isTrue(CopiedPayloads.problem(List.of(own, copyOf(1)), AttackType.PITCHFORK) == null, "a copy of set 1 is fine in a pitchfork");
            Expect.isTrue(CopiedPayloads.problem(List.of(own, copyOf(1)), AttackType.CLUSTER_BOMB) == null, "…and in a cluster bomb");
            for (AttackType t : new AttackType[]{ AttackType.SNIPER, AttackType.BATTERING_RAM })
                Expect.isTrue(CopiedPayloads.problem(List.of(copyOf(1)), t).contains("pitchfork or cluster bomb"), t + " has one set for every position");
            Expect.isTrue(CopiedPayloads.problem(List.of(own, copyOf(2)), AttackType.PITCHFORK).contains("copies itself"), "itself");
            Expect.isTrue(CopiedPayloads.problem(List.of(own, copyOf(3)), AttackType.PITCHFORK).contains("not in this attack"), "a set past the last");
            Expect.isTrue(CopiedPayloads.problem(List.of(own, copyOf(0)), AttackType.PITCHFORK).contains("not in this attack"), "set 0");
            Expect.isTrue(CopiedPayloads.problem(List.of(own, copyOf(-4)), AttackType.PITCHFORK).contains("not in this attack"), "a negative number");
            for (String bad : new String[]{ "abc", "", "1.5", "99999999999" }) {
                PayloadSet odd = copyOf(1);
                setNumber(odd, bad);
                Expect.isTrue(CopiedPayloads.problem(List.of(own, odd), AttackType.PITCHFORK).contains("not in this attack"), "'" + bad + "' is no set");
            }
            Expect.isTrue(CopiedPayloads.problem(List.of(own, copyOf(1), copyOf(2)), AttackType.PITCHFORK).contains("copies another set"), "a copy of a copy");
            Expect.isTrue(CopiedPayloads.problem(List.of(own, second), AttackType.SNIPER) == null, "no copy, no problem in any attack");
            PayloadSet chain = set("recursive grep");
            Expect.isTrue(chain.isChain(), "recursive grep is a chain");
            Expect.isTrue(CopiedPayloads.problem(List.of(own, copyOf(1), chain), AttackType.PITCHFORK).contains("come from the responses"),
                    "a copy and a chain together are refused: the chain's requests do not line up with the copy's");
        });

        Harness.test("a cluster bomb counts a copy as one combination, a pitchfork as the size of the set it copies", () -> {
            List<PayloadSet> sets = List.of(set("simple list"), set("simple list"), copyOf(1));
            int[] own = { 4, 3, 0 };
            Expect.equal(CopiedPayloads.size(sets, 2, own), 4, "the copy has as many payloads as its source");
            Expect.equal(CopiedPayloads.sizeForRequests(sets, 2, own, AttackType.CLUSTER_BOMB), 1, "but adds no combinations to a cluster bomb");
            Expect.equal(AttackType.CLUSTER_BOMB.requestCount(3, new int[]{ 4, 3, 1 }), 12L, "4 x 3 requests, not 4 x 3 x 4");
            Expect.equal(CopiedPayloads.sizeForRequests(sets, 2, own, AttackType.PITCHFORK), 4, "pitchfork");
            Expect.equal(AttackType.PITCHFORK.requestCount(3, new int[]{ 4, 3, 4 }), 3L, "stops with the shortest set");
        });

        Harness.test("pitchfork: each request carries the same payload in both positions", () -> {
            try {
                List<String> seen = attack(AttackType.PITCHFORK, 2, List.of(List.of("one", "two", "three"), List.of("one", "two", "three")), new int[]{ -1, 0 }, 3);
                Expect.equal(seen, List.of("a=one&b=one", "a=three&b=three", "a=two&b=two"), "paired");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("cluster bomb: a copy follows its source and is not combined with it", () -> {
            try {
                List<String> seen = attack(AttackType.CLUSTER_BOMB, 3, List.of(List.of("x", "y"), List.of("1", "2", "3"), List.of("x", "y")), new int[]{ -1, -1, 0 }, 6);
                Expect.equal(seen, List.of("a=x&b=1&c=x", "a=x&b=2&c=x", "a=x&b=3&c=x", "a=y&b=1&c=y", "a=y&b=2&c=y", "a=y&b=3&c=y"),
                        "2 x 3 requests, the third position equal to the first");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a copy in the middle, and one copy that was changed by processing, are matched to its source", () -> {
            try {
                // set 3 holds the processed copy of set 1 (the rules ran when the sets were made): here each value changed
                List<String> seen = attack(AttackType.CLUSTER_BOMB, 3, List.of(List.of("x", "y"), List.of("1"), List.of("X", "Y")), new int[]{ -1, -1, 0 }, 2);
                Expect.equal(seen, List.of("a=x&b=1&c=X", "a=y&b=1&c=Y"), "each position's value is the processed copy of the source's value in that request");
                List<String> middle = attack(AttackType.CLUSTER_BOMB, 3, List.of(List.of("p", "q"), List.of("P", "Q"), List.of("1")), new int[]{ -1, 0, -1 }, 2);
                Expect.equal(middle, List.of("a=p&b=P&c=1", "a=q&b=Q&c=1"), "the copy may be any position, not only the last");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a payload a processing rule dropped leaves that request out, in both attacks", () -> {
            try {
                List<String> dropped = new ArrayList<>(Arrays.asList("A", null, "C"));
                List<String> pitch = attack(AttackType.PITCHFORK, 2, List.of(List.of("a", "b", "c"), dropped), new int[]{ -1, 0 }, 2);
                Expect.equal(pitch, List.of("a=a&b=A", "a=c&b=C"), "pitchfork leaves out the request whose copy was dropped");
                List<String> cluster = attack(AttackType.CLUSTER_BOMB, 3, List.of(List.of("a", "b", "c"), List.of("1"), dropped), new int[]{ -1, -1, 0 }, 2);
                Expect.equal(cluster, List.of("a=a&b=1&c=A", "a=c&b=1&c=C"), "cluster bomb too");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a cluster bomb whose copies were all dropped stops looking after a limit instead of walking the whole product", () -> {
            try {
                List<String> big = new ArrayList<>();
                for (int i = 0; i < 3000; i++) big.add("v" + i);
                List<String> none = new ArrayList<>(Collections.nCopies(3000, (String) null));
                Expect.equal(attack(AttackType.CLUSTER_BOMB, 3, List.of(big, big, none), new int[]{ -1, -1, 0 }, 0), List.of(),
                        "9,000,000 combinations, all dropped: none sent, and it ends");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a source with no payloads makes no requests instead of failing", () -> {
            try {
                Expect.equal(attack(AttackType.PITCHFORK, 2, List.of(List.of(), List.of()), new int[]{ -1, 0 }, 0), List.of(), "nothing to send");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
