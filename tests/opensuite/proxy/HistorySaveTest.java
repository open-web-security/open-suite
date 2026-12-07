package opensuite.proxy;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JTable;
import java.util.List;

/**
 * Saving the proxy history whole: every row the table shows is taken, in the
 * table's order, and goes out as an items file that can be read back.
 */
public final class HistorySaveTest {

    private static LogEntry entry(int n) {
        HttpService svc = new HttpService("app" + n + ".example.com", 443, true);
        LogEntry e = new LogEntry("proxy", svc,
                new HttpMessage(Bytes.bytes("GET /p" + n + " HTTP/1.1\r\nHost: app" + n + ".example.com\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 1\r\n\r\nx")));
        return e;
    }

    public void run() {
        Harness.suite("history save");

        Harness.test("every row the history shows is taken in its order", () -> {
            HistoryModel model = new HistoryModel("proxy");
            for (int i = 0; i < 3; i++) model.add(entry(i));
            JTable table = new JTable(model);
            HistoryContextMenu menu = new HistoryContextMenu(new SuiteContext(), table, model);
            List<LogEntry> all = menu.allRows();
            Expect.equal(all.size(), 3, "rows taken");
            Expect.isTrue(all.get(0) == model.at(0) && all.get(2) == model.at(2), "the table's order");
        });

        Harness.test("a filter narrows what is saved, as it narrows the table", () -> {
            HistoryModel model = new HistoryModel("proxy");
            for (int i = 0; i < 3; i++) model.add(entry(i));
            JTable table = new JTable(model);
            HistoryContextMenu menu = new HistoryContextMenu(new SuiteContext(), table, model);
            model.setFilter(e -> false);
            Expect.equal(menu.allRows().size(), 0, "nothing shown, nothing saved");
        });

        Harness.test("the file is written one item at a time", () -> {
            HistoryModel model = new HistoryModel("proxy");
            for (int i = 0; i < 3; i++) model.add(entry(i));
            JTable table = new JTable(model);
            HistoryContextMenu menu = new HistoryContextMenu(new SuiteContext(), table, model);
            StringBuilder out = new StringBuilder();
            try { opensuite.report.Export.writeItems(out, menu.allRows(), true); }
            catch (java.io.IOException e) { throw new RuntimeException(e); }
            String xml = out.toString();
            Expect.equal(xml.split("<item>", -1).length - 1, 3, "one <item> per request");
            Expect.isTrue(xml.contains("base64=\"true\""), "the base64 choice reaches the file");
            Expect.isTrue(xml.stripTrailing().endsWith("</items>"), "the document is closed");
        });

        Harness.test("the whole history goes out as an items file", () -> {
            HistoryModel model = new HistoryModel("proxy");
            for (int i = 0; i < 3; i++) model.add(entry(i));
            JTable table = new JTable(model);
            HistoryContextMenu menu = new HistoryContextMenu(new SuiteContext(), table, model);
            String xml = opensuite.report.Export.itemsXml(menu.allRows(), false);
            Expect.equal(xml.split("<item>", -1).length - 1, 3, "one <item> per request");
            Expect.isTrue(xml.contains("https://app0.example.com/p0") && xml.contains("https://app2.example.com/p2"),
                    "each request's URL");
        });
    }
}
