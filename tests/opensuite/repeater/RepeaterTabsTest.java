package opensuite.repeater;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** Repeater's tab numbering must continue after a project is saved and opened again. */
public final class RepeaterTabsTest {

    private static JTabbedPane tabsOf(RepeaterTool tool) throws Exception {
        Field f = RepeaterTool.class.getDeclaredField("tabs");
        f.setAccessible(true);
        return (JTabbedPane) f.get(tool);
    }

    /** The tab captions, read on the event thread. */
    private static List<String> titlesOf(RepeaterTool tool) {
        List<String> out = new ArrayList<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    JTabbedPane tp = tabsOf(tool);
                    for (int i = 0; i < tp.getTabCount(); i++) out.add(tp.getTitleAt(i));
                } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) { throw new RuntimeException(e); }
        return out;
    }

    private static void send(SuiteContext ctx, String host) {
        ctx.sendTo("repeater", new HttpService(host, 80, false),
                new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: " + host + "\r\n\r\n")), null, null);
    }

    public void run() {
        Harness.suite("repeater tabs");

        Harness.test("numbering continues after a project is opened again", () -> {
            RepeaterTool[] first = new RepeaterTool[1], second = new RepeaterTool[1];
            SuiteContext[] firstCtx = new SuiteContext[1], secondCtx = new SuiteContext[1];
            java.io.Serializable[] state = new java.io.Serializable[1];
            try {
                // A project with two numbered tabs is saved.
                SwingUtilities.invokeAndWait(() -> {
                    first[0] = new RepeaterTool();
                    firstCtx[0] = new SuiteContext();
                    first[0].init(firstCtx[0]);
                    first[0].tabs();                    // blank tab 1
                    send(firstCtx[0], "a.test");         // tab 2
                });
                SwingUtilities.invokeAndWait(() -> { }); // the tab is opened from a queued event
                SwingUtilities.invokeAndWait(() -> state[0] = first[0].saveState());

                // Opened again: the next request must be tab 3, not 2 again.
                SwingUtilities.invokeAndWait(() -> {
                    second[0] = new RepeaterTool();
                    secondCtx[0] = new SuiteContext();
                    second[0].init(secondCtx[0]);
                    second[0].tabs();
                    second[0].restoreState(state[0]);
                    send(secondCtx[0], "b.test");
                });
                SwingUtilities.invokeAndWait(() -> { });
            } catch (Exception e) { throw new RuntimeException(e); }
            List<String> titles = titlesOf(second[0]);
            Expect.isTrue(titles.contains("3"), "the new tab continues the numbering: " + titles);
        });
    }
}
