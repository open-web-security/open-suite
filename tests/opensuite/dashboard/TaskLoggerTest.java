package opensuite.dashboard;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;
import opensuite.proxy.HistoryFilter;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A task's Logger tab: its rows have the history's right-click menu, and its view filter and search box narrow what is shown. */
public final class TaskLoggerTest {

    private static LogEntry entry(String host, String method, String path, int status) {
        LogEntry e = new LogEntry("audit", HttpService.of(host, 80, false),
                new HttpMessage((method + " " + path + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1)));
        e.setResponse(new HttpMessage(("HTTP/1.1 " + status + " X\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1)));
        return e;
    }

    private static void walk(Component c, List<Component> out) {
        out.add(c);
        if (c instanceof Container k) for (Component each : k.getComponents()) walk(each, out);
    }

    public void run() {
        Harness.suite("a task's Logger tab");

        Harness.test("a row is shown when it is of the chosen site, passes the view filter and holds the search text", () -> {
            HistoryFilter all = HistoryFilter.everything();
            LogEntry get = entry("shop.test", "GET", "/cart?id=1", 200), post = entry("shop.test", "POST", "/api/pay", 500), other = entry("cdn.test", "GET", "/a.js", 200);
            Expect.isTrue(DashboardTool.taskLogShows(get, all, "", null), "with nothing set, every row");
            Expect.isFalse(DashboardTool.taskLogShows(null, all, "", null), "a row that is gone is not");
            Expect.isTrue(DashboardTool.taskLogShows(post, all, "api/pay", null) && !DashboardTool.taskLogShows(get, all, "api/pay", null), "the search text in the address");
            Expect.isTrue(DashboardTool.taskLogShows(post, all, "post", null) && !DashboardTool.taskLogShows(get, all, "post", null), "or the method, whatever its case");
            Expect.isTrue(DashboardTool.taskLogShows(post, all, "500", null) && !DashboardTool.taskLogShows(get, all, "500", null), "or the status");
            Expect.isTrue(DashboardTool.taskLogShows(get, all, "", "http://shop.test") && !DashboardTool.taskLogShows(other, all, "", "http://shop.test"), "only the chosen site's");
            HistoryFilter noPost = HistoryFilter.everything();
            noPost.setMethodShown("POST", false);
            Expect.isTrue(DashboardTool.taskLogShows(get, noPost, "", null) && !DashboardTool.taskLogShows(post, noPost, "", null), "what the view filter hides is hidden");
            Expect.equal(DashboardTool.taskLogViewText(all, ""), "View filter: Showing all items", "the bar with nothing set");
            Expect.isTrue(DashboardTool.taskLogViewText(all, "pay").contains("\"pay\""), "the bar names the search text");
            Expect.isFalse(DashboardTool.taskLogViewText(noPost, "").contains("Showing all items"), "and says when the filter hides something");
        });

        Harness.test("the tab's table has the rows' right-click menu, and its view filter bar opens the filter", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    DashboardTool d = new DashboardTool();
                    d.init(ctx);
                    List<Component> all = new ArrayList<>();
                    walk((JComponent) d.tabs()[0].component(), all);
                    int tables = 0, bars = 0;
                    for (Component c : all) {
                        if (c instanceof JTable t && t.getColumnCount() == 9 && "Tool".equals(t.getColumnName(2)) && "Length".equals(t.getColumnName(8))) {
                            tables++;
                            Expect.isTrue(t.getClientProperty(opensuite.ui.Hotkeys.MENU) != null, "a table of a task's traffic has the right-click menu");
                        }
                        if (c instanceof JButton b && b.getText() != null && b.getText().startsWith("View filter:")) {
                            bars++;
                            Expect.isTrue(b.getActionListeners().length > 0, "the view filter bar does something when clicked: " + b.getText());
                        }
                    }
                    Expect.isTrue(tables >= 1, "the task's Logger table was found: " + tables);
                    Expect.isTrue(bars >= 1, "its view filter bar was found: " + bars);
                });
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
