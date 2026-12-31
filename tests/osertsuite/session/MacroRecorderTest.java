package osertsuite.session;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** The macro recorder: the Proxy history to choose a macro's requests from; and no "Send to Session macro" any more. */
public final class MacroRecorderTest {

    private static LogEntry proxied(String tool, String path) {
        LogEntry e = new LogEntry(tool, new HttpService("shop.test", 80, false),
                new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: shop.test\r\n\r\n").getBytes()));
        e.setResponse(new HttpMessage("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nok".getBytes()));
        return e;
    }

    private static <T> List<T> all(Component c, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) out.addAll(all(x, type));
        return out;
    }

    public void run() {
        Harness.suite("macro recorder");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("it lists the Proxy history only, paints, and gives the chosen rows in history order", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    ctx.store().add(proxied("proxy", "/login"));
                    ctx.store().add(proxied("repeater", "/elsewhere"));
                    ctx.store().add(proxied("proxy", "/account"));
                    ctx.store().add(proxied("proxy", "/logout"));
                    MacroRecorder r = new MacroRecorder(null, ctx, "Macro 1");
                    try {
                        Expect.equal(r.getTitle(), "Macro Recorder - Macro 1", "its title");
                        JTable t = r.table();
                        Expect.equal(t.getRowCount(), 3, "the three Proxy requests, not Repeater's");
                        r.setSize(800, 690);
                        r.validate();
                        BufferedImage img = new BufferedImage(800, 690, BufferedImage.TYPE_INT_RGB);
                        Graphics2D g = img.createGraphics();
                        r.getRootPane().paint(g);
                        g.dispose();
                        // Newest first in the table, and the last row chosen first: the macro still goes in history order.
                        t.getRowSorter().setSortKeys(java.util.List.of(new RowSorter.SortKey(0, SortOrder.DESCENDING)));
                        int last = -1, first = -1;
                        for (int i = 0; i < t.getRowCount(); i++) {
                            Object url = t.getValueAt(i, 3);
                            if ("/logout".equals(url)) last = i;
                            if ("/login".equals(url)) first = i;
                        }
                        t.setRowSelectionInterval(last, last);
                        t.addRowSelectionInterval(first, first);
                        List<String> paths = new ArrayList<>();
                        for (LogEntry e : r.chosenRows()) paths.add(e.request().path());
                        Expect.equal(String.join(" ", paths), "/login /logout", "in history order");
                        JButton ok = null;
                        for (JButton b : all(r.getContentPane(), JButton.class)) if ("OK".equals(b.getText())) ok = b;
                        Expect.isTrue(ok != null, "an OK button");
                    } finally { r.dispose(); }
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("Cancel in the macro editor takes a new macro away, and gives an edited one back what it had", () -> {
            java.util.List<Macro> macros = new ArrayList<>();
            Macro fresh = new Macro("Macro 1");
            macros.add(fresh);
            fresh.items.add(new Macro.Item(new HttpService("a.test", 80, false), new HttpMessage("GET / HTTP/1.1\r\nHost: a.test\r\n\r\n".getBytes())));
            SessionPanel.undoEdit(macros, fresh, true, List.of(), List.of());
            Expect.isTrue(macros.isEmpty(), "the new macro is gone");
            Macro kept = new Macro("login");
            Macro.Item first = new Macro.Item(new HttpService("a.test", 80, false), new HttpMessage("GET /a HTTP/1.1\r\nHost: a.test\r\n\r\n".getBytes()));
            kept.items.add(first);
            macros.add(kept);
            List<Macro.Item> before = new ArrayList<>(kept.items);
            kept.items.clear();
            kept.items.add(new Macro.Item(new HttpService("b.test", 80, false), new HttpMessage("GET /b HTTP/1.1\r\nHost: b.test\r\n\r\n".getBytes())));
            SessionPanel.undoEdit(macros, kept, false, before, List.of());
            Expect.isTrue(macros.contains(kept) && kept.items.size() == 1 && kept.items.get(0) == first, "the edited one has its own item back");
        });

        Harness.test("a message editor's menu no longer offers Send to Session macro", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> { try {
                    SuiteContext ctx = new SuiteContext();
                    java.lang.reflect.Method m = osertsuite.ui.Bootstrap.class.getDeclaredMethod("registerEngagementActions", SuiteContext.class);
                    m.setAccessible(true);
                    m.invoke(null, ctx);
                    Expect.isTrue(ctx.hasSink("find references"), "the engagement tools are registered");
                    Expect.isFalse(ctx.hasSink("session macro"), "but no session macro to send to");
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); } });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });
    }
}
