package osertsuite.engine;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.core.LogEntry;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.script.EnabledScripts;
import osertsuite.script.ScriptKind;
import osertsuite.core.JsonValue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

/**
 * The scanner and the live audit hand their messages to the scan checks: a
 * scan's crawl and baseline messages, not the engine's attack requests, and the
 * proxy's own traffic as it passes, whether or not the engine could start.
 */
public final class ScanCheckHookTest {

    private static final String GOOD = "return List.of(Issue.of(\"found\", Issue.Severity.LOW).dedupe(Issue.Dedupe.PARAM));";

    private static boolean await(BooleanSupplier condition, long millis) {
        long end = System.nanoTime() + millis * 1_000_000;
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return true;
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return condition.getAsBoolean();
    }

    private static JsonValue record(String path) {
        return JsonValue.parse("{\"requestHeader\":\"GET http://example.test" + path + " HTTP/1.1\\r\\nHost: example.test\\r\\n\\r\\n\","
                + "\"requestBody\":\"\",\"responseHeader\":\"HTTP/1.1 200 OK\\r\\nContent-Type: text/plain\\r\\n\\r\\n\",\"responseBody\":\"hello\"}");
    }

    /** A suite whose library holds one switched-on check, in a home folder of its own. */
    private interface WithCheck { void run(SuiteContext ctx); }

