package osertsuite.repeater;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpMode;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.StateIO;
import osertsuite.ui.TabStrip;

import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicHTML;
import java.awt.Component;
import java.awt.Container;
import java.io.File;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Repeater's tab numbering must continue after a project is saved and opened again. */
public final class RepeaterTabsTest {

    private interface OnEdt { void run() throws Exception; }

    private static void onEdt(OnEdt action) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { action.run(); } catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) { throw new RuntimeException(e); }
    }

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

    private static JLabel caption(Component head) {
        if (head instanceof JLabel label) return label;
        if (head instanceof Container container) for (Component child : container.getComponents()) {
            JLabel label = caption(child);
            if (label != null) return label;
        }
        return null;
    }

    private static void field(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    /** A real foreign archive, with HTTP and WebSocket captions supplied by its author. */
    private static void foreignProject(File file, SuiteContext context, Serializable state) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            zip.putNextEntry(new ZipEntry("osertsuite"));
            ObjectOutputStream out = new ObjectOutputStream(zip);
            out.writeInt(6);
            out.writeObject(new ArrayList<>());
            out.writeObject(context.scope());
            out.writeObject(new LinkedHashMap<String, String>()); // no mark from this installation
            out.writeObject(null);
            out.writeObject(new ArrayList<>());
            out.writeObject(new ArrayList<>());
            LinkedHashMap<String, Serializable> tools = new LinkedHashMap<>();
            tools.put("repeater", state);
            out.writeObject(tools);
            out.writeObject(new ArrayList<>());
            out.flush();
            zip.closeEntry();
        }
    }

    public void run() {
        Harness.suite("repeater tabs");

        Harness.test("received captions retain their exact text without an HTML view", () -> onEdt(() -> {
            RepeaterTool tool = new RepeaterTool();
            SuiteContext context = new SuiteContext();
            try {
                tool.init(context);
                tool.tabs();
                String title = "<html><b>caption</b></html>";
                tool.receiveRequest(new HttpService("example.test", 80, false),
                        new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n")), title);
                JTabbedPane tabs = tabsOf(tool);
                int at = tabs.getSelectedIndex();
                Expect.equal(tabs.getTitleAt(at), title, "received caption is unchanged");
                Expect.isNull(caption(tabs.getTabComponentAt(at)).getClientProperty(BasicHTML.propertyKey), "caption has no HTML view");
            } finally {
                context.store().closeStore();
                context.wsStore().closeStore();
            }
        }));

        Harness.test("renaming a strip without the plain-text rule still guards its title", () -> onEdt(() -> {
            JTabbedPane tabs = new JTabbedPane();
            tabs.addTab("1", new javax.swing.JPanel());
            TabStrip.closable(tabs, 0);
            String title = "<html><b>caption</b></html>";
            TabStrip.rename(tabs, 0, title);
            Expect.equal(tabs.getTitleAt(0), " " + title, "the ordinary tab UI receives an inert title");
            Expect.isNull(caption(tabs.getTabComponentAt(0)).getClientProperty(BasicHTML.propertyKey), "renamed caption has no HTML view");
        }));

        Harness.test("foreign project HTTP and WebSocket captions cannot fetch images", () -> {
            com.sun.net.httpserver.HttpServer server = null;
            SuiteContext context = new SuiteContext();
            String trustBefore = context.settings().get(StateIO.ALWAYS_TRUST, null);
            File file = null;
            try {
                CountDownLatch imageRequested = new CountDownLatch(1);
                server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
                server.createContext("/image.gif", exchange -> {
                    imageRequested.countDown();
                    exchange.sendResponseHeaders(200, -1);
                    exchange.close();
                });
                server.start();
                String title = "<html><img src=\"http://127.0.0.1:" + server.getAddress().getPort() + "/image.gif\"></html>";
                RepeaterTool tool = new RepeaterTool();
                Serializable[] saved = new Serializable[1];
                onEdt(() -> {
                    tool.init(context);
                    tool.tabs();
                    context.registerTool(tool);
                    saved[0] = tool.saveState();
                });
                Object http = ((List<?>) saved[0]).getFirst();
                field(http, "title", title);
                var constructor = http.getClass().getDeclaredConstructor();
                constructor.setAccessible(true);
                Object ws = constructor.newInstance();
                field(ws, "title", title + " WebSocket");
                field(ws, "webSocket", true);
                field(ws, "wsUrl", "ws://example.test/");
                field(ws, "wsFrames", new ArrayList<>());
                file = Files.createTempFile("osertsuite-untrusted-captions", ".osertsuite").toFile();
                foreignProject(file, context, new ArrayList<>(List.of(http, ws)));
                context.settings().setBool(StateIO.ALWAYS_TRUST, false);
                StateIO.restore(context, file);
                Expect.isTrue(context.alerts().stream().anyMatch(a -> a.message.contains("is not trusted")),
                        "the actual importer rejects the foreign project's trust");
                onEdt(() -> {
                    JTabbedPane tabs = tabsOf(tool);
                    List<Component> members = new ArrayList<>();
                    Expect.equal(tabs.getClientProperty("html.disable"), Boolean.TRUE, "tab UI treats every title as text");
                    for (String expected : List.of(title, title + " WebSocket")) {
                        int at = tabs.indexOfTab(expected);
                        Expect.isTrue(at >= 0, "import preserves the exact raw caption");
                        members.add(tabs.getComponentAt(at));
                        JLabel label = caption(tabs.getTabComponentAt(at));
                        Expect.notNull(label, "caption label exists");
                        Expect.equal(label.getClientProperty("html.disable"), Boolean.TRUE, "HTML is disabled before assigning the caption");
                        Expect.isNull(label.getClientProperty(BasicHTML.propertyKey), "no HTML view is installed");
                        TabStrip.rename(tabs, at, expected + " renamed");
                        Expect.equal(label.getText(), expected + " renamed", "rename preserves exact text");
                    }
                    RepeaterTool.TabGroup group = tool.createGroup(title, java.awt.Color.BLUE, members);
                    Expect.equal(tabs.getTitleAt(tabs.indexOfComponent(group.headerBody)), title, "group name is unchanged");
                    tool.setGroupCollapsed(group, true);
                    tool.setGroupCollapsed(group, false);
                    tabs.updateUI();
                    tool.restoreState(tool.saveState());
                    for (String expected : List.of(title + " renamed", title + " WebSocket renamed")) {
                        int at = tabs.indexOfTab(expected);
                        Expect.isTrue(at >= 0, "folding and save/restore preserve the exact caption");
                        Expect.isNull(caption(tabs.getTabComponentAt(at)).getClientProperty(BasicHTML.propertyKey), "restored caption stays plain");
                    }
                });
                Expect.isFalse(imageRequested.await(250, TimeUnit.MILLISECONDS), "import, rename, fold and UI refresh make no image request");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally {
                if (server != null) server.stop(0);
                StateIO.closeProject(context);
                context.store().closeStore();
                context.wsStore().closeStore();
                if (trustBefore == null) context.settings().remove(StateIO.ALWAYS_TRUST);
                else context.settings().set(StateIO.ALWAYS_TRUST, trustBefore);
                if (file != null) file.delete();
            }
        });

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
