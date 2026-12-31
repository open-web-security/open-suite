package osertsuite.dashboard;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.table.AbstractTableModel;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * A long scan's task log keeps its newest 50,000 rows, and once it is that long, more rows do not move the whole list and
 * redraw the table at every batch.
 */
public final class ScanLogTrimTest {

    public void run() {
        Harness.suite("the task log of a long scan");

        Harness.test("past 50,000 rows the oldest go in steps, the newest 50,000 always kept", () -> {
            try {
                Class<?> k = Class.forName("osertsuite.dashboard.DashboardTool$ScanLogModel");
                var make = k.getDeclaredConstructor();
                make.setAccessible(true);
                AbstractTableModel model = (AbstractTableModel) make.newInstance();
                Method addAll = k.getDeclaredMethod("addAll", List.class);
                addAll.setAccessible(true);
                Method at = k.getDeclaredMethod("at", int.class);
                at.setAccessible(true);
                int[] redrawn = {0};
                model.addTableModelListener(e -> {
                    if (e.getType() != javax.swing.event.TableModelEvent.INSERT) redrawn[0]++;
                });
                HttpService svc = new HttpService("shop.test", 80, false);
                LogEntry last = null;
                int n = 0;
                for (int batch = 0; batch < 700; batch++) {
                    List<LogEntry> b = new ArrayList<>();
                    for (int i = 0; i < 100; i++, n++) {
                        last = new LogEntry("scanner", svc, new HttpMessage(Bytes.bytes("GET /p" + n + " HTTP/1.1\r\nHost: shop.test\r\n\r\n")));
                        b.add(last);
                    }
                    addAll.invoke(model, b);
                    int rows = model.getRowCount();
                    Expect.isTrue(rows >= Math.min(n, 50_000) && rows <= 55_000, "rows held: " + rows + " after " + n);
                }
                Expect.isTrue(at.invoke(model, model.getRowCount() - 1) == last, "the newest row is the last request");
                // 70,000 requests over a cap of 50,000: a few steps, not one at each of the 200 batches past the cap.
                Expect.isTrue(redrawn[0] <= 5, "the oldest rows went in a few steps: " + redrawn[0]);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
