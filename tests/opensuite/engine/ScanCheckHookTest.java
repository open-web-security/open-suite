package opensuite.engine;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.Issue;
import opensuite.core.LogEntry;
import opensuite.core.ScanTask;
import opensuite.core.SuiteContext;
import opensuite.script.EnabledScripts;
import opensuite.script.ScriptKind;
import opensuite.spider.Cdp.JsonValue;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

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
            Path dir = tmp.resolve(".opensuite").resolve("scripts").resolve("scan-check");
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

        Harness.test("a scan's crawl message is checked as that scan; an attack message is not", () -> {
            Expect.equal(ZapScanner.checkSource("crawl", null), "Scan", "no task");
            Expect.isNull(ZapScanner.checkSource(opensuite.core.ProjectOptions.AUDIT_TOOL, null), "the engine's attack requests");
            // The request an audit sends itself is the engine's "user" record, type 15, which is the crawl's: it is checked.
            Expect.equal(ZapScanner.toolFor("15", opensuite.core.ProjectOptions.AUDIT_TOOL), "crawl", "the baseline of an audit is a crawl record");
            Expect.isTrue(ZapScanner.checkSource(ZapScanner.toolFor("15", opensuite.core.ProjectOptions.AUDIT_TOOL), null) != null, "and so is checked");
            Expect.isNull(ZapScanner.checkSource(ZapScanner.toolFor("3", "crawl"), null), "a scanner probe is not");
            withCheck(ctx -> {
                ScanTask task = new ScanTask(ScanTask.Type.AUDIT, "t", "");
                ZapScanner scanner = new ZapScanner(ctx, (ZapApi) null);
                scanner.importMessage(record("/attack"), opensuite.core.ProjectOptions.AUDIT_TOOL, false, task);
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
