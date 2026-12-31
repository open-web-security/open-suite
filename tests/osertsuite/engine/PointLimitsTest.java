package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.gate.PointPolicy;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The limits on the insertion points an audit uses: how the engine's add-on picks the points to keep, and how OSERT Suite
 * asks for the limits and says so when they cannot be applied.
 */
public final class PointLimitsTest {

    private static final int QUERY = PointPolicy.QUERY, COOKIE = PointPolicy.COOKIE, HEADERS = PointPolicy.HEADERS;

    private static List<String> names(String... n) { return List.of(n); }

    public void run() {
        Harness.suite("insertion point limits");

        Harness.test("with no limit every point is kept, as the engine lists them", () -> {
            PointPolicy p = new PointPolicy();
            Expect.equal(p.begin("GET /a").keep(QUERY, names("a", "b", "c")), List.of(0, 1, 2), "all three");
            p.set(new PointPolicy.Setting(0, 0, 10));
            Expect.isFalse(p.setting().limits(), "nothing is asked for");
            Expect.equal(p.begin("GET /a").keep(0, names("x", "y")), List.of(0, 1), "a kind that is not told apart too");
        });

        Harness.test("the most points in a request are the first the engine lists, across all its kinds", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(4, 0, 0));
            PointPolicy.Budget b = p.begin("POST /login");
            Expect.equal(b.keep(QUERY, names("a", "b", "c")), List.of(0, 1, 2), "the query is within the limit");
            Expect.equal(b.keep(COOKIE, names("s", "t", "u")), List.of(0), "one place is left for the cookies");
            Expect.equal(b.keep(HEADERS, names("h")), List.of(), "none after that");
        });

        Harness.test("a limit of one point is one, and the limit is per request", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(1, 0, 0));
            Expect.equal(p.begin("GET /a").keep(QUERY, names("a", "b")), List.of(0), "one in the first request");
            Expect.equal(p.begin("GET /b").keep(QUERY, names("a", "b")), List.of(0), "one in the next");
        });

        Harness.test("a rule asking again for a request's points is given the same ones", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(2, QUERY, 1));
            List<Integer> first = p.begin("GET /a").keep(QUERY, names("id", "page", "sort"));
            Expect.equal(first, List.of(0, 1), "the first two, both new");
            for (int i = 0; i < 5; i++) Expect.equal(p.begin("GET /a").keep(QUERY, names("id", "page", "sort")), first, "asked again");
        });

        Harness.test("a frequent point is audited in the first requests it is in and left out of the ones after", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(0, COOKIE, 3));
            for (int i = 0; i < 3; i++) Expect.equal(p.begin("GET /p" + i).keep(COOKIE, names("session")), List.of(0), "request " + i);
            Expect.equal(p.begin("GET /p3").keep(COOKIE, names("session")), List.of(), "the fourth is without it");
            Expect.equal(p.begin("GET /p1").keep(COOKIE, names("session")), List.of(0), "one that had it keeps it, however often asked");
            Expect.equal(p.begin("GET /p3").keep(COOKIE, names("session", "theme")), List.of(1), "a point new to the fourth is its own");
        });

        Harness.test("only the kinds called frequent are left out, and a name is frequent in its own kind", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(0, COOKIE, 1));
            p.begin("GET /a").keep(COOKIE, names("id"));
            Expect.equal(p.begin("GET /b").keep(COOKIE, names("id")), List.of(), "the cookie id is frequent");
            Expect.equal(p.begin("GET /b").keep(QUERY, names("id")), List.of(0), "the query's id is not, for it is not of a kind called frequent");
            Expect.equal(p.begin("GET /b").keep(0, names("id")), List.of(0), "nor a kind that cannot be told apart");
        });

        Harness.test("a point the request's limit leaves out does not count as audited", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(1, QUERY, 1));
            Expect.equal(p.begin("GET /a").keep(QUERY, names("first", "second")), List.of(0), "only the first is used");
            Expect.equal(p.begin("GET /b").keep(QUERY, names("second")), List.of(0), "so the second is still new in the next request");
        });

        Harness.test("a way asked again for another message gives back what it took", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(3, 0, 0));
            PointPolicy.Budget b = p.begin("GET /a");
            Expect.equal(b.keep(QUERY, names("a", "b", "c")).size(), 3, "all the room taken");
            b.giveBack(3);
            Expect.equal(b.keep(QUERY, names("a", "b")).size(), 2, "and given back");
            p.set(PointPolicy.Setting.OFF);
            PointPolicy.Budget free = p.begin("GET /a");
            free.giveBack(5);
            Expect.equal(free.keep(QUERY, names("a", "b", "c", "d")).size(), 4, "giving back to no limit makes no limit of it");
        });

        Harness.test("a new setting starts afresh: what was learnt of the frequent points is forgotten", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(0, HEADERS, 1));
            p.begin("GET /a").keep(HEADERS, names("accept"));
            Expect.equal(p.begin("GET /b").keep(HEADERS, names("accept")), List.of(), "left out");
            p.set(new PointPolicy.Setting(0, HEADERS, 1));
            Expect.equal(p.begin("GET /b").keep(HEADERS, names("accept")), List.of(0), "kept again in a new scan");
        });

        Harness.test("what is remembered of frequent points stays bounded however many there are", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(0, QUERY, 1));
            int many = PointPolicy.MOST_POINTS_TRACKED + 500;
            for (int i = 0; i < many; i++) p.begin("GET /r").keep(QUERY, names("p" + i));
            Expect.equal(p.tracked(), PointPolicy.MOST_POINTS_TRACKED, "the least recently met are forgotten");
            Expect.equal(p.begin("GET /r").keep(QUERY, names("p" + (many - 1))), List.of(0), "the latest is still known, and in this request");
        });

        Harness.test("a setting asked for is checked: numbers in range, known kinds, and a number of requests exactly when there are kinds", () -> {
            Expect.equal(PointPolicy.Setting.checked(30, QUERY | COOKIE, 10), new PointPolicy.Setting(30, QUERY | COOKIE, 10), "an acceptable one");
            Expect.equal(PointPolicy.Setting.checked(0, 0, 0), PointPolicy.Setting.OFF, "none");
            String[][] bad = {{"-1", "0", "0", "max"}, {"10001", "0", "0", "max"}, {"0", "-4", "0", "frequentKinds"}, {"0", "32", "5", "frequentKinds"},
                    {"0", "1", "0", "frequentAfter"}, {"0", "0", "5", "frequentAfter"}, {"0", "1", "10001", "frequentAfter"}, {"0", "1", "-1", "frequentAfter"}};
            for (String[] b : bad) {
                try {
                    PointPolicy.Setting.checked(Integer.parseInt(b[0]), Integer.parseInt(b[1]), Integer.parseInt(b[2]));
                    throw new AssertionError("accepted " + String.join(",", b));
                } catch (IllegalArgumentException e) { Expect.equal(e.getMessage(), b[3], "names the one at fault for " + String.join(",", b)); }
            }
        });

        Harness.test("the engine's threads asking at once get each request's points as if alone", () -> {
            PointPolicy p = new PointPolicy();
            p.set(new PointPolicy.Setting(2, COOKIE, 5));
            List<Throwable> failed = new CopyOnWriteArrayList<>();
            List<Thread> threads = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int me = t;
                Thread th = new Thread(() -> {
                    try {
                        for (int i = 0; i < 200; i++) {
                            String request = "GET /t" + me + "/" + i;
                            List<Integer> first = p.begin(request).keep(COOKIE, names("session", "theme", "lang"));
                            Expect.isTrue(first.size() <= 2, "at most two: " + first);
                            Expect.equal(p.begin(request).keep(COOKIE, names("session", "theme", "lang")), first, "the same when asked again");
                        }
                    } catch (Throwable x) { failed.add(x); }
                }, "ask-" + t);
                threads.add(th);
                th.start();
            }
            for (Thread th : threads) { try { th.join(30_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
            Expect.isTrue(failed.isEmpty(), "no failure: " + failed);
            long admitted = 0;
            for (int t = 0; t < 8; t++) for (int i = 0; i < 200; i++)
                admitted += p.begin("GET /t" + t + "/" + i).keep(COOKIE, names("session")).size();
            Expect.equal(admitted, 5L, "a frequent point is in exactly the number of requests allowed, whoever asked first");
        });

        Harness.test("the limits are normalised, and said in a line for the log", () -> {
            Expect.equal(new ScanConfig.PointLimits(-3, 0), ScanConfig.PointLimits.OFF, "a negative number is no limit");
            Expect.equal(new ScanConfig.PointLimits(0, 1 << 10).frequentKinds(), 0, "a kind there is not is dropped");
            Expect.isFalse(ScanConfig.PointLimits.OFF.any(), "nothing set");
            Expect.isTrue(new ScanConfig.PointLimits(0, ScanConfig.INJECT_COOKIE).any(), "a frequent kind alone is a limit");
            Expect.equal(ZapScanner.describe(new ScanConfig.PointLimits(30, 0)), "Insertion points: at most 30 in a request.", "the number alone");
            Expect.equal(ZapScanner.describe(new ScanConfig.PointLimits(5, ScanConfig.INJECT_QUERY)),
                    "Insertion points: at most 5 in a request; a point that keeps coming back is audited in the first " + ScanConfig.PointLimits.FREQUENT_AFTER + " requests it is in.",
                    "both");
        });

        Harness.test("the engine's add-on is asked for the limits, and for none when none is set", () -> {
            try (Engine e = new Engine()) {
                Expect.isTrue(e.api().setPointLimits(new ScanConfig.PointLimits(30, ScanConfig.INJECT_COOKIE | ScanConfig.INJECT_HEADERS)), "applicable");
                Expect.equal(e.lastLimits.get(), "max=30&frequentKinds=" + (PointPolicy.COOKIE | PointPolicy.HEADERS)
                        + "&frequentAfter=" + ScanConfig.PointLimits.FREQUENT_AFTER + "&firstArrayElement=0&failChecks=0", "all three, and the number of requests a frequent point is audited in");
                e.api().setPointLimits(ScanConfig.PointLimits.OFF);
                Expect.equal(e.lastLimits.get(), "max=0&frequentKinds=0&frequentAfter=0&firstArrayElement=0&failChecks=0", "a lifted limit is three zeros");
                e.applicable = false;
                Expect.isFalse(e.api().setPointLimits(new ScanConfig.PointLimits(1, 0)), "the add-on says it cannot");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("OSERT Suite's kinds of point reach the engine under the engine's bits: its cookies and its path are the other way round", () -> {
            Expect.equal(ZapApi.engineKinds(ScanConfig.INJECT_COOKIE), PointPolicy.COOKIE, "cookies");
            Expect.equal(ZapApi.engineKinds(ScanConfig.INJECT_PATH), PointPolicy.PATH, "the URL path");
            Expect.equal(ZapApi.engineKinds(ScanConfig.INJECT_QUERY), PointPolicy.QUERY, "the query");
            Expect.equal(ZapApi.engineKinds(ScanConfig.INJECT_BODY), PointPolicy.BODY, "the body");
            Expect.equal(ZapApi.engineKinds(ScanConfig.INJECT_HEADERS), PointPolicy.HEADERS, "the headers");
            Expect.equal(ZapApi.engineKinds(ScanConfig.INJECT_ALL), 31, "all five, as the engine counts them");
            Expect.equal(ZapApi.engineKinds(0), 0, "none");
            try (Engine e = new Engine()) {
                e.api().setInjectableParams(ScanConfig.INJECT_COOKIE | ScanConfig.INJECT_QUERY);
                Expect.equal(e.lastInjectable.get(), "Integer=" + (PointPolicy.COOKIE | PointPolicy.QUERY), "what the engine is told to inject into");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an audit starts with its limits applied, says so in its log, and has no caution", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(new ScanConfig.PointLimits(12, ScanConfig.INJECT_QUERY)), task);
                Expect.equal(e.lastLimits.get(), "max=12&frequentKinds=" + PointPolicy.QUERY + "&frequentAfter=" + ScanConfig.PointLimits.FREQUENT_AFTER + "&firstArrayElement=0&failChecks=0", "asked");
                Expect.isTrue(String.join("\n", task.logLines()).contains("Insertion points: at most 12 in a request"), String.join("\n", task.logLines()));
                Expect.equal(task.caution(), "", "nothing to warn of");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an audit with no limits lifts the ones an earlier scan set, and says nothing", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(ScanConfig.PointLimits.OFF), task);
                Expect.equal(e.lastLimits.get(), "max=0&frequentKinds=0&frequentAfter=0&firstArrayElement=0&failChecks=0", "lifted");
                Expect.equal(task.logLines().size(), 0, "no line");
                Expect.equal(task.caution(), "", "no caution");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("limits that cannot be applied are said: an old add-on, an add-on that cannot take its place, an add-on that fails", () -> {
            for (String why : new String[]{"older than version " + ZapApi.POINT_LIMITS_NEEDS_GATE, "take its place", "boom"}) {
                try (Engine e = new Engine()) {
                    if (why.startsWith("older")) e.gate = ZapApi.POINT_LIMITS_NEEDS_GATE - 1;
                    else if (why.equals("boom")) e.failing = true;
                    else e.applicable = false;
                    ScanTask task = taskFor();
                    new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(new ScanConfig.PointLimits(5, 0)), task);
                    String log = String.join("\n", task.logLines());
                    Expect.isTrue(log.contains("Not limiting the insertion points") && log.contains("will use all of them"), log);
                    Expect.isTrue(log.contains(why.equals("boom") ? "" : why), why + " in " + log);
                    Expect.isTrue(task.caution().contains("not limiting"), "the card says so: " + task.caution());
                } catch (Exception x) { throw new RuntimeException(x); }
            }
        });

        Harness.test("an add-on too old to leave out array elements still applies the other limits, and says what it leaves", () -> {
            try (Engine e = new Engine()) {
                e.gate = ZapApi.POINT_LIMITS_NEEDS_GATE;   // can limit, cannot leave out elements
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(new ScanConfig.PointLimits(5, 0, true)), task);
                Expect.equal(e.lastLimits.get(), "max=5&frequentKinds=0&frequentAfter=0&firstArrayElement=0&failChecks=0", "the number is applied, the elements are not asked for");
                String log = String.join("\n", task.logLines());
                Expect.isTrue(log.contains("Not limiting the elements of arrays") && log.contains("older than version " + ZapApi.ARRAY_POINTS_NEEDS_GATE), log);
                Expect.isTrue(log.contains("Insertion points: at most 5 in a request"), "and the limit that was applied is said: " + log);
                Expect.isTrue(task.caution().contains("array"), "the card says so: " + task.caution());
            } catch (Exception x) { throw new RuntimeException(x); }
            try (Engine e = new Engine()) {
                e.gate = ZapApi.POINT_LIMITS_NEEDS_GATE;
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(new ScanConfig.PointLimits(0, 0, true)), task);
                Expect.isNull(e.lastLimits.get(), "the array setting alone leaves nothing to apply");
                Expect.isTrue(String.join("\n", task.logLines()).contains("older than version " + ZapApi.ARRAY_POINTS_NEEDS_GATE), "and it is said");
            } catch (Exception x) { throw new RuntimeException(x); }
            try (Engine e = new Engine()) {
                e.gate = ZapApi.ARRAY_POINTS_NEEDS_GATE;
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(new ScanConfig.PointLimits(0, 0, true)), task);
                Expect.equal(e.lastLimits.get(), "max=0&frequentKinds=0&frequentAfter=0&firstArrayElement=1&failChecks=0", "asked");
                Expect.isTrue(String.join("\n", task.logLines()).contains("only the first element of an array of values"), "said");
                Expect.equal(task.caution(), "", "nothing to warn of");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a point that keeps failing: the number of failed probes in a row is a limit by itself, kept by the configuration, and described", () -> {
            Expect.isTrue(new ScanConfig.PointLimits(0, 0, false, 2).any(), "alone it is a limit");
            Expect.equal(new ScanConfig.PointLimits(0, 0, false, -4).failChecks(), 0, "a negative number is none");
            Expect.equal(new ScanConfig.PointLimits(0, 0, false, 1_000_000).failChecks(), 10_000, "a number past what the add-on takes is the most it takes");
            Expect.equal(new ScanConfig.PointLimits(5, 0, true).failChecks(), 0, "the older forms have none");
            Expect.equal(ZapScanner.describe(new ScanConfig.PointLimits(0, 0, false, 2)),
                    "Insertion points: a point whose probes fail 2 times in a row is left out of the checks that follow.", "said alone");
            Expect.equal(ZapScanner.describe(new ScanConfig.PointLimits(5, 0, false, 3)),
                    "Insertion points: at most 5 in a request; a point whose probes fail 3 times in a row is left out of the checks that follow.", "and with another limit");
            Expect.equal(ZapApi.gateNeededFor(new ScanConfig.PointLimits(0, 0, false, 2)), ZapApi.FAILING_POINTS_NEED_GATE, "it needs the newer add-on");
            Expect.equal(ZapApi.gateNeededFor(new ScanConfig.PointLimits(0, 0, true, 2)), ZapApi.FAILING_POINTS_NEED_GATE, "with the array setting too");
            Expect.equal(ZapApi.gateNeededFor(new ScanConfig.PointLimits(5, 0)), ZapApi.POINT_LIMITS_NEEDS_GATE, "the others as before");
        });

        Harness.test("the engine's add-on is asked to leave out a point that keeps failing, and an older add-on is told so and still applies the rest", () -> {
            try (Engine e = new Engine()) {
                e.gate = ZapApi.FAILING_POINTS_NEED_GATE;
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(new ScanConfig.PointLimits(0, 0, false, 2)), task);
                Expect.equal(e.lastLimits.get(), "max=0&frequentKinds=0&frequentAfter=0&firstArrayElement=0&failChecks=2", "asked");
                Expect.isTrue(String.join("\n", task.logLines()).contains("fail 2 times in a row"), "said");
                Expect.equal(task.caution(), "", "nothing to warn of");
            } catch (Exception x) { throw new RuntimeException(x); }
            try (Engine e = new Engine()) {
                e.gate = ZapApi.ARRAY_POINTS_NEEDS_GATE;   // can limit and leave out elements, not leave out a failing point
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(new ScanConfig.PointLimits(5, 0, false, 2)), task);
                Expect.equal(e.lastLimits.get(), "max=5&frequentKinds=0&frequentAfter=0&firstArrayElement=0&failChecks=0", "the number is applied, the failing points are not asked for");
                String log = String.join("\n", task.logLines());
                Expect.isTrue(log.contains("Not leaving out points that keep failing") && log.contains("older than version " + ZapApi.FAILING_POINTS_NEED_GATE), log);
                Expect.isTrue(log.contains("Insertion points: at most 5 in a request."), "and what was applied is said: " + log);
                Expect.isTrue(task.caution().contains("failing"), "the card says so: " + task.caution());
            } catch (Exception x) { throw new RuntimeException(x); }
            try (Engine e = new Engine()) {
                e.gate = ZapApi.ARRAY_POINTS_NEEDS_GATE;
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(new ScanConfig.PointLimits(0, 0, false, 2)), task);
                Expect.isNull(e.lastLimits.get(), "the setting alone leaves nothing to apply to an older add-on");
                Expect.isTrue(String.join("\n", task.logLines()).contains("older than version " + ZapApi.FAILING_POINTS_NEED_GATE), "and it is said");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("no limit and an add-on that cannot lift one: a line in the log, no caution; and an old add-on has nothing to lift", () -> {
            try (Engine e = new Engine()) {
                e.failing = true;
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(ScanConfig.PointLimits.OFF), task);
                Expect.isTrue(String.join("\n", task.logLines()).contains("could not be lifted"), String.join("\n", task.logLines()));
                Expect.equal(task.caution(), "", "no caution");
            } catch (Exception x) { throw new RuntimeException(x); }
            try (Engine e = new Engine()) {
                e.gate = 7;
                ScanTask task = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyPointLimits(configWith(ScanConfig.PointLimits.OFF), task);
                Expect.equal(task.logLines().size(), 0, "nothing said");
                Expect.isNull(e.lastLimits.get(), "nothing asked");
            } catch (Exception x) { throw new RuntimeException(x); }
        });
    }

    private static ScanTask taskFor() { return new ScanTask(ScanTask.Type.LIVE_ACTIVE, "audit", ""); }

    private static ScanConfig configWith(ScanConfig.PointLimits limits) {
        ScanConfig.Options d = ScanConfig.Options.DEFAULT;
        return ScanConfig.crawlDefault().with(new ScanConfig.Options(d.robots(), d.sitemap(), d.hiddenLinks(), d.clickAll(), d.userAgent(), d.crawlTimeoutSecs(), d.auditTimeoutSecs(), d.maxLocations(), d.maxRequests(), d.skips(), d.graphqlCommon(), d.sitemapMax(), d.apiDefinitions(), d.wsdl(), d.graphql()).withCrawlPause(d.crawlPause()).withPoints(limits));
    }

    /** Stands in for the engine: an add-on at the version asked for that takes the limits, or says it cannot, or fails. */
    private static final class Engine implements AutoCloseable {
        final java.util.concurrent.atomic.AtomicReference<String> lastLimits = new java.util.concurrent.atomic.AtomicReference<>(),
                lastInjectable = new java.util.concurrent.atomic.AtomicReference<>();
        volatile int gate = ZapApi.POINT_LIMITS_NEEDS_GATE;
        volatile boolean applicable = true, failing;
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String body = "{\"Result\":\"OK\"}";
                int code = 200;
                if (path.contains("/autoupdate/view/installedAddons")) body = "{\"installedAddons\":[{\"id\":\"osertsuitegate\",\"version\":\"" + gate + "\"}]}";
                else if (path.contains("/ascan/action/setOptionTargetParamsInjectable"))
                    lastInjectable.set(x.getRequestURI().getRawQuery().replaceAll("apikey=[^&]*&?", "").replaceAll("&$", ""));
                else if (path.contains("/osertsuitegate/action/pointLimits")) {
                    String q = x.getRequestURI().getRawQuery().replaceAll("apikey=[^&]*&?", "").replaceAll("&$", "");
                    lastLimits.set(q);
                    if (failing) { code = 400; body = "{\"code\":\"illegal_parameter\",\"message\":\"boom\"}"; }
                    else body = "{\"applicable\":\"" + applicable + "\"}";
                }
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(code, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
        }

        ZapApi api() { return new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), ""); }

        @Override public void close() { server.stop(0); }
    }
}
