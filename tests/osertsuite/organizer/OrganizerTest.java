package osertsuite.organizer;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Tests the Organizer store and that its items survive the object-stream round
 * trip the project save/restore relies on.
 */
public final class OrganizerTest {

    @SuppressWarnings("unchecked")
    public void run() {
        Harness.suite("organizer");

        Harness.test("an empty Organizer keeps the collection's heading and Contents tab above its hint", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> { try {
                    OrganizerTool t = new OrganizerTool();
                    t.init(new osertsuite.core.SuiteContext());
                    t.tabs();
                    java.lang.reflect.Field f = OrganizerTool.class.getDeclaredField("rightArea");
                    f.setAccessible(true);
                    javax.swing.JPanel right = (javax.swing.JPanel) f.get(t);
                    java.awt.Component shown = null;
                    for (java.awt.Component c : right.getComponents()) if (c.isVisible()) shown = c;
                    boolean tab = false;
                    java.util.ArrayDeque<java.awt.Component> walk = new java.util.ArrayDeque<>(List.of(shown));
                    while (!walk.isEmpty()) {
                        java.awt.Component c = walk.pop();
                        if (c instanceof javax.swing.JTabbedPane tp && tp.getTabCount() > 0 && "Contents".equals(tp.getTitleAt(0))) tab = true;
                        if (c instanceof java.awt.Container k) for (java.awt.Component x : k.getComponents()) walk.push(x);
                    }
                    Expect.isTrue(tab, "the Contents tab is on show though the Organizer is empty");
                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); } });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
        });

        Harness.test("items can be added, restored and cleared", () -> {
            OrganizerStore store = new OrganizerStore();
            OrganizerItem it = new OrganizerItem(new HttpService("x.example", 443, true),
                    new HttpMessage(Bytes.bytes("GET /a HTTP/1.1\r\nHost: x.example\r\n\r\n")), null, "login request", "proxy");
            it.status = "in progress";
            it.notes = "check the token";
            store.add(it);
            Expect.equal(store.all().size(), 1, "one item");
            store.clear();
            Expect.equal(store.all().size(), 0, "cleared");
            store.restore(List.of(it));
            Expect.equal(store.all().size(), 1, "restored");
        });

        Harness.test("items survive serialization with their status, notes and messages", () -> {
            OrganizerItem it = new OrganizerItem(new HttpService("app.example", 80, false),
                    new HttpMessage(Bytes.bytes("POST /x HTTP/1.1\r\nHost: app.example\r\n\r\nbody")),
                    new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\n\r\nok")), "cap", "repeater");
            it.status = "done";
            it.notes = "verified";
            ArrayList<OrganizerItem> list = new ArrayList<>(List.of(it));

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ObjectOutputStream oos = new ObjectOutputStream(bos)) { oos.writeObject(list); }
            catch (Exception e) { throw new RuntimeException(e); }
            List<OrganizerItem> back;
            try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) {
                back = (List<OrganizerItem>) ois.readObject();
            } catch (Exception e) { throw new RuntimeException(e); }

            Expect.equal(back.size(), 1, "one item back");
            OrganizerItem r = back.get(0);
            Expect.equal(r.status, "done", "status survived");
            Expect.equal(r.notes, "verified", "notes survived");
            Expect.equal(r.host(), "app.example", "service survived");
            Expect.isTrue(r.request != null && r.request.method().equals("POST"), "request survived");
            Expect.isTrue(r.response != null && r.response.statusCode() == 200, "response survived");
        });

        Harness.test("an item keeps how long its response took, and an older item or an unknown time keeps none", () -> {
            HttpService svc = new HttpService("t.example", 80, false);
            HttpMessage req = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: t.example\r\n\r\n"));
            Expect.isNull(new OrganizerItem(svc, req, null, "c", "proxy").responseMillis, "not given: not known");
            Expect.isNull(new OrganizerItem(svc, req, null, "c", "proxy", -1).responseMillis, "-1 is not known");
            Expect.equal(new OrganizerItem(svc, req, null, "c", "proxy", 0).responseMillis, 0L, "0 ms is a time");
            Expect.equal(new OrganizerItem(svc, req, null, "c", "proxy", Long.MAX_VALUE).responseMillis, Long.MAX_VALUE, "a very long one");
            ArrayList<OrganizerItem> list = new ArrayList<>(List.of(new OrganizerItem(svc, req, null, "c", "proxy", 1234),
                    new OrganizerItem(svc, req, null, "c", "proxy")));
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ObjectOutputStream oos = new ObjectOutputStream(bos)) { oos.writeObject(list); } catch (Exception e) { throw new RuntimeException(e); }
            List<OrganizerItem> back;
            try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) { back = (List<OrganizerItem>) ois.readObject(); }
            catch (Exception e) { throw new RuntimeException(e); }
            Expect.equal(back.get(0).responseMillis, 1234L, "the time survived saving");
            Expect.isNull(back.get(1).responseMillis, "and an item without one stays without");
        });

        Harness.test("what a tool sends to the Organizer carries its response time into the table, in order of the number", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                osertsuite.core.SuiteContext ctx = new osertsuite.core.SuiteContext();
                OrganizerTool tool = new OrganizerTool();
                tool.init(ctx);
                javax.swing.JTable[] table = new javax.swing.JTable[1];
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    for (osertsuite.core.ToolModule.Tab t : tool.tabs()) table[0] = table[0] != null ? table[0] : findTable(t.component());
                });
                HttpService svc = new HttpService("t.example", 80, false);
                HttpMessage req = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: t.example\r\n\r\n"));
                HttpMessage resp = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n"));
                ctx.sendTo("organizer", svc, req, resp, null, 100);
                ctx.sendTo("organizer", svc, req, resp, null, 9);
                ctx.sendTo("organizer", svc, req, resp, null);            // no time given
                ctx.sendTo("organizer", svc, req, resp, null, 30);
                javax.swing.SwingUtilities.invokeAndWait(() -> { });       // the items are added on the event thread
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    int col = table[0].getColumnModel().getColumnIndex("Response time");
                    Expect.equal(table[0].getRowCount(), 4, "four items");
                    table[0].setAutoCreateRowSorter(true);
                    table[0].getRowSorter().setSortKeys(List.of(new javax.swing.RowSorter.SortKey(col, javax.swing.SortOrder.ASCENDING)));
                    List<String> shown = new ArrayList<>();
                    for (int r = 0; r < table[0].getRowCount(); r++) {
                        java.awt.Component c = table[0].prepareRenderer(table[0].getCellRenderer(r, col), r, col);
                        shown.add(((javax.swing.JLabel) c).getText());
                    }
                    Expect.equal(shown, List.of("", "9 ms", "30 ms", "100 ms"), "numbers sort as numbers (9 before 30 before 100), the unknown one apart, each with its unit");
                });
                osertsuite.core.SuiteContext other = new osertsuite.core.SuiteContext();
                List<String> got = new ArrayList<>();
                other.registerSink("probe", (s, q, r, cap) -> got.add("received"));
                other.sendTo("probe", svc, req, resp, "cap", 77);
                Expect.equal(got, List.of("received"), "a tool that does not use the time still gets the send, once");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static javax.swing.JTable findTable(java.awt.Container c) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof javax.swing.JTable t) return t;
            if (k instanceof java.awt.Container kc) { javax.swing.JTable in = findTable(kc); if (in != null) return in; }
        }
        return null;
    }
}
