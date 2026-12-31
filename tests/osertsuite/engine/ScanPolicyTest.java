package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The audit checks a scan is told to run: the choice kept as the configuration says, the policy made for the scan from it, and the
 * audit run under that policy, against a stand-in engine that notes what it is asked.
 */
public final class ScanPolicyTest {

    private static ScanConfig configWith(ScanConfig.CheckChoice choice) {
        ScanConfig.Options d = ScanConfig.Options.DEFAULT;
        return new ScanConfig("t", 1, 1, true, true, 0, 10, 0, "HIGH", "LOW", ScanConfig.INJECT_ALL, ScanConfig.RPC_ALL, 0, 0)
                .with(new ScanConfig.Options(d.robots(), d.sitemap(), d.hiddenLinks(), d.clickAll(), d.userAgent(), d.crawlTimeoutSecs(), d.auditTimeoutSecs(), d.maxLocations(), d.maxRequests(), d.skips(), d.graphqlCommon(), d.sitemapMax(), d.apiDefinitions(), d.wsdl(), d.graphql()).withCrawlPause(d.crawlPause()).withChecks(choice));
    }

    private static ScanConfig.CheckChoice choice(Set<String> on, Set<String> off) { return new ScanConfig.CheckChoice(on, off); }

    public void run() {
        Harness.suite("checks chosen for a scan");

        Harness.test("a choice keeps the numbers it can use, in order, and a check named both ways is off", () -> {
            Expect.isFalse(ScanConfig.CheckChoice.NONE.any(), "no choice");
            ScanConfig.CheckChoice c = choice(Set.of("40012", "6", "bad id", "", "x".repeat(21)), Set.of("6", "90020", "a;b"));
            Expect.equal(c.enable().toString(), "[40012]", "what is not a number the engine gives is dropped, and off wins over on");
            Expect.equal(c.disable().toString(), "[6, 90020]", "off, in order");
            Expect.isTrue(c.any(), "a choice");
            Expect.equal(new ScanConfig.CheckChoice(null, null), ScanConfig.CheckChoice.NONE, "nothing at all is no choice");
            java.util.Set<String> many = new java.util.HashSet<>();
            for (int i = 0; i < 5 * ScanConfig.CheckChoice.MOST; i++) many.add(String.valueOf(i));
            Expect.equal(choice(many, Set.of()).enable().size(), ScanConfig.CheckChoice.MOST, "bounded");
            try { c.enable().add("1"); throw new AssertionError("changed"); } catch (UnsupportedOperationException expected) { /* fixed */ }
        });

        Harness.test("a scan's checks are the engine's, with those the choice turns off left out and those it turns on put in", () -> {
            List<ScanPolicy.Rule> engine = List.of(new ScanPolicy.Rule("1", true), new ScanPolicy.Rule("2", false), new ScanPolicy.Rule("3", true), new ScanPolicy.Rule("4", false));
            Expect.equal(ScanPolicy.wanted(engine, ScanConfig.CheckChoice.NONE), List.of("1", "3"), "no choice: as the engine has them");
            Expect.equal(ScanPolicy.wanted(engine, choice(Set.of("2"), Set.of("3"))), List.of("1", "2"), "2 on, 3 off");
            Expect.equal(ScanPolicy.wanted(engine, choice(Set.of("99"), Set.of("98"))), List.of("1", "3"), "numbers the engine does not have change nothing");
            Expect.equal(ScanPolicy.wanted(engine, choice(Set.of("1"), Set.of("4"))), List.of("1", "3"), "what it names as the engine has it changes nothing");
            Expect.equal(ScanPolicy.wanted(List.of(), choice(Set.of("1"), Set.of())), List.of(), "no rules");
        });

        Harness.test("a scan with no choice makes no policy and asks the engine nothing", () -> {
            try (Engine e = new Engine()) {
                Expect.isNull(ScanPolicy.create(e.api(), 5, configWith(ScanConfig.CheckChoice.NONE)), "no policy");
                Expect.equal(e.calls.size(), 0, "no call: " + e.calls);
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a scan's policy has the checks it chose, at its strength, and the engine's own policy is not touched", () -> {
            try (Engine e = new Engine()) {
                ScanPolicy.Made made = ScanPolicy.create(e.api(), 5, configWith(choice(Set.of("2"), Set.of("3"))));
                Expect.equal(made.name(), "OSERT Suite scan 5", "named for the task");
                Expect.equal(made.rules(), 2, "it runs the two checks that are in");
                Expect.equal(e.calls.get(0), "removeScanPolicy scanPolicyName=OSERT Suite scan 5", "one left from before is cleared first");
                Expect.equal(e.calls.get(1), "addScanPolicy scanPolicyName=OSERT Suite scan 5&attackStrength=HIGH&alertThreshold=LOW", "made at the scan's strength and threshold");
                                Expect.isTrue(e.calls.contains("setScannerAttackStrength id=1&attackStrength=HIGH&scanPolicyName=OSERT Suite scan 5"), "a check that is in has the strength: " + e.calls);
                Expect.isTrue(e.calls.contains("setScannerAlertThreshold id=2&alertThreshold=LOW&scanPolicyName=OSERT Suite scan 5"), "and the threshold, the one turned on included");
                Expect.isFalse(e.calls.stream().anyMatch(c -> c.contains("id=3&attackStrength")), "a check that is out is not set");
                for (String call : e.calls) Expect.isTrue(call.contains("scanPolicyName=OSERT Suite scan 5"), "every call is about the scan's policy: " + call);
                Expect.equal(e.calls.get(2), "enableScanners ids=1,2&scanPolicyName=OSERT Suite scan 5", "what is in is turned on, so as not to rely on how a new policy starts");
                Expect.equal(e.calls.get(3), "disableScanners ids=3&scanPolicyName=OSERT Suite scan 5", "what is out is turned off");
                ScanPolicy.end(e.api(), made);
                Expect.equal(e.calls.get(e.calls.size() - 1), "removeScanPolicy scanPolicyName=OSERT Suite scan 5", "taken away at the end");
                ScanPolicy.end(e.api(), null);   // no policy: nothing to do
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a rule the engine will not set a strength for does not stop the policy: it runs at the policy's", () -> {
            try (Engine e = new Engine()) {
                e.failOn = "setScannerAttackStrength";
                ScanPolicy.Made made = ScanPolicy.create(e.api(), 8, configWith(choice(Set.of(), Set.of("3"))));
                Expect.equal(made.rules(), 1, "made all the same");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a policy that cannot be made is taken away again and the failure is said", () -> {
            try (Engine e = new Engine()) {
                e.failOn = "disableScanners";
                try { ScanPolicy.create(e.api(), 6, configWith(choice(Set.of(), Set.of("3")))); throw new AssertionError("made"); }
                catch (Exception expected) { Expect.isTrue(String.valueOf(expected.getMessage()).length() > 0, "said why"); }
                Expect.equal(e.calls.get(e.calls.size() - 1), "removeScanPolicy scanPolicyName=OSERT Suite scan 6", "and it is taken away");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an audit of chosen requests runs under the scan's policy, and the policy goes when it ends", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "audit", "");
                SuiteContext ctx = new SuiteContext();
                try {
                    HttpService svc = HttpService.parse("http://app.test:3000");
                    HttpMessage req = new HttpMessage("GET /a HTTP/1.1\r\nHost: app.test:3000\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    new ZapScanner(ctx, e.api()).auditRequests(List.of(new ZapScanner.Item(svc, req)), true, configWith(choice(Set.of(), Set.of("3"))), task);
                    String name = "OSERT Suite scan " + task.number;
                    Expect.isTrue(e.calls.stream().anyMatch(c -> c.startsWith("scan ") && c.contains("scanPolicyName=" + name)), "the audit is started under it: " + e.calls);
                    Expect.equal(e.calls.get(e.calls.size() - 1), "removeScanPolicy scanPolicyName=" + name, "and the policy is taken away last");
                    Expect.isTrue(String.join("\n", task.logLines()).contains("0 turned on and 1 turned off from the engine's own choice"), String.join("\n", task.logLines()));
                } finally { ctx.scanChecks().close(); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an audit that chose checks is not run when the policy cannot be made, and says so", () -> {
            try (Engine e = new Engine()) {
                e.failOn = "addScanPolicy";
                ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "audit", "");
                SuiteContext ctx = new SuiteContext();
                try {
                    HttpService svc = HttpService.parse("http://app.test:3000");
                    HttpMessage req = new HttpMessage("GET /a HTTP/1.1\r\nHost: app.test:3000\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    new ZapScanner(ctx, e.api()).auditRequests(List.of(new ZapScanner.Item(svc, req)), true, configWith(choice(Set.of(), Set.of("3"))), task);
                    Expect.isFalse(e.calls.stream().anyMatch(c -> c.startsWith("scan ")), "nothing was audited: " + e.calls);
                    Expect.isTrue(String.join("\n", task.logLines()).contains("The audit was not started: the checks chosen for it could not be applied"), String.join("\n", task.logLines()));
                    Expect.equal(task.state(), ScanTask.State.FINISHED, "the task ends");
                } finally { ctx.scanChecks().close(); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a crawl and audit runs its audits under the scan's policy too, and takes the policy away when it is over", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "");
                SuiteContext ctx = new SuiteContext();
                try {
                    ScanConfig base = configWith(choice(Set.of(), Set.of("3")));
                    ScanConfig cfg = new ScanConfig("t", 1, 1, true, false, 0, 0, 0, "HIGH", "LOW", ScanConfig.INJECT_ALL, ScanConfig.RPC_ALL, 0, 0).with(base.more());
                    Thread t = new Thread(() -> {
                        try { new ZapScanner(ctx, e.api()).crawlAndAudit(HttpService.parse("http://app.test:3000"), "http://app.test:3000/", true, cfg, task); }
                        catch (Exception x) { /* looked at below */ }
                    }, "crawl-and-audit");
                    t.setDaemon(true);
                    t.start();
                    t.join(60_000);
                    Expect.isFalse(t.isAlive(), "the scan ends");
                    String name = "OSERT Suite scan " + task.number;
                    Expect.isTrue(e.calls.stream().anyMatch(c -> c.startsWith("scan ") && c.contains("scanPolicyName=" + name)), "the audit is started under it: " + e.calls);
                    Expect.equal(e.calls.get(e.calls.size() - 1), "removeScanPolicy scanPolicyName=" + name, "and the policy is taken away last");
                } finally { task.cancel(); ctx.scanChecks().close(); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("a crawl and audit whose chosen checks cannot be applied does not start, before it has crawled anything", () -> {
            try (Engine e = new Engine()) {
                e.failOn = "addScanPolicy";
                ScanTask task = new ScanTask(ScanTask.Type.LIVE_ACTIVE, "scan", "");
                SuiteContext ctx = new SuiteContext();
                try {
                    ScanConfig base = configWith(choice(Set.of(), Set.of("3")));
                    ScanConfig cfg = new ScanConfig("t", 1, 1, true, false, 0, 0, 0, "HIGH", "LOW", ScanConfig.INJECT_ALL, ScanConfig.RPC_ALL, 0, 0).with(base.more());
                    new ZapScanner(ctx, e.api()).crawlAndAudit(java.util.List.of(new ZapScanner.Seed(HttpService.parse("http://app.test:3000"), "http://app.test:3000/")), true, cfg, task);
                    Expect.isFalse(e.requests.stream().anyMatch(r -> r.contains("/spider/")), "nothing was crawled: " + e.requests);
                    Expect.isTrue(String.join("\n", task.logLines()).contains("The scan was not started: the checks chosen for it could not be applied"), String.join("\n", task.logLines()));
                    Expect.isTrue(task.failure() != null && !task.failure().isEmpty(), "the task says it failed");
                    Expect.equal(task.state(), ScanTask.State.FINISHED, "and ends");
                } finally { ctx.scanChecks().close(); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an audit with no choice runs under the engine's own policy, as before", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "audit", "");
                SuiteContext ctx = new SuiteContext();
                try {
                    HttpService svc = HttpService.parse("http://app.test:3000");
                    HttpMessage req = new HttpMessage("GET /a HTTP/1.1\r\nHost: app.test:3000\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    new ZapScanner(ctx, e.api()).auditRequests(List.of(new ZapScanner.Item(svc, req)), true, configWith(ScanConfig.CheckChoice.NONE), task);
                    Expect.isTrue(e.calls.stream().anyMatch(c -> c.startsWith("scan ")), "audited");
                    Expect.isFalse(e.calls.stream().anyMatch(c -> c.contains("scanPolicyName")), "under no policy of its own: " + e.calls);
                } finally { ctx.scanChecks().close(); }
            } catch (Exception x) { throw new RuntimeException(x); }
        });
    }

    /** Stands in for the engine: three audit rules, the first on, the second off, the third on; it notes each action asked of it. */
    private static final class Engine implements AutoCloseable {
        final List<String> calls = new CopyOnWriteArrayList<>();
        /** Every path asked, whatever policy it is about. */
        final List<String> requests = new CopyOnWriteArrayList<>();
        volatile String failOn = "";
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String query = x.getRequestURI().getRawQuery() == null ? "" : URLDecoder.decode(x.getRequestURI().getRawQuery(), StandardCharsets.UTF_8).replaceAll("apikey=[^&]*&?", "").replaceAll("&$", "");
                requests.add(path);
                String body = "{\"Result\":\"OK\",\"scan\":\"7\",\"status\":\"100\"}";
                int code = 200;
                if (path.contains("/context/action/newContext")) body = "{\"contextId\":\"1\"}";
                else if (path.contains("/ascan/view/scanners")) body = "{\"scanners\":[{\"id\":\"1\",\"enabled\":\"true\"},{\"id\":\"2\",\"enabled\":\"false\"},{\"id\":\"3\",\"enabled\":\"true\"}]}";
                else if (path.contains("/ascan/action/")) {
                    String action = path.substring(path.lastIndexOf("/ascan/action/") + 14).replace("/", "");
                    if (!query.contains("scanPolicyName") && !action.equals("scan")) { /* the engine's own policy: not noted, the test looks at the scan's */ }
                    else calls.add(action + (query.isEmpty() ? "" : " " + query));
                    if (action.equals(failOn)) { code = 400; body = "{\"code\":\"illegal_parameter\",\"message\":\"boom\"}"; }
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
