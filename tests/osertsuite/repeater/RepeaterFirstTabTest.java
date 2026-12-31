package osertsuite.repeater;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.lang.reflect.Field;

/** The first request sent to Repeater goes into the empty tab 1 it starts with, not a new tab 2. */
public final class RepeaterFirstTabTest {

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static JTabbedPane strip(RepeaterTool tool) {
        try {
            Field f = RepeaterTool.class.getDeclaredField("tabs");
            f.setAccessible(true);
            return (JTabbedPane) f.get(tool);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** The titles of the request tabs, in order. */
    private static java.util.List<String> titles(RepeaterTool tool) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JTabbedPane s = strip(tool);
        for (int i = 0; i < s.getTabCount(); i++) if (s.getComponentAt(i) instanceof RepeaterTool.RepeaterTab) out.add(s.getTitleAt(i));
        return out;
    }

    private static HttpMessage get(String path) {
        return new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: a.test\r\n\r\n"));
    }

    public void run() {
        Harness.suite("repeater first tab");

        Harness.test("the first request sent goes into the empty tab 1, and the next opens tab 2", () -> {
            RepeaterTool tool = new RepeaterTool();
            SuiteContext ctx = new SuiteContext();
            java.util.List<?>[] seen = new java.util.List<?>[3];
            onEdt(() -> { tool.init(ctx); tool.tabs(); seen[0] = titles(tool); });
            onEdt(() -> tool.receiveRequest(new HttpService("a.test", 80, false), get("/one"), null));
            onEdt(() -> seen[1] = titles(tool));
            onEdt(() -> tool.receiveRequest(new HttpService("a.test", 80, false), get("/two"), null));
            onEdt(() -> seen[2] = titles(tool));
            Expect.equal(seen[0], java.util.List.of("1"), "Repeater starts with an empty tab 1");
            Expect.equal(seen[1], java.util.List.of("1"), "the first request is in tab 1");
            Expect.equal(seen[2], java.util.List.of("1", "2"), "the second opens tab 2");
        });

        Harness.test("a tab 1 that has been typed in is kept, and the request opens tab 2", () -> {
            RepeaterTool tool = new RepeaterTool();
            SuiteContext ctx = new SuiteContext();
            java.util.List<?>[] seen = new java.util.List<?>[1];
            onEdt(() -> {
                tool.init(ctx);
                tool.tabs();
                JTabbedPane s = strip(tool);
                for (int i = 0; i < s.getTabCount(); i++) {
                    if (s.getComponentAt(i) instanceof RepeaterTool.RepeaterTab t) {
                        try {
                            Field f = RepeaterTool.RepeaterTab.class.getDeclaredField("hostField");
                            f.setAccessible(true);
                            ((javax.swing.JTextField) f.get(t)).setText("typed.test");
                        } catch (Exception e) { throw new RuntimeException(e); }
                    }
                }
            });
            onEdt(() -> tool.receiveRequest(new HttpService("a.test", 80, false), get("/one"), null));
            onEdt(() -> seen[0] = titles(tool));
            Expect.equal(seen[0], java.util.List.of("1", "2"), "tab 1 is kept and the request is tab 2");
        });
    }
}
