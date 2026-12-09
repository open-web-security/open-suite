package opensuite.repeater;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpMode;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Repeater's tab numbering must continue after a project is saved and opened again. */
public final class RepeaterTabsTest {

    private static JTabbedPane tabsOf(RepeaterTool tool) throws Exception {
        Field f = RepeaterTool.class.getDeclaredField("tabs");
        f.setAccessible(true);
        return (JTabbedPane) f.get(tool);
    }

    private static JPopupMenu plusMenuOf(RepeaterTool tool) throws Exception {
        Method m = RepeaterTool.class.getDeclaredMethod("plusMenu");
        m.setAccessible(true);
        return (JPopupMenu) m.invoke(tool);
    }

    private static Object modeOfSelected(RepeaterTool tool) throws Exception {
        JTabbedPane tabs = tabsOf(tool);
        Object selected = tabs.getSelectedComponent();
        Field mode = selected.getClass().getDeclaredField("modeCombo");
        mode.setAccessible(true);
        return ((javax.swing.JComboBox<?>) mode.get(selected)).getSelectedItem();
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
                    send(firstCtx[0], "a.test");         // into the blank tab 1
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
            Expect.isTrue(titles.contains("+"), "the + tab survives opening a project: " + titles);
        });

        Harness.test("the + menu offers a new HTTP tab, WebSocket tab, group, close all and reopen, each with an icon", () -> {
            List<String> labels = new ArrayList<>();
            boolean[] reopenEnabled = new boolean[1];
            boolean[] missingIcon = new boolean[1];
            try {
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        RepeaterTool tool = new RepeaterTool();
                        tool.init(new SuiteContext());
                        tool.tabs();
                        for (java.awt.Component c : plusMenuOf(tool).getComponents()) {
                            if (!(c instanceof JMenuItem mi)) continue;
                            labels.add(mi.getText());
                            if (mi.getIcon() == null) missingIcon[0] = true;
                            if (mi.getText().equals("Reopen closed tab")) reopenEnabled[0] = mi.isEnabled();
                        }
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
            } catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(labels, List.of("New HTTP tab", "New WebSocket tab", "New tab group", "Close all tabs", "Reopen closed tab"), "items");
            Expect.isFalse(reopenEnabled[0], "nothing to reopen before a tab is closed");
            Expect.isFalse(missingIcon[0], "every item carries an icon");
        });

        Harness.test("an explicit HTTP/2 transport mode is retained on a received Repeater draft", () -> {
            RepeaterTool[] tool = new RepeaterTool[1];
            SuiteContext[] context = new SuiteContext[1];
            try {
                SwingUtilities.invokeAndWait(() -> {
                    tool[0] = new RepeaterTool();
                    context[0] = new SuiteContext();
                    tool[0].init(context[0]);
                    tool[0].tabs();
                    context[0].sendTo("repeater", new HttpService("h2.test", 443, true),
                            new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: h2.test\r\n\r\n")),
                            null, "H2 draft", HttpMode.HTTP_2);
                });
                SwingUtilities.invokeAndWait(() -> { }); // drain the queued sink delivery
            } catch (Exception e) { throw new RuntimeException(e); }
            Object mode;
            try { mode = modeOfSelected(tool[0]); }
            catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(HttpMode.HTTP_2, mode, "selected Repeater transport");
        });
    }
}
