package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/**
 * The audit traffic cap: past it the oldest audit probes are dropped, with
 * listeners told, and nothing from any other tool is ever dropped.
 */
public final class MessageStoreCapTest {

    private static final HttpService SVC = new HttpService("example.com", 80, false);

    private static LogEntry entry(String tool, int bodyLen) {
        LogEntry e = new LogEntry(tool, SVC, new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: example.com\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\n" + "y".repeat(bodyLen))));
        return e;
    }

    public void run() {
        Harness.suite("audit traffic cap");

        Harness.test("oldest audit probes go first, other tools never do", () -> {
            MessageStore store = new MessageStore();
            List<LogEntry> removed = new ArrayList<>();
            store.addListener(new MessageStore.Listener() {
                @Override public void entryAdded(LogEntry e) {}
                @Override public void entryUpdated(LogEntry e) {}
                @Override public void entryRemoved(LogEntry e) { removed.add(e); }
            });
            store.setAuditCapBytes(3600);   // three probes of about 1120 bytes fit, also a twentieth below the cap; four do not
            LogEntry proxy = entry("proxy", 5000);     // bigger than the cap, not audit
            store.add(proxy);
            LogEntry a1 = entry("audit", 1000), a2 = entry("audit", 1000), a3 = entry("audit", 1000), a4 = entry("audit", 1000);
            store.add(a1); store.add(a2); store.add(a3);
            Expect.equal(removed.size(), 0, "within the cap nothing is dropped");
            store.add(a4);
            Expect.equal(removed.size(), 1, "one probe dropped");
            Expect.isTrue(removed.get(0) == a1, "the oldest probe");
            List<LogEntry> all = store.all();
            Expect.isTrue(all.contains(proxy), "the proxy entry stays");
            Expect.isFalse(all.contains(a1), "the dropped probe is gone");
            Expect.isTrue(all.contains(a4), "the newest probe stays");
            Expect.isTrue(store.auditBytes() <= 3600, "audit bytes within the cap");
        });

        Harness.test("lowering the cap trims at once; zero means no cap", () -> {
            MessageStore store = new MessageStore();
            store.setAuditCapBytes(0);
            for (int i = 0; i < 20; i++) store.add(entry("audit", 1000));
            Expect.equal(store.size(), 20, "no cap keeps everything");
            store.setAuditCapBytes(2500);
            Expect.equal(store.size(), 2, "trimmed to fit");
        });

        Harness.test("audit probes with almost no body still count against the cap", () -> {
            MessageStore store = new MessageStore();
            store.setAuditCapBytes(640);
            for (int i = 0; i < 10; i++) store.add(entry("audit", 0));
            Expect.isTrue(store.size() < 10,
                    "ten near-empty probes do not all fit a 640-byte cap by payload alone, size=" + store.size());
            Expect.isTrue(store.size() > 0, "some probes fit");
        });

        Harness.test("a long scan behind other traffic drops its oldest probes in steps, not one at every request", () -> {
            MessageStore store = new MessageStore();
            int[] dropped = {0};
            store.addListener(new MessageStore.Listener() {
                @Override public void entryAdded(LogEntry e) {}
                @Override public void entryUpdated(LogEntry e) {}
                @Override public void entryRemoved(LogEntry e) { dropped[0]++; }
            });
            long cap = 1000L * 1100;   // about a thousand probes of 1000 bytes
            store.setAuditCapBytes(cap);
            List<LogEntry> others = new ArrayList<>();
            for (int i = 0; i < 2000; i++) { LogEntry p = entry("proxy", 10); others.add(p); store.add(p); }
            int steps = 0, adds = 0;
            for (int i = 0; i < 20000; i++) {
                int before = dropped[0];
                store.add(entry("audit", 1000));
                adds++;
                if (dropped[0] != before) steps++;
                Expect.isTrue(store.auditBytes() <= cap, "within the cap after every request");
            }
            Expect.isTrue(dropped[0] > 18000, "the oldest probes went, dropped " + dropped[0]);
            Expect.isTrue(steps * 20 < adds, "dropped in steps: " + steps + " of " + adds + " requests dropped any");
            List<LogEntry> all = store.all();
            Expect.isTrue(all.subList(0, 2000).equals(others), "the other traffic is all there, first and in order");
            Expect.isTrue(store.auditBytes() >= cap - cap / 10, "most of the cap still holds probes: " + store.auditBytes());
        });

        Harness.test("a restored history counts its audit bytes", () -> {
            MessageStore store = new MessageStore();
            List<LogEntry> list = new ArrayList<>();
            list.add(entry("audit", 100)); list.add(entry("proxy", 100));
            store.replaceAll(list);
            Expect.isTrue(store.auditBytes() > 100 && store.auditBytes() < 300, "only the audit entry counted");
        });
    }
}
