package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * A filter script runs once per history row, on the thread that filters the
 * table. One that never ends (a slip in a loop, or one restored from a project
 * file) must not hold that thread for good: custom actions and scan checks get
 * a time limit, the filter must too.
 */
public final class HistoryFilterScriptTimeoutTest {

    public void run() {
        Harness.suite("history filter script time limit");

        Harness.test("A filter script that never ends does not hang the filtering thread", () -> {
            HistoryFilter f = new HistoryFilter();
            f.scriptMode = true;
            f.script = "while (true) { }";
            Expect.isTrue(f.applyScript(), "the script compiles");
            LogEntry e = new LogEntry("proxy", new HttpService("example.com", 443, true),
                    new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: example.com\r\n\r\n")));
            Thread t = new Thread(() -> f.test(e), "filter-under-test");
            t.setDaemon(true);
            t.start();
            try { t.join(15_000); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            Expect.isFalse(t.isAlive(), "HistoryFilter.test returned within 15 s for a script that loops forever");
        });
    }
}