    private static void withCheck(WithCheck body) {
        String home = System.getProperty("user.home");
        try {
            Path tmp = Files.createTempDirectory("hook-home-");
            System.setProperty("user.home", tmp.toString());
            Path dir = tmp.resolve(".osertsuite").resolve("scripts").resolve("scan-check");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("found.java"), GOOD);
            SuiteContext ctx = new SuiteContext();
            ctx.settings().remove(EnabledScripts.key(ScriptKind.SCAN_CHECK));
            ctx.scanChecks().enabled().enable("found", GOOD);
            try { body.run(ctx); } finally { ctx.scanChecks().close(); }
        } catch (IOException e) {
            throw new AssertionError(e);
        } finally {
            System.setProperty("user.home", home);
        }
    }

    public void run() {
        Harness.suite("scan check hooks");

        Harness.test("an audit of chosen requests takes records of their servers only, not what else passed through the proxy meanwhile", () -> {
            SuiteContext ctx = new SuiteContext();
            ZapScanner scanner = new ZapScanner(ctx, (ZapApi) null);
            ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "t", "");
            osertsuite.core.HttpService own = osertsuite.core.HttpService.of("example.test", 80, false);
            scanner.chosenSites(java.util.List.of(new ZapScanner.Item(own, new osertsuite.core.HttpMessage("GET /a HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)))));
            JsonValue browsers = JsonValue.parse("{\"requestHeader\":\"GET https://addons.mozilla.org/firefox/downloads HTTP/1.1\\r\\nHost: addons.mozilla.org\\r\\n\\r\\n\","
                    + "\"requestBody\":\"\",\"responseHeader\":\"HTTP/1.1 200 OK\\r\\n\\r\\n\",\"responseBody\":\"\"}");
            int before = ctx.store().all().size();
            Expect.isFalse(scanner.importMessage(browsers, osertsuite.core.ProjectOptions.AUDIT_TOOL, false, task), "a browser's own request to another server is not the audit's");
            Expect.equal(ctx.store().all().size(), before, "and is not put in the log under it");
            Expect.isTrue(scanner.importMessage(record("/attack"), osertsuite.core.ProjectOptions.AUDIT_TOOL, false, task), "a request to the audited server is");
            Expect.equal(ctx.store().all().size(), before + 1, "and is logged");
            // A crawl and audit has a scope of its own and is not told of chosen requests: nothing changes for it.
            ZapScanner whole = new ZapScanner(ctx, (ZapApi) null);
            Expect.isTrue(whole.importMessage(record("/page"), "crawl", false, task), "a scan that was given no chosen requests takes what its scope allows");
        });

        Harness.test("a scan's crawl message is checked as that scan; an attack message is not", () -> {
            Expect.equal(ZapScanner.checkSource("crawl", null), "Scan", "no task");
            Expect.isNull(ZapScanner.checkSource(osertsuite.core.ProjectOptions.AUDIT_TOOL, null), "the engine's attack requests");
            // The request an audit sends itself is the engine's "user" record, type 15, which is the crawl's: it is checked.
            Expect.equal(ZapScanner.toolFor("15", osertsuite.core.ProjectOptions.AUDIT_TOOL), "crawl", "the baseline of an audit is a crawl record");
            Expect.isTrue(ZapScanner.checkSource(ZapScanner.toolFor("15", osertsuite.core.ProjectOptions.AUDIT_TOOL), null) != null, "and so is checked");
            Expect.isNull(ZapScanner.checkSource(ZapScanner.toolFor("3", "crawl"), null), "a scanner probe is not");
            withCheck(ctx -> {
                ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "t", "");
                ZapScanner scanner = new ZapScanner(ctx, (ZapApi) null);
                scanner.importMessage(record("/attack"), osertsuite.core.ProjectOptions.AUDIT_TOOL, false, task);
                scanner.importMessage(record("/page"), "crawl", true, task);
                Expect.isTrue(await(() -> !ctx.issues().isEmpty(), 5000), "the crawl message was checked");
                pause(300);
                Expect.equal(ctx.issues().size(), 1, "and only it");
                Expect.equal(ctx.issues().get(0).path(), "/page", "path");
                Expect.equal(ctx.issues().get(0).source(), "Scan " + task.number, "source");
                scanner.importMessage(record("/nullTask"), "crawl", true, null);
                Expect.isTrue(await(() -> ctx.issues().size() == 2, 5000), "a null task gives the source Scan");
                Expect.isTrue(ctx.issues().stream().anyMatch(i -> "Scan".equals(i.source())), "source Scan");
            });
        });

        Harness.test("a check sends for a running scan to the message's server and is logged, and a paused scan sends nothing", () -> {
            try (java.net.ServerSocket server = new java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())) {
                java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
                Thread t = new Thread(() -> {
                    try {
                        while (true) {
                            try (java.net.Socket c = server.accept()) {
                                c.getInputStream().read(new byte[4096]);
                                requests.incrementAndGet();
                                c.getOutputStream().write(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\npong"));
                            }
                        }
                    } catch (IOException closed) { /* the test is over */ }
                }, "ping-server");
                t.setDaemon(true);
                t.start();
                String probing = "HttpRequestResponse got = http.send(base.request());\n"
                        + "return List.of(Issue.of(got.hasResponse() ? \"answered \" + got.response().bodyText() : \"no response\", Issue.Severity.LOW));";
                withCheck(ctx -> {
                    ctx.scanChecks().enabled().enable("found", GOOD);
                    try { Files.writeString(Path.of(System.getProperty("user.home"), ".osertsuite", "scripts", "scan-check", "found.java"), probing); }
                    catch (IOException e) { throw new AssertionError(e); }
                    ctx.scanChecks().enabled().enable("found", probing);
                    ctx.scanChecks().libraryChanged("found");
                    ZapScanner scanner = new ZapScanner(ctx, (ZapApi) null);
                    String host = "127.0.0.1:" + server.getLocalPort();
                    JsonValue message = JsonValue.parse("{\"requestHeader\":\"GET http://" + host + "/page HTTP/1.1\\r\\nHost: " + host + "\\r\\n\\r\\n\","
                            + "\"requestBody\":\"\",\"responseHeader\":\"HTTP/1.1 200 OK\\r\\nContent-Type: text/plain\\r\\n\\r\\n\",\"responseBody\":\"hello\"}");
                    ScanTask paused = new ScanTask(ScanTask.Type.AUDIT, "paused", "");
                    paused.setState(ScanTask.State.PAUSED);
                    scanner.importMessage(message, "crawl", false, paused);
                    Expect.isTrue(await(() -> ctx.issues().size() == 1, 5000), "the check ran");
                    Expect.equal(ctx.issues().get(0).title(), "no response", "a paused scan's request gets no response");
                    Expect.equal(requests.get(), 0, "and nothing reached the server");
                    ScanTask running = new ScanTask(ScanTask.Type.AUDIT, "running", "");
                    scanner.importMessage(message, "crawl", false, running);
                    Expect.isTrue(await(() -> ctx.issues().stream().anyMatch(i -> i.title().equals("answered pong")), 5000), "a running scan's request is answered");
                    Expect.equal(requests.get(), 1, "one request reached the server");
                    Expect.isTrue(ctx.store().all().stream().anyMatch(e -> "scanner".equals(e.tool()) && e.response() != null), "and it is in the history as the scanner's");
                });
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });

        Harness.test("live audit hands over the proxy's traffic, with or without the engine, and stops when off", () -> {
            ZapEngine ze = ZapEngine.shared();
            if (ze != null && ze.available()) return;   // a real engine would be started: left to the manual test
            withCheck(ctx -> {
                LivePassiveScanner live = new LivePassiveScanner(ctx);
                live.setEnabled(true);
                LogEntry e = new LogEntry("proxy", new HttpService("example.test", 80, false),
                        new HttpMessage(Bytes.bytes("GET /live HTTP/1.1\r\nHost: example.test\r\n\r\n")));
                e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nhi")));
                ctx.store().add(e);
                Expect.isTrue(await(() -> !ctx.issues().isEmpty(), 5000), "checked although there is no engine");
                Expect.equal(ctx.issues().get(0).source(), "Live audit", "source");
                Expect.isTrue(await(() -> ctx.alerts().stream().anyMatch(a -> a.message.contains("custom scan checks")), 5000),
                        "the engine's failure says that the checks go on");
                live.setEnabled(false);
                LogEntry later = new LogEntry("proxy", new HttpService("example.test", 80, false),
                        new HttpMessage(Bytes.bytes("GET /later HTTP/1.1\r\nHost: example.test\r\n\r\n")));
                later.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nhi")));
                ctx.store().add(later);
                pause(300);
                Expect.equal(ctx.issues().size(), 1, "nothing after it is turned off");
            });
        });
    }

    private static void pause(long millis) {
        try { Thread.sleep(millis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
